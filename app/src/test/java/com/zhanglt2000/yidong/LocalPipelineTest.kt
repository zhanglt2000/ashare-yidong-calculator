package com.zhanglt2000.yidong

import com.zhanglt2000.yidong.data.DailyBar
import com.zhanglt2000.yidong.data.HistoricalDataSource
import com.zhanglt2000.yidong.data.HistoricalRequest
import com.zhanglt2000.yidong.data.HistoricalSeries
import com.zhanglt2000.yidong.data.MarketDataSource
import com.zhanglt2000.yidong.data.PriceAdjustment
import com.zhanglt2000.yidong.data.RealtimeQuote
import com.zhanglt2000.yidong.data.RealtimeQuoteRepository
import com.zhanglt2000.yidong.data.RealtimeRequest
import com.zhanglt2000.yidong.data.RealtimeSnapshot
import com.zhanglt2000.yidong.data.TradingCalendar
import com.zhanglt2000.yidong.data.TradingCalendarSource
import com.zhanglt2000.yidong.ui.AnalysisRequest
import com.zhanglt2000.yidong.ui.AnalysisResult
import com.zhanglt2000.yidong.ui.LocalAnalysisController
import com.zhanglt2000.yidong.ui.MarketSessionPolicy
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import org.junit.Test

class LocalPipelineTest {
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

        val live = MarketSessionPolicy.evaluationDate(calendar, shanghaiMillis(2026, 8, 17, 10, 0))
        check(live.asOfDateYmd == "20260817")
        check(live.isolateAsOfDateBar)
        check(live.allowRealtime)

        val afterClose = MarketSessionPolicy.evaluationDate(calendar, shanghaiMillis(2026, 8, 17, 16, 0))
        check(afterClose.asOfDateYmd == "20260817")
        check(!afterClose.isolateAsOfDateBar)
        check(afterClose.allowRealtime)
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

        val result = controller.calculate(
            AnalysisRequest(
                normalizedCode = "600664",
                requestedAtEpochMillis = shanghaiMillis(2026, 3, 20, 16, 0),
            ),
        )

        check(result is AnalysisResult.Report) { "unexpected result: $result" }
        check(result.text.contains("异动计算器 · 测试股份 (600664.SH)"))
        check(result.text.contains("[收盘]"))
        check(!result.text.contains("实时(腾讯)"))
        check(!result.dataStatus.contains("实时"))
        check(realtime.calls == 1)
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
