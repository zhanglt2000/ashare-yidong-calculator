package com.yidong.calc

import com.yidong.calc.engine.*
import com.yidong.calc.ui.boardSummary
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*

class JiuyangBoardRegressionTest {
    @Test fun replayOctober28Snapshot() {
        val data = JSONObject(javaClass.getResource("/jiuyang-20261028.json")!!.readText())
        fun bars(key: String): List<DailyBar> {
            val rows = data.getJSONArray(key)
            return (0 until rows.length()).map { i ->
                val row = rows.getJSONArray(i)
                DailyBar(row.getString(0).replace("-", ""), row.getDouble(2))
            }
        }
        val dates = data.getJSONArray("openDates")
        val calendar = TradingCalendar((0 until dates.length()).map { dates.getString(it) })
        for (start in listOf("20261028", "20261029")) {
            val result = YidongEngine.calculate(YidongInput(
                stockCode = "002242.SZ", stockName = "九阳股份", asOfDate = "20261028",
                calendar = calendar, stockBars = bars("stock"), indexBars = bars("index"),
                boardStartDate = start,
            ))
            check(result.error == null) { result.error!! }
            assertEquals(21.34, result.preClose!!, 1e-9)
            assertEquals(23.47, result.limitUp!!, 1e-9)
            assertEquals(24.31, result.windowResults.minOf { it.safe }, 1e-9)
            val summary = boardSummary(result, "20261028")
            val window = if (start == "20261028") "13天（含今日）" else "12天（从下一交易日起）"
            assertEquals(listOf(
                "今日涨停不会触发异动",
                "下一个连板窗口需压异动：$window，最多可连续6个满板",
            ), summary)
            val path = requireNotNull(result.boardPath)
            assertEquals(start, path.rows.first().date)
            if (start == "20261029") {
                assertEquals(12, path.rows.indexOfFirst { it.isBoard })
                assertEquals(12, path.longestStartIndex)
            } else {
                assertTrue(path.rows.first().isBoard)
                assertEquals(13, path.longestStartIndex)
            }
            assertEquals("20261116", path.rows[path.longestStartIndex].date)
            assertEquals(6, path.longestCount)
            val blocked = boardSummary(result.copy(limitUp = 24.32), "20261028")
            assertEquals("今日涨停会触发异动", blocked.first())
        }
    }
}
