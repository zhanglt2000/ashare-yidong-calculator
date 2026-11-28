package com.yidong.calc.ui

import com.yidong.calc.engine.YidongResult
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun boardSummary(
    result: YidongResult,
    today: String = result.today ?: LocalDate.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.BASIC_ISO_DATE),
    dayLabel: String = "今日",
    startLabel: String? = null,
): List<String> {
    val board = result.boardPath
    val todayRow = board?.rows?.firstOrNull { it.date == today }
    val limit = if (result.today == today) result.limitUp else todayRow?.limitUp
    val safe = if (result.today == today) result.windowResults.minOfOrNull { it.safe } else todayRow?.safe
    val complete = result.rules.isNotEmpty() && result.windowResults.size == result.rules.size
    val prefix = if (dayLabel == "今日") "今日" else "$dayLabel "
    val trigger = when {
        limit == null || safe == null || !complete -> "暂时无法判断${prefix}涨停是否会触发异动"
        limit <= safe + 1e-9 -> "${prefix}涨停不会触发异动"
        else -> "${prefix}涨停会触发异动"
    }
    return listOf(trigger, nextBoardWindow(result, today, startLabel))
}

private fun nextBoardWindow(result: YidongResult, today: String, startLabel: String?): String {
    val board = result.boardPath
        ?: return "下一个连板窗口需压异动：无法测算"
    if (board.longestCount == 0 || board.rows.isEmpty()) {
        return "下一个连板窗口：测算期内暂无"
    }

    // Follow the path's MarketSessionPolicy start: before 15:00 today, otherwise next session.
    val days = board.rows.take(board.longestStartIndex).count { it.date >= today }
    val start = startLabel ?: if (board.rows.first().date == today) "含今日" else "从下一交易日起"
    return "下一个连板窗口需压异动：${days}天（$start），最多可连续${board.longestCount}个满板"
}
