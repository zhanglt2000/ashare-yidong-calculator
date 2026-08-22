package com.zhanglt2000.yidong

import com.zhanglt2000.yidong.engine.DailyBar
import com.zhanglt2000.yidong.engine.IndexRealtimeQuote
import com.zhanglt2000.yidong.engine.RealtimeQuote
import com.zhanglt2000.yidong.engine.TradingCalendar
import com.zhanglt2000.yidong.engine.YidongConventions
import com.zhanglt2000.yidong.engine.YidongEngine
import com.zhanglt2000.yidong.engine.YidongInput
import com.zhanglt2000.yidong.engine.YidongReportFormatter
import java.security.MessageDigest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import org.junit.Test

/** Character-level golden produced by local_port/reference_engine.py. */
class PythonParityGoldenTest {
    @Test
    fun syntheticMainboardReportMatchesPythonCoreByteForByte() {
        val allDates = weekdaySessions(LocalDate.of(2025, 10, 1), 96)
        val asOf = allDates[70]
        var previousClose = 10.0
        val stockBars = allDates.take(70).mapIndexed { ordinal, day ->
            val close = YidongConventions.pythonRound(
                10.0 + ordinal * 0.037 + (ordinal % 7) * 0.113,
                4,
            )
            DailyBar(
                tradeDate = day,
                close = close,
                preClose = previousClose,
            ).also { previousClose = close }
        }
        val indexBars = allDates.take(70).mapIndexed { ordinal, day ->
            DailyBar(
                tradeDate = day,
                close = YidongConventions.pythonRound(
                    3000.0 + ordinal * 2.7 + (ordinal % 5) * 1.3,
                    4,
                ),
            )
        }
        val result = YidongEngine.calculate(
            YidongInput(
                stockCode = "600664.SH",
                asOfDate = asOf,
                calendar = TradingCalendar(allDates),
                stockBars = stockBars,
                indexBars = indexBars,
                indexCode = "000002.SH",
                stockName = "金标主板",
                stockRealtime = RealtimeQuote(
                    tradeDate = asOf,
                    price = YidongConventions.pythonRound(stockBars.last().close * 1.0213, 4),
                    preClose = stockBars.last().close,
                    source = "腾讯",
                ),
                indexRealtime = IndexRealtimeQuote(
                    tradeDate = asOf,
                    price = YidongConventions.pythonRound(indexBars.last().close * 1.0017, 4),
                    source = "腾讯",
                ),
                dailySourceLabel = "Tushare日线",
                recentCloseSourceLabel = "Tushare最近收盘",
                boardHorizon = 20,
            ),
        )
        check(result.error == null) { result.error.orEmpty() }
        val report = YidongReportFormatter.format(result)
        val actualHash = MessageDigest.getInstance("SHA-256")
            .digest(report.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val expectedHash = "a295b83d6f9ba37f7509ae711bb7d015ef9ef6a744a758df91abbb26c8489fcc"
        check(actualHash == expectedHash) {
            "Python report hash $expectedHash, Kotlin report hash $actualHash\n$report"
        }
    }

    @Test
    fun growthBoardReportMatchesPythonCoreByteForByte() {
        assertPythonHash(
            label = "growth_realtime",
            code = "300001.SZ",
            name = "金标创业板",
            indexCode = "399102.SZ",
            expectedHash = "f61ef196d12cc184ca88dc9b6b9b540e526952aa127870140c3fc057ab969204",
        )
    }

    @Test
    fun bseReportMatchesPythonCoreByteForByte() {
        assertPythonHash(
            label = "bse_realtime",
            code = "830001.BJ",
            name = "金标北交所",
            indexCode = "899050.BJ",
            expectedHash = "be86e91651a724ac9040edf5c5040d5fb2225abcc36ab79f9d7f4816d7982909",
        )
    }

    @Test
    fun suspendedStockFloorLookupMatchesPythonCoreByteForByte() {
        assertPythonHash(
            label = "suspended_floor",
            code = "600664.SH",
            name = "金标主板",
            indexCode = "000002.SH",
            suspendedOffsets = setOf(50),
            expectedHash = "a295b83d6f9ba37f7509ae711bb7d015ef9ef6a744a758df91abbb26c8489fcc",
        )
    }

    @Test
    fun afterCloseReportMatchesPythonCoreByteForByte() {
        assertPythonHash(
            label = "mainboard_after_close",
            code = "600664.SH",
            name = "金标主板",
            indexCode = "000002.SH",
            includeAsOfBar = true,
            expectedHash = "ea0a0b051e353b7da4fb0852f8fc71adc66d73c8bcbac236637e09a6c86436bd",
        )
    }

    private fun assertPythonHash(
        label: String,
        code: String,
        name: String,
        indexCode: String,
        includeAsOfBar: Boolean = false,
        suspendedOffsets: Set<Int> = emptySet(),
        expectedHash: String,
    ) {
        val allDates = weekdaySessions(LocalDate.of(2025, 10, 1), 96)
        val asOf = allDates[70]
        val completedCount = 70 + if (includeAsOfBar) 1 else 0
        var previousClose = 10.0
        val stockBars = buildList {
            allDates.take(completedCount).forEachIndexed { ordinal, day ->
                if (ordinal in suspendedOffsets) return@forEachIndexed
                val close = YidongConventions.pythonRound(
                    10.0 + ordinal * 0.037 + (ordinal % 7) * 0.113,
                    4,
                )
                add(DailyBar(tradeDate = day, close = close, preClose = previousClose))
                previousClose = close
            }
        }
        val indexBars = allDates.take(completedCount).mapIndexed { ordinal, day ->
            DailyBar(
                tradeDate = day,
                close = YidongConventions.pythonRound(
                    3000.0 + ordinal * 2.7 + (ordinal % 5) * 1.3,
                    4,
                ),
            )
        }
        val useRealtime = !includeAsOfBar && stockBars.last().tradeDate < asOf
        val result = YidongEngine.calculate(
            YidongInput(
                stockCode = code,
                asOfDate = asOf,
                calendar = TradingCalendar(allDates),
                stockBars = stockBars,
                indexBars = indexBars,
                indexCode = indexCode,
                stockName = name,
                stockRealtime = if (useRealtime) {
                    RealtimeQuote(
                        tradeDate = asOf,
                        price = YidongConventions.pythonRound(stockBars.last().close * 1.0213, 4),
                        preClose = stockBars.last().close,
                        source = "腾讯",
                    )
                } else {
                    null
                },
                indexRealtime = if (useRealtime) {
                    IndexRealtimeQuote(
                        tradeDate = asOf,
                        price = YidongConventions.pythonRound(indexBars.last().close * 1.0017, 4),
                        source = "腾讯",
                    )
                } else {
                    null
                },
                dailySourceLabel = "Tushare日线",
                recentCloseSourceLabel = "Tushare最近收盘",
                boardHorizon = 20,
            ),
        )
        check(result.error == null) { "$label: ${result.error.orEmpty()}" }
        val report = YidongReportFormatter.format(result)
        val actualHash = MessageDigest.getInstance("SHA-256")
            .digest(report.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        check(actualHash == expectedHash) {
            "$label: Python report hash $expectedHash, Kotlin report hash $actualHash\n$report"
        }
    }

    private fun weekdaySessions(start: LocalDate, count: Int): List<String> {
        val result = ArrayList<String>(count)
        var current = start
        while (result.size < count) {
            if (current.dayOfWeek.value <= 5) {
                result += current.format(DateTimeFormatter.BASIC_ISO_DATE)
            }
            current = current.plusDays(1)
        }
        return result
    }
}
