package com.yidong.calc

import com.yidong.calc.data.DailyBar
import com.yidong.calc.data.HistoricalDataSource
import com.yidong.calc.data.HistoricalRequest
import com.yidong.calc.data.HistoricalSeries
import com.yidong.calc.data.MarketDataSource
import com.yidong.calc.data.PriceAdjustment
import com.yidong.calc.data.RealtimeQuote
import com.yidong.calc.data.RealtimeQuoteRepository
import com.yidong.calc.data.RealtimeRequest
import com.yidong.calc.data.RealtimeSnapshot
import com.yidong.calc.data.TradingCalendar
import com.yidong.calc.data.TradingCalendarSource
import com.yidong.calc.ui.AnalysisRequest
import com.yidong.calc.ui.AnalysisResult
import com.yidong.calc.ui.LocalAnalysisController
import com.yidong.calc.ui.MarketSessionPolicy
import com.yidong.calc.ui.boardSummary
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import org.junit.Test

class LocalPipelineTest {
    @Test
    fun boardStartsTodayUntil1500ThenSkipsWeekendAndFixtureHoliday() {
        val calendar = forecastCalendar()
        for ((hour, minute) in listOf(0 to 0, 8 to 30, 9 to 14, 9 to 15, 9 to 30, 11 to 30, 14 to 59)) {
            check(MarketSessionPolicy.boardStartDate(calendar, shanghaiMillis(2026, 3, 20, hour, minute)) == "20260320")
        }
        for ((hour, minute) in listOf(15 to 0, 15 to 29, 15 to 30, 23 to 59)) {
            check(MarketSessionPolicy.boardStartDate(calendar, shanghaiMillis(2026, 3, 20, hour, minute)) == "20260324")
        }
        for (day in 21..23) {
            check(MarketSessionPolicy.boardStartDate(calendar, shanghaiMillis(2026, 3, day, 0, 0)) == "20260324")
        }
    }

    @Test
    fun forecastUsesShanghaiTimeRegardlessOfPhoneTimezone() {
        val original = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"))
            val calendar = forecastCalendar()
            check(MarketSessionPolicy.boardStartDate(calendar, shanghaiMillis(2026, 3, 19, 23, 59)) == "20260320")
            check(MarketSessionPolicy.boardStartDate(calendar, shanghaiMillis(2026, 3, 20, 0, 0)) == "20260320")
            check(MarketSessionPolicy.boardStartDate(calendar, shanghaiMillis(2026, 3, 20, 15, 0)) == "20260324")
        } finally { java.util.TimeZone.setDefault(original) }
    }

    @Test
    fun preOpenAndIntradayIncludeTodayAndUsePreviousCloseForFirstLimit() {
        val calendar = forecastCalendar()
        for ((hour, minute) in listOf(0 to 0, 8 to 0, 9 to 14, 9 to 15, 10 to 0, 14 to 59)) {
            val result = forecastReport(calendar, hour, minute)
            val board = requireNotNull(result.structured!!.boardPath)
            check(board.rows.first().date == "20260320")
            check(board.referenceDate == "20260319")
            check(board.rows.size == 20)
            val beforeRealtime = hour < 9 || (hour == 9 && minute < 15)
            val expectedPrevious = if (beforeRealtime) result.structured!!.priceNow!! else 13.3
            check(kotlin.math.abs(board.referencePrice!! - expectedPrevious) < 1e-8)
            val expectedLimit = com.yidong.calc.engine.YidongConventions.round2(expectedPrevious * 1.1)
            check(kotlin.math.abs(board.rows.first().limitUp - expectedLimit) < 1e-8)
            check(result.text.contains("起算 20260320（第1板）"))
            val summary = boardSummary(result.structured!!, "20260320")
            check(summary.size == 2)
            check(summary[1].contains("（含今日）"))
            check(summary[1].endsWith("最多可连续${board.longestCount}个满板"))
            println("BOARD_AUDIT ${hour}:${minute.toString().padStart(2, '0')} start=${board.rows.first().date} base=${board.referenceDate}@${board.referencePrice} limit=${board.rows.first().limitUp}")
        }
    }

    @Test
    fun afterCloseStartsNextSessionWithCurrentCloseInsteadOfYesterday() {
        val calendar = forecastCalendar()
        for ((hour, minute) in listOf(15 to 0, 15 to 29, 15 to 30, 16 to 0, 23 to 59)) {
            val result = forecastReport(calendar, hour, minute)
            val board = requireNotNull(result.structured!!.boardPath)
            check(board.rows.first().date == "20260324")
            check(board.referenceDate == "20260320")
            check(board.referencePrice == result.structured!!.priceNow)
            val expectedLimit = com.yidong.calc.engine.YidongConventions.round2(result.structured!!.priceNow!! * 1.1)
            check(kotlin.math.abs(board.rows.first().limitUp - expectedLimit) < 1e-8)
            val summary = boardSummary(result.structured!!, "20260320")
            check(summary.size == 2)
            check(summary[1].contains("（从下一交易日起）"))
            check(!summary[1].contains("含今日"))
            check(summary[1].endsWith("最多可连续${board.longestCount}个满板"))
            println("BOARD_AUDIT ${hour}:${minute.toString().padStart(2, '0')} start=${board.rows.first().date} base=${board.referenceDate}@${board.referencePrice} limit=${board.rows.first().limitUp}")
        }
    }

    @Test
    fun missingClosingDataSkipsForecastInsteadOfInventingClosingBase() {
        val calendar = forecastCalendar()
        val result = LocalAnalysisController(
            TradingCalendarSource { calendar },
            object : RealtimeQuoteRepository {
                override fun fetch(request: RealtimeRequest): RealtimeSnapshot =
                    throw com.yidong.calc.data.MarketDataException("offline fixture")
            },
            FakeHistory(calendar),
        ).calculate(AnalysisRequest("600664", shanghaiMillis(2026, 3, 20, 15, 0)))
        check(result is AnalysisResult.Report)
        check(result.structured!!.boardPath == null)
        check(result.structured!!.boardPathSkipReason!!.contains("缺少20260320 的收盘基准"))
    }

    private fun forecastCalendar(): TradingCalendar {
        // March 23 is deliberately excluded to exercise a synthetic market holiday.
        val dates = (0L..180L).map { LocalDate.of(2026, 1, 1).plusDays(it) }
            .filter { it.dayOfWeek.value <= 5 && it != LocalDate.of(2026, 3, 23) }
            .map { it.format(DateTimeFormatter.BASIC_ISO_DATE) }
        return TradingCalendar(dates, "20260101", "20260630")
    }

    private fun forecastReport(calendar: TradingCalendar, hour: Int, minute: Int): AnalysisResult.Report {
        val result = LocalAnalysisController(TradingCalendarSource { calendar }, FakeRealtime(), FakeHistory(calendar))
            .calculate(AnalysisRequest("600664", shanghaiMillis(2026, 3, 20, hour, minute)))
        check(result is AnalysisResult.Report) { "Unexpected report: $result" }
        return result
    }

    @Test
    fun marketSessionPolicySeparatesPreOpenLiveAndAfterClose() {
        val calendar = TradingCalendar(
            openDates = listOf("20260814", "20260817", "20260818"),
            startDateYmd = "20260801",
            endDateYmd = "20260831",
        )

        val preOpen = MarketSessionPolicy.evaluationDate(calendar, shanghaiMillis(2026, 8, 17, 8, 30))
        check(preOpen.asOfDateYmd == "20260814")
        check(!preOpen.isolateAsOfDateBar)
        check(!preOpen.allowRealtime)
        check(preOpen.targetDateYmd == "20260817")

        val live = MarketSessionPolicy.evaluationDate(calendar, shanghaiMillis(2026, 8, 17, 10, 0))
        check(live.asOfDateYmd == "20260817")
        check(live.isolateAsOfDateBar)
        check(live.allowRealtime)
        check(live.targetDateYmd == "20260817")

        val atCloseReady = MarketSessionPolicy.evaluationDate(calendar, shanghaiMillis(2026, 8, 17, 15, 30))
        check(atCloseReady.asOfDateYmd == "20260817")
        check(!atCloseReady.isolateAsOfDateBar)
        check(atCloseReady.allowRealtime)
        check(atCloseReady.targetDateYmd == "20260817")

        val afterClose = MarketSessionPolicy.evaluationDate(calendar, shanghaiMillis(2026, 8, 17, 15, 31))
        check(afterClose.asOfDateYmd == "20260817")
        check(!afterClose.isolateAsOfDateBar)
        check(afterClose.allowRealtime)
        check(afterClose.targetDateYmd == "20260818")

        val evening = MarketSessionPolicy.evaluationDate(calendar, shanghaiMillis(2026, 8, 17, 16, 0))
        check(evening.asOfDateYmd == "20260817")
        check(!evening.isolateAsOfDateBar)
        check(evening.allowRealtime)
        check(evening.targetDateYmd == "20260818")
    }

    @Test
    fun marketSessionPolicyDoesNotUseRealtimeOnNonTradingDay() {
        val calendar = TradingCalendar(
            openDates = listOf("20260814", "20260817"),
            startDateYmd = "20260801",
            endDateYmd = "20260831",
        )
        val weekend = MarketSessionPolicy.evaluationDate(calendar, shanghaiMillis(2026, 8, 16, 12, 0))
        check(weekend.asOfDateYmd == "20260814")
        check(!weekend.isolateAsOfDateBar)
        check(!weekend.allowRealtime)
        check(weekend.targetDateYmd == "20260817")
    }

    @Test
    fun fullControllerBuildsReportWithoutCloudFunction() {
        val dates = (0L..130L).map {
            LocalDate.of(2026, 1, 1).plusDays(it).format(DateTimeFormatter.BASIC_ISO_DATE)
        }
        val calendar = TradingCalendar(
            openDates = dates,
            startDateYmd = dates.first(),
            endDateYmd = dates.last(),
        )
        val history = FakeHistory(calendar)
        val realtime = FakeRealtime()
        val controller = LocalAnalysisController(
            calendarSource = TradingCalendarSource { calendar },
            realtimeRepository = realtime,
            historicalDataSource = history,
        )

        val result = controller.calculate(
            AnalysisRequest(
                normalizedCode = "600664",
                requestedAtEpochMillis = shanghaiMillis(2026, 3, 20, 10, 0),
            ),
        )

        check(result is AnalysisResult.Report) { "unexpected result: $result" }
        check(result.text.contains("测试股份 (600664.SH)"))
        check(result.text.contains("实时(腾讯)"))
        check(result.text.contains("尾盘策略"))
        check(result.text.contains("价格旁 pct 均较昨收 13.30"))
        check(result.text.contains("（较昨收 "))
        check(result.dataStatus.contains("本地引擎"))
        check(result.dataStatus.contains("个股腾讯实时"))
        check(realtime.calls == 1)
        check(history.adjustments == listOf(PriceAdjustment.QFQ, PriceAdjustment.NONE))
    }

    @Test
    fun afterCloseFetchesNameWithoutUsingRealtimePrice() {
        val dates = (0L..130L).map {
            LocalDate.of(2026, 1, 1).plusDays(it).format(DateTimeFormatter.BASIC_ISO_DATE)
        }
        val calendar = TradingCalendar(
            openDates = dates,
            startDateYmd = dates.first(),
            endDateYmd = dates.last(),
        )
        val realtime = FakeRealtime()
        val controller = LocalAnalysisController(
            calendarSource = TradingCalendarSource { calendar },
            realtimeRepository = realtime,
            historicalDataSource = FakeHistory(calendar),
        )

        val at1530 = controller.calculate(
            AnalysisRequest(
                normalizedCode = "600664",
                requestedAtEpochMillis = shanghaiMillis(2026, 3, 20, 15, 30),
            ),
        )
        check(at1530 is AnalysisResult.Report) { "unexpected result: $at1530" }
        check(at1530.structured?.today == "20260320")
        check(at1530.text.contains("20260320 [收盘]"))
        check(!at1530.dataStatus.contains("实时"))

        val result = controller.calculate(
            AnalysisRequest(
                normalizedCode = "600664",
                requestedAtEpochMillis = shanghaiMillis(2026, 3, 20, 15, 31),
            ),
        )

        check(result is AnalysisResult.Report) { "unexpected result: $result" }
        check(result.structured?.today == "20260321")
        check(result.structured?.baselineDate == "20260320")
        check(result.text.contains("异动计算器 · 测试股份 (600664.SH)"))
        check(result.text.contains("20260321 [待开盘(03-20收)]"))
        check(!result.text.contains("实时(腾讯)"))
        check(!result.dataStatus.contains("实时"))
        check(result.intraday == null)
        check(realtime.calls == 2)
    }

    @Test
    fun after1531FallsBackToClosingRealtimeQuoteWhenDailyBarsLag() {
        val calendar = forecastCalendar()
        val laggingHistory = object : HistoricalDataSource {
            private val delegate = FakeHistory(calendar)
            override val source = MarketDataSource.TENCENT
            override fun fetch(request: HistoricalRequest): HistoricalSeries {
                // Simulate daily feed not yet containing 20260320 at 15:31.
                val full = delegate.fetch(request)
                val trimmed = full.completedBars.filter { it.normalizedDateYmd < "20260320" }
                return full.copy(completedBars = trimmed)
            }
        }
        val result = LocalAnalysisController(
            calendarSource = TradingCalendarSource { calendar },
            realtimeRepository = FakeRealtime(),
            historicalDataSource = laggingHistory,
        ).calculate(
            AnalysisRequest(
                normalizedCode = "600664",
                requestedAtEpochMillis = shanghaiMillis(2026, 3, 20, 15, 31),
            ),
        )
        check(result is AnalysisResult.Report) { "unexpected result: $result" }
        val structured = requireNotNull(result.structured)
        check(structured.today == "20260324")
        check(structured.baselineDate == "20260320")
        check(structured.preClose == 13.4)
        check(structured.baselinePreClose == 13.3)
        check(structured.boardPath?.rows?.first()?.date == "20260324")
        check(structured.boardPath?.referenceDate == "20260320")
        check(structured.boardPath?.referencePrice == 13.4)
    }

    @Test
    fun after1531UsesRealtimeIndexWhenOnlyTheIndexDailyBarLags() {
        val calendar = forecastCalendar()
        val history = object : HistoricalDataSource {
            private val delegate = FakeHistory(calendar)
            override val source = MarketDataSource.TENCENT
            override fun fetch(request: HistoricalRequest): HistoricalSeries {
                val full = delegate.fetch(request)
                return if (request.adjustment == PriceAdjustment.NONE) {
                    full.copy(completedBars = full.completedBars.dropLast(1))
                } else {
                    full
                }
            }
        }
        val request = AnalysisRequest("600664", shanghaiMillis(2026, 3, 20, 15, 31))
        val result = LocalAnalysisController(
            calendarSource = TradingCalendarSource { calendar },
            realtimeRepository = FakeRealtime(),
            historicalDataSource = history,
        ).calculate(request)

        check(result is AnalysisResult.Report) { "unexpected result: $result" }
        val structured = requireNotNull(result.structured)
        check(structured.today == "20260324")
        check(structured.baselineDate == "20260320")
        check(structured.priceNow == history.fetch(
            HistoricalRequest("600664", PriceAdjustment.QFQ, "20260320", isolateAsOfDateBar = false),
        ).completedBars.last().close)
        check(structured.indexNow == 3080.0)
        check(structured.windowResults.all { it.currentIndex == 3080.0 })
        check("指数腾讯实时" in result.dataStatus)
        check("个股腾讯实时" !in result.dataStatus)
    }

    private class FakeHistory(private val calendar: TradingCalendar) : HistoricalDataSource {
        override val source = MarketDataSource.TENCENT
        val adjustments = mutableListOf<PriceAdjustment>()

        override fun fetch(request: HistoricalRequest): HistoricalSeries {
            adjustments += request.adjustment
            val eligible = calendar.openDates.filter { it <= request.normalizedAsOfDateYmd }
            val completedDates = if (request.isolateAsOfDateBar) {
                eligible.filter { it < request.normalizedAsOfDateYmd }
            } else {
                eligible
            }
            val bars = completedDates.mapIndexed { index, date ->
                bar(date, index, request.adjustment)
            }
            val sameDate = if (request.isolateAsOfDateBar) {
                bar(request.normalizedAsOfDateYmd, eligible.lastIndex, request.adjustment)
            } else {
                null
            }
            return HistoricalSeries(
                code = request.canonicalCode,
                adjustment = request.adjustment,
                asOfDateYmd = request.normalizedAsOfDateYmd,
                completedBars = bars,
                asOfDateBar = sameDate,
                source = source,
                fetchedAtMillis = 100L,
                isolateAsOfDateBar = request.isolateAsOfDateBar,
            )
        }

        private fun bar(date: String, index: Int, adjustment: PriceAdjustment): DailyBar {
            val close = if (adjustment == PriceAdjustment.QFQ) 10.0 + index * 0.03 else 3000.0 + index
            return DailyBar(
                dateYmd = date,
                open = close,
                close = close,
                high = close + 0.1,
                low = close - 0.1,
                volume = 1_000.0 + index,
            )
        }
    }

    private class FakeRealtime : RealtimeQuoteRepository {
        var calls = 0

        override fun fetch(request: RealtimeRequest): RealtimeSnapshot {
            calls++
            val stock = RealtimeQuote(
                code = request.canonicalStockCode,
                name = "测试股份",
                price = 13.4,
                preClose = 13.3,
                open = 13.2,
                high = 13.5,
                low = 13.1,
                volume = 10_000.0,
                amount = 1_000_000.0,
                source = MarketDataSource.TENCENT,
                fetchedAtMillis = 200L,
            )
            val index = RealtimeQuote(
                code = request.canonicalIndexCode,
                name = "上证A股",
                price = 3080.0,
                preClose = 3075.0,
                open = 3076.0,
                high = 3085.0,
                low = 3070.0,
                volume = null,
                amount = null,
                source = MarketDataSource.TENCENT,
                fetchedAtMillis = 200L,
            )
            return RealtimeSnapshot(
                stock = stock,
                index = index,
                stockSource = MarketDataSource.TENCENT,
                indexSource = MarketDataSource.TENCENT,
                fetchedAtMillis = 200L,
                diagnostics = emptyList(),
            )
        }
    }

    private fun shanghaiMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
    ): Long = ZonedDateTime.of(
        year,
        month,
        day,
        hour,
        minute,
        0,
        0,
        ZoneId.of("Asia/Shanghai"),
    ).toInstant().toEpochMilli()
}
