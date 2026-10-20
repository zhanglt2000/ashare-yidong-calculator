package com.zhanglt2000.yidong

import com.zhanglt2000.yidong.engine.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import org.junit.Test
import org.junit.Assert.*

class BoardStartDateTest {
    @Test fun includingTodayAddsItsFullBoardWithoutUsingCurrentPriceAsPreviousClose() {
        val dates = (0L..140L).map { LocalDate.of(2026, 1, 1).plusDays(it) }
            .filter { it.dayOfWeek.value <= 5 }
            .map { it.format(DateTimeFormatter.BASIC_ISO_DATE) }
        val input = YidongInput(
            stockCode = "600664.SH", asOfDate = dates[60], calendar = TradingCalendar(dates),
            stockBars = dates.take(60).map { DailyBar(it, 10.0) },
            indexBars = dates.take(60).map { DailyBar(it, 3000.0) },
            stockRealtime = RealtimeQuote(dates[60], 11.0, 10.0),
            indexRealtime = IndexRealtimeQuote(dates[60], 3000.0),
            boardStartDate = dates[60],
        )
        val today = YidongEngine.calculate(input)
        val tomorrow = YidongEngine.calculate(input.copy(boardStartDate = dates[61]))
        val included = requireNotNull(today.boardPath)
        val excluded = requireNotNull(tomorrow.boardPath)
        assertEquals(dates[60], included.rows.first().date)
        assertEquals(11.0, included.rows.first().limitUp, 1e-9)
        assertEquals(10.0, included.rows.first().cumulativeChange, 1e-9)
        assertEquals(7, included.leadCount)
        assertEquals(dates[61], excluded.rows.first().date)
        assertEquals(12.1, excluded.rows.first().limitUp, 1e-9)
        assertEquals(6, excluded.leadCount)
        assertEquals(today.windowResults, tomorrow.windowResults)
        assertEquals(today.tailStrategy, tomorrow.tailStrategy)
        assertEquals(today.recentTriggers, tomorrow.recentTriggers)
        val report = YidongReportFormatter.format(today, includePricePercent = true)
        assertTrue(report.contains("安全: 19.99（较昨收 +99.90%）"))
        assertTrue(report.contains("触线: 20.00（较昨收 +100.00%）"))
        // Tomorrow's displayed price pct still uses 10.00, not the 11.00 current price.
        assertTrue(report.contains("触线: 20.00（较昨收 +100.00%） (次日+81.82%触发)"))
    }
}
