package com.yidong.calc

import com.yidong.calc.engine.*
import com.yidong.calc.ui.boardSummary
import org.junit.Assert.*
import org.junit.Test

class BoardSummaryTest {
    private fun result(board: BoardPathResult?): YidongResult = YidongResult(
        stockCode = "600664.SH", stockName = "测试", indexCode = "000001.SH", limitPct = 0.1,
        today = "20261019", limitUp = 11.0,
        rules = listOf(CalculationRule(10, 100.0, "10日")),
        windowResults = listOf(WindowResult(
            "10日", 100.0, "20261001", 10.0, 3000.0, 3000.0, 0.0, 10.0,
            11.01, 11.01, 11.0, "20261002", 10.0, 11.01, 11.01, 11.0, 10, 10,
        )),
        boardPath = board,
    )

    private fun path(vararg full: Boolean): BoardPathResult {
        val rows = full.mapIndexed { i, isBoard ->
            BoardPathRow("202610${19 + i}", if (isBoard) 11.0 else 10.9, 11.0, if (isBoard) 11.0 else 10.9,
                isBoard, "10日", "20261001", 0.0)
        }
        val runs = full.indices.filter { full[it] }.map { start ->
            start to full.drop(start).takeWhile { it }.size
        }
        val longest = runs.maxByOrNull { it.second } ?: (0 to 0)
        return BoardPathResult(rows, full.takeWhile { it }.size, longest.second,
            longest.first, null, 100.0, 7)
    }

    @Test fun safeTodayAndLaterLongestWindowHaveSeparateLines() {
        assertEquals(listOf(
            "今日涨停不会触发异动",
            "下一个连板窗口需压异动：2天（含今日），最多可连续3个满板",
        ), boardSummary(result(path(true, false, true, true, true)), "20261019"))
    }

    @Test fun blockedTodayPreservesOriginalLongestWindowSelection() {
        val blocked = result(path(false, true, false, true, true)).copy(limitUp = 11.01)
        assertEquals(listOf(
            "今日涨停会触发异动",
            "下一个连板窗口需压异动：3天（含今日），最多可连续2个满板",
        ), boardSummary(blocked, "20261019"))
    }

    @Test fun consecutiveBlockedDaysAreCounted() {
        assertEquals("下一个连板窗口需压异动：2天（含今日），最多可连续2个满板",
            boardSummary(result(path(false, false, true, true)), "20261019")[1])
    }

    @Test fun allSafeNeedsNoWaitOrDuplicateWindow() {
        assertEquals(listOf("今日涨停不会触发异动", "下一个连板窗口需压异动：0天（含今日），最多可连续3个满板"),
            boardSummary(result(path(true, true, true)), "20261019"))
    }

    @Test fun noSafeWindowDoesNotInventAWait() {
        assertEquals("下一个连板窗口：测算期内暂无",
            boardSummary(result(path(false, false, false)), "20261019")[1])
    }

    @Test fun afterCloseExcludesTodayAndStartsNextSession() {
        val board = path(false, false, true, true)
        val tomorrow = board.copy(rows = board.rows.mapIndexed { i, row -> row.copy(date = "202610${20 + i}") })
        assertEquals("下一个连板窗口需压异动：2天（从下一交易日起），最多可连续2个满板",
            boardSummary(result(tomorrow), "20261019")[1])
    }

    @Test fun afterCloseWithImmediateWindowDoesNotInventAnExtraDay() {
        val board = path(true, true, true)
        val tomorrow = board.copy(rows = board.rows.mapIndexed { i, row -> row.copy(date = "202610${20 + i}") })
        assertEquals("下一个连板窗口需压异动：0天（从下一交易日起），最多可连续3个满板",
            boardSummary(result(tomorrow), "20261019")[1])
    }

    @Test fun preOpenUsesTodayRowAndDoesNotCountYesterday() {
        val previous = result(path(false, false, true, true)).copy(today = "20261016")
        assertEquals(listOf("今日涨停会触发异动", "下一个连板窗口需压异动：2天（含今日），最多可连续2个满板"),
            boardSummary(previous, "20261019"))
    }

    @Test fun restDayIsNotAddedToTradingDayCount() {
        val previous = result(path(false, false, true, true)).copy(today = "20261016")
        assertEquals(listOf("暂时无法判断今日涨停是否会触发异动", "下一个连板窗口需压异动：2天（从下一交易日起），最多可连续2个满板"),
            boardSummary(previous, "20261018"))
    }

    @Test fun incompleteRulesDoNotClaimTodayIsSafe() {
        val incomplete = result(path(true, true)).copy(windowResults = emptyList())
        assertEquals("暂时无法判断今日涨停是否会触发异动", boardSummary(incomplete, "20261019")[0])
    }

    @Test fun nextSessionSummaryUsesTargetDayLabelAndStartDate() {
        val nextDayResult = result(path(true, false, true, true, true)).copy(
            today = "20261019",
            baselineDate = "20261016",
        )
        assertEquals(listOf(
            "10-19 涨停不会触发异动",
            "下一个连板窗口需压异动：2天（从10-19起），最多可连续3个满板",
        ), boardSummary(nextDayResult, today = "20261019", dayLabel = "10-19", startLabel = "从10-19起"))
    }
}
