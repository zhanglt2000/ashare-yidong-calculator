package com.yidong.calc

import com.yidong.calc.data.DailyBar as DataDailyBar
import com.yidong.calc.data.HistoricalDataSource
import com.yidong.calc.data.HistoricalRequest
import com.yidong.calc.data.HistoricalSeries
import com.yidong.calc.data.MarketDataSource
import com.yidong.calc.data.PriceAdjustment
import com.yidong.calc.data.RealtimeQuote as DataRealtimeQuote
import com.yidong.calc.data.RealtimeQuoteRepository
import com.yidong.calc.data.RealtimeRequest
import com.yidong.calc.data.RealtimeSnapshot
import com.yidong.calc.data.TradingCalendar as DataTradingCalendar
import com.yidong.calc.data.TradingCalendarSource
import com.yidong.calc.engine.DailyBar
import com.yidong.calc.engine.DodgeOutcome
import com.yidong.calc.engine.IndexRealtimeQuote
import com.yidong.calc.engine.RealtimeQuote
import com.yidong.calc.engine.TradingCalendar
import com.yidong.calc.engine.YidongConventions
import com.yidong.calc.engine.YidongEngine
import com.yidong.calc.engine.YidongInput
import com.yidong.calc.engine.YidongReportFormatter
import com.yidong.calc.ui.AnalysisRequest
import com.yidong.calc.ui.AnalysisResult
import com.yidong.calc.ui.LocalAnalysisController
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import org.junit.Assert.*
import org.junit.Test

class DodgeAnalyzerTest {

    @Test
    fun normalStockOutsideWindowHidesDodgeAnalysis() {
        val dates = weekdayDates(65)
        val stockBars = dates.take(45).map { DailyBar(it, close = 10.0) }
        val indexBars = dates.take(45).map { DailyBar(it, close = 3000.0) }
        val result = YidongEngine.calculate(
            YidongInput(
                stockCode = "600519.SH",
                asOfDate = dates[45],
                calendar = TradingCalendar(dates),
                stockBars = stockBars,
                indexBars = indexBars,
                stockRealtime = RealtimeQuote(dates[45], price = 10.30, preClose = 10.0, open = 10.05, high = 10.35),
                indexRealtime = IndexRealtimeQuote(dates[45], price = 3005.0),
            ),
        )
        assertNull(result.error)
        assertNull(result.dodgeAnalysis)
        val defaultText = YidongReportFormatter.format(result, includePricePercent = true, includeDodgeGuidance = true)
        assertFalse(defaultText.contains("绕异动"))
    }

    @Test
    fun indexRallyShiftsQualifiedBandAndDetectsRallyNeeded() {
        val dates = weekdayDates(75)
        // Base day at idx 35..44: 10d min base at idx 35..43 is 18.60; idx 44 (yesterday) closes at 35.50.
        // At flat yesterday index (3645.70), 18.60 * 2 = 37.20 <= 39.05 -> prevWall = true.
        // Today (idx 45) index rallies +3.59% -> 10d trigger shifts to ceil(18.60 * 2.0359) = 37.87 (safe 37.86),
        // and the 95% floor = ceil(18.60 * 1.9859) = 36.94.
        val idxPrev = 3645.70
        val idxLive = YidongConventions.pythonRound(idxPrev * 1.0359, 2)
        val stockBars = (0..44).map { i ->
            val close = when {
                i < 40 -> 18.60
                i < 44 -> 24.0 + (i - 40) * 2.5
                else -> 35.50
            }
            DailyBar(dates[i], close = close, preClose = if (i == 0) close else 32.27)
        }
        val indexBars = (0..44).map { i -> DailyBar(dates[i], close = idxPrev) }

        val result = YidongEngine.calculate(
            YidongInput(
                stockCode = "603324.SH",
                asOfDate = dates[45],
                calendar = TradingCalendar(dates),
                stockBars = stockBars,
                indexBars = indexBars,
                stockName = "盛剑科技",
                stockRealtime = RealtimeQuote(
                    tradeDate = dates[45],
                    price = 36.57,
                    preClose = 35.50,
                    open = 34.50,
                    high = 36.90,
                    low = 34.40,
                ),
                indexRealtime = IndexRealtimeQuote(dates[45], price = idxLive),
            ),
        )

        val dodge = requireNotNull(result.dodgeAnalysis)
        assertTrue(dodge.prevWall)
        assertTrue(dodge.todayRealtimeWall)
        assertEquals(DodgeOutcome.FIRST_NEED_RALLY, dodge.outcome)
        assertEquals(37.87, dodge.tenDayTrigger, 1e-9)
        assertEquals(37.86, dodge.dodgeCeil, 1e-9)
        assertEquals(36.94, dodge.firstDeviationFloor, 1e-9)
        assertEquals(37.31, dodge.continueDeviationFloor, 1e-9)
        assertEquals(1.065, dodge.maxShadowYuan, 1e-9)
        assertEquals(1.065, dodge.minBodyYuan, 1e-9)
        assertTrue(dodge.needNewHigh)
        assertTrue(dodge.hasReachableFirstBand)
        assertEquals(false, dodge.conditions[0].passed) // dev10 < 95%
        assertEquals(true, dodge.conditions[1].passed)  // upper shadow 0.33 <= 1.065
        assertEquals(true, dodge.conditions[2].passed)  // body +2.07 >= 1.065
        assertEquals(true, dodge.conditions[3].passed)  // unsealed & above MA5

        assertEquals("需拉 +0.37 元", dodge.badgeText)

        val formatted = YidongReportFormatter.format(result, includePricePercent = true, includeDodgeGuidance = true)
        assertTrue(formatted.contains("绕异动实时"))
        assertTrue(formatted.contains("36.94 ~ 37.86"))
        assertTrue(formatted.contains("1.065"))
        assertTrue(formatted.contains("条件:"))
        // Golden compatibility: default format() without includeDodgeGuidance omits dodge section.
        val compat = YidongReportFormatter.format(result)
        assertFalse(compat.contains("绕异动"))
    }

    @Test
    fun firstEntryUses95PercentDeviationAnd3PercentUpperShadow() {
        val dates = weekdayDates(70)
        val stockBars = (0..44).map { i ->
            DailyBar(dates[i], close = if (i < 44) 5.0 else 9.50)
        }
        val indexBars = (0..44).map { i -> DailyBar(dates[i], close = 1000.0) }
        // 10d trig = 10.00, safe = 9.99, 95% floor = 9.75, limitUp = 10.45.
        val result = YidongEngine.calculate(
            YidongInput(
                stockCode = "600000.SH",
                asOfDate = dates[45],
                calendar = TradingCalendar(dates),
                stockBars = stockBars,
                indexBars = indexBars,
                stockRealtime = RealtimeQuote(
                    tradeDate = dates[45],
                    price = 9.88, // 97.6% deviation would fail the old 98% check.
                    preClose = 9.50,
                    open = 9.57, // body = 0.31 / 9.50 ≈ 3.26%
                    high = 10.07, // shadow = 0.19 / 9.50 = 2.0%, above the old 1% limit.
                ),
                indexRealtime = IndexRealtimeQuote(dates[45], price = 1000.0),
            ),
        )

        val dodge = requireNotNull(result.dodgeAnalysis)
        assertEquals(DodgeOutcome.FIRST_QUALIFIED, dodge.outcome)
        assertEquals(95.0, dodge.dev10MinFirst, 1e-9)
        assertEquals(97.0, dodge.dev10MinContinue, 1e-9)
        assertEquals(9.75, dodge.firstDeviationFloor, 1e-9)
        assertEquals(9.99, dodge.dodgeCeil, 1e-9)
        assertTrue(dodge.conditions.all { it.passed == true })
    }

    @Test
    fun intradaySpikeExhaustingUpperShadowMarksImpossible() {
        val dates = weekdayDates(70)
        val stockBars = (0..44).map { i ->
            DailyBar(dates[i], close = if (i < 44) 5.0 else 9.50)
        }
        val indexBars = (0..44).map { i -> DailyBar(dates[i], close = 1000.0) }
        // preClose = 9.50 -> maxShadow = 0.285. At high 10.30, the
        // shadow needs a close >= 10.02, above dodgeCeil 9.99.
        val result = YidongEngine.calculate(
            YidongInput(
                stockCode = "600000.SH",
                asOfDate = dates[45],
                calendar = TradingCalendar(dates),
                stockBars = stockBars,
                indexBars = indexBars,
                stockRealtime = RealtimeQuote(
                    tradeDate = dates[45],
                    price = 9.95,
                    preClose = 9.50,
                    open = 9.60,
                    high = 10.30,
                ),
                indexRealtime = IndexRealtimeQuote(dates[45], price = 1000.0),
            ),
        )

        val dodge = requireNotNull(result.dodgeAnalysis)
        assertEquals(DodgeOutcome.FIRST_IMPOSSIBLE, dodge.outcome)
        assertTrue(dodge.hasValidFirstBand)
        assertFalse(dodge.hasReachableFirstBand)
        assertTrue(dodge.blockerReason!!.contains("上影额度已耗尽"))
        assertEquals(false, dodge.conditions[1].passed)
        val report = YidongReportFormatter.format(result, includeDodgeGuidance = true)
        assertTrue(report.contains("今日窗口关闭"))
        assertFalse(report.contains("条件:"))
    }

    @Test
    fun highOpenMakingBodyUnreachableMarksImpossible() {
        val dates = weekdayDates(70)
        val stockBars = (0..44).map { i ->
            DailyBar(dates[i], close = if (i < 44) 5.0 else 9.50)
        }
        val indexBars = (0..44).map { i -> DailyBar(dates[i], close = 1000.0) }
        // preClose = 9.50 -> minBody = 0.285. open = 9.75 -> bodyMinClose = 10.04 > 9.99!
        val result = YidongEngine.calculate(
            YidongInput(
                stockCode = "600000.SH",
                asOfDate = dates[45],
                calendar = TradingCalendar(dates),
                stockBars = stockBars,
                indexBars = indexBars,
                stockRealtime = RealtimeQuote(
                    tradeDate = dates[45],
                    price = 9.95,
                    preClose = 9.50,
                    open = 9.75,
                    high = 9.96,
                ),
                indexRealtime = IndexRealtimeQuote(dates[45], price = 1000.0),
            ),
        )

        val dodge = requireNotNull(result.dodgeAnalysis)
        assertEquals(DodgeOutcome.FIRST_IMPOSSIBLE, dodge.outcome)
        assertFalse(dodge.hasReachableFirstBand)
        assertTrue(dodge.blockerReason!!.contains("实体"))
    }

    @Test
    fun triggeredAndSealedOutcomesAreSeparated() {
        val dates = weekdayDates(70)
        val stockBars = (0..44).map { i ->
            DailyBar(dates[i], close = if (i < 44) 5.0 else 9.50)
        }
        val indexBars = (0..44).map { i -> DailyBar(dates[i], close = 1000.0) }

        val triggered = YidongEngine.calculate(
            YidongInput(
                stockCode = "600000.SH",
                asOfDate = dates[45],
                calendar = TradingCalendar(dates),
                stockBars = stockBars,
                indexBars = indexBars,
                stockRealtime = RealtimeQuote(dates[45], price = 10.02, preClose = 9.50, open = 9.60, high = 10.05),
                indexRealtime = IndexRealtimeQuote(dates[45], price = 1000.0),
            ),
        )
        assertEquals(DodgeOutcome.TRIGGERED_ANOMALY, triggered.dodgeAnalysis!!.outcome)
        assertEquals(9.98, triggered.dodgeAnalysis!!.tightHang, 1e-9)
        val triggeredReport = YidongReportFormatter.format(triggered, includeDodgeGuidance = true)
        assertTrue(triggeredReport.contains("挂单"))
        assertFalse(triggeredReport.contains("首次带"))
        assertFalse(triggeredReport.contains("条件:"))

        // Index surges +20% -> today's 10d trigger jumps to 11.00 > limitUp 10.45 -> sealing at 10.45 does NOT trigger!
        val sealed = YidongEngine.calculate(
            YidongInput(
                stockCode = "600000.SH",
                asOfDate = dates[45],
                calendar = TradingCalendar(dates),
                stockBars = stockBars,
                indexBars = indexBars,
                stockRealtime = RealtimeQuote(dates[45], price = 10.45, preClose = 9.50, open = 9.80, high = 10.45),
                indexRealtime = IndexRealtimeQuote(dates[45], price = 1200.0),
            ),
        )
        assertEquals(DodgeOutcome.SEALED_LIMIT_UP, sealed.dodgeAnalysis!!.outcome)
    }

    @Test
    fun openWindowContinuationUses97FloorAndMa5() {
        val dates = weekdayDates(70)
        // Low 5.0 at idx 34 rolls out before today (idx 45); remaining 10d base from idx 35..44 is 7.50 ->
        // prev10dTrig at idx 44 = 7.50 * 2 = 15.00 > limitUp 10.45 -> prevWall = false!
        // Today's index drops to 390, pushing the trigger to 10.43 and current deviation above 97%.
        val stockBars = (0..44).map { i ->
            val c = when {
                i <= 34 -> 5.0
                i < 44 -> 7.50
                else -> 9.50
            }
            DailyBar(dates[i], close = c)
        }
        val indexBars = (0..44).map { i -> DailyBar(dates[i], close = 1000.0) }
        val result = YidongEngine.calculate(
            YidongInput(
                stockCode = "600000.SH",
                asOfDate = dates[45],
                calendar = TradingCalendar(dates),
                stockBars = stockBars,
                indexBars = indexBars,
                stockRealtime = RealtimeQuote(dates[45], price = 10.35, preClose = 9.50, open = 10.00, high = 10.40),
                indexRealtime = IndexRealtimeQuote(dates[45], price = 390.0),
            ),
        )

        val dodge = requireNotNull(result.dodgeAnalysis)
        assertFalse(dodge.prevWall)
        assertTrue(dodge.todayRealtimeWall)
        assertEquals(DodgeOutcome.CONTINUE_QUALIFIED, dodge.outcome)
        assertTrue(dodge.currentDev10 >= 97.0)
        assertEquals(true, dodge.aboveMa5)
        assertFalse(dodge.hasValidFirstBand)
        assertFalse(dodge.hasReachableFirstBand)
        assertEquals(false, dodge.conditions[0].passed)
        val report = YidongReportFormatter.format(result, includeDodgeGuidance = true)
        assertTrue(report.contains("不可首入"))
        assertTrue(report.contains("状态:"))
        assertFalse(report.contains("首次带"))
        assertFalse(report.contains("→转绕异动"))
    }

    @Test
    fun ma5FloorTightensRequiredFloorWhenLast4DaysAreHigher() {
        val dates = weekdayDates(70)
        // idx 35 = 5.0 -> 10d trig = 10.00 (safe 9.99, 95% floor = 9.75).
        // Last 4 days (41..44) = [10.0, 10.0, 10.0, 9.95] -> S4 = 39.95 -> MA5 floor = ceil(39.95 / 4) = 9.99!
        // Current price 9.94 is inside the deviation band [9.75, 9.99], yet below MA5.
        val stockBars = (0..44).map { i ->
            val c = when {
                i < 41 -> 5.0
                i < 44 -> 10.0
                else -> 9.95
            }
            DailyBar(dates[i], close = c)
        }
        val indexBars = (0..44).map { i -> DailyBar(dates[i], close = 1000.0) }
        val result = YidongEngine.calculate(
            YidongInput(
                stockCode = "600000.SH",
                asOfDate = dates[45],
                calendar = TradingCalendar(dates),
                stockBars = stockBars,
                indexBars = indexBars,
                stockRealtime = RealtimeQuote(dates[45], price = 9.94, preClose = 9.95, open = 9.60, high = 9.95),
                indexRealtime = IndexRealtimeQuote(dates[45], price = 1000.0),
            ),
        )

        val dodge = requireNotNull(result.dodgeAnalysis)
        assertEquals(9.75, dodge.firstDeviationFloor, 1e-9)
        assertEquals(9.99, dodge.ma5Floor!!, 1e-9)
        assertEquals(9.99, dodge.requiredFloor, 1e-9)
        assertEquals(false, dodge.aboveMa5)
        assertEquals(false, dodge.conditions[3].passed)
        assertEquals(DodgeOutcome.FIRST_NEED_RALLY, dodge.outcome)
    }

    @Test
    fun tomorrowWallAloneTriggersTomorrowPreview() {
        val dates = weekdayDates(70)
        // Yesterday 8.50 (limitUp today = 9.35 < 10d trig 10.00 -> prevWall = false),
        // today rallies to 9.25 -> tomorrow limitUp = 10.18 >= 10.00 -> tomorrowWall = true!
        val stockBars = (0..44).map { i ->
            DailyBar(dates[i], close = if (i < 44) 5.0 else 8.50)
        }
        val indexBars = (0..44).map { i -> DailyBar(dates[i], close = 1000.0) }
        val result = YidongEngine.calculate(
            YidongInput(
                stockCode = "600000.SH",
                asOfDate = dates[45],
                calendar = TradingCalendar(dates),
                stockBars = stockBars,
                indexBars = indexBars,
                stockRealtime = RealtimeQuote(dates[45], price = 9.25, preClose = 8.50, open = 8.60, high = 9.30),
                indexRealtime = IndexRealtimeQuote(dates[45], price = 1000.0),
            ),
        )

        val dodge = requireNotNull(result.dodgeAnalysis)
        assertFalse(dodge.prevWall)
        assertTrue(dodge.tomorrowWall)
        assertEquals(DodgeOutcome.TOMORROW_PREVIEW, dodge.outcome)
    }

    @Test
    fun afterCloseTargetSessionComputesPreOpenWatchAndBaselineRecap() {
        val dates = (0L..100L).map { LocalDate.of(2026, 1, 1).plusDays(it) }
            .filter { it.dayOfWeek.value <= 5 }
            .map { it.format(DateTimeFormatter.BASIC_ISO_DATE) }
        val calendar = DataTradingCalendar(dates, dates.first(), dates.last())

        // On date[45] (after close 15:35), date[45] itself had prevWall=true and closed at 9.95 (first dodge!).
        // targetDate advances to date[46] (PRE_OPEN_WATCH).
        val completed = (0..45).map { i ->
            val close = when {
                i < 44 -> 5.0
                i == 44 -> 9.50
                else -> 9.95
            }
            val open = if (i == 45) 9.60 else close
            val high = if (i == 45) 9.98 else close
            DataDailyBar(dates[i], open = open, close = close, high = high, low = minOf(open, close))
        }
        val idxBars = (0..45).map { i ->
            DataDailyBar(dates[i], open = 1000.0, close = 1000.0, high = 1000.0, low = 1000.0)
        }

        val controller = LocalAnalysisController(
            calendarSource = TradingCalendarSource { calendar },
            realtimeRepository = object : RealtimeQuoteRepository {
                override fun fetch(request: RealtimeRequest): RealtimeSnapshot {
                    val stock = DataRealtimeQuote(
                        code = request.canonicalStockCode,
                        name = "绕异动测试",
                        price = 9.95,
                        preClose = 9.50,
                        open = 9.60,
                        high = 9.98,
                        low = 9.55,
                        volume = 1000.0,
                        amount = 10000.0,
                        source = MarketDataSource.TENCENT,
                        fetchedAtMillis = 100L,
                    )
                    return RealtimeSnapshot(stock, null, MarketDataSource.TENCENT, null, 100L, emptyList())
                }
            },
            historicalDataSource = object : HistoricalDataSource {
                override val source = MarketDataSource.TENCENT
                override fun fetch(request: HistoricalRequest): HistoricalSeries {
                    val bars = if (request.adjustment == PriceAdjustment.QFQ) completed else idxBars
                    return HistoricalSeries(
                        code = request.canonicalCode,
                        adjustment = request.adjustment,
                        asOfDateYmd = request.normalizedAsOfDateYmd,
                        completedBars = bars.filter { it.dateYmd <= request.normalizedAsOfDateYmd },
                        asOfDateBar = null,
                        source = source,
                        fetchedAtMillis = 100L,
                        isolateAsOfDateBar = request.isolateAsOfDateBar,
                    )
                }
            },
        )

        val d = LocalDate.parse(dates[45], DateTimeFormatter.BASIC_ISO_DATE)
        val millis = ZonedDateTime.of(d.year, d.monthValue, d.dayOfMonth, 15, 35, 0, 0, ZoneId.of("Asia/Shanghai"))
            .toInstant().toEpochMilli()
        val res = controller.calculate(AnalysisRequest("600000", millis))
        check(res is AnalysisResult.Report)
        val structured = requireNotNull(res.structured)
        val dodge = requireNotNull(structured.dodgeAnalysis)
        assertTrue(dodge.isPreviewSession)
        assertEquals(DodgeOutcome.PRE_OPEN_WATCH, dodge.outcome)
        assertTrue(dodge.prevWall)
        val recap = requireNotNull(dodge.baselineRecap)
        assertTrue(recap.qualifiesFirst)
        assertTrue(recap.summary.contains("已达首次绕异动"))
        assertTrue(res.text.contains("绕异动预判"))
        assertTrue(res.text.contains("开盘门槛:"))
        assertFalse(res.text.contains("开盘后"))
    }

    private fun weekdayDates(count: Int): List<String> {
        val out = ArrayList<String>(count)
        var d = LocalDate.of(2026, 9, 1)
        while (out.size < count) {
            if (d.dayOfWeek.value <= 5) out += d.format(DateTimeFormatter.BASIC_ISO_DATE)
            d = d.plusDays(1)
        }
        return out
    }
}
