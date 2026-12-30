package com.yidong.calc.engine

/** The print-equivalent report renderer for [YidongResult]. */
object YidongReportFormatter {
    private const val EQUALS = "======================================================="
    private const val RULE_LINE = "───────────────────────────────────────────────────────"

    fun format(
        result: YidongResult,
        includePricePercent: Boolean = false,
        includeDodgeGuidance: Boolean = false,
    ): String {
        result.error?.let { return "$it\n" }
        val today = result.today ?: return "❌ 无有效结果\n"
        val mode = result.mode ?: "收盘"
        val priceNow = result.priceNow ?: return "❌ 无有效结果\n"
        val preClose = result.preClose ?: return "❌ 无有效结果\n"
        val limitUp = result.limitUp ?: return "❌ 无有效结果\n"
        val indexNow = result.indexNow ?: return "❌ 无有效结果\n"
        val indexSource = result.indexNowSource ?: "日线"
        val tail = result.tailStrategy
            ?: return "❌ 无有效结果\n"

        val out = StringBuilder(2600)
        fun appendPrice(value: Double) {
            if (includePricePercent) PriceDisplay.appendLabel(out, value, preClose)
            else FastNumberFormat.appendPython(out, value, 2, signed = false)
        }

        for (i in 0 until result.warningsBeforeHeader.size) {
            out.append(result.warningsBeforeHeader[i]).append('\n')
        }

        out.append(EQUALS).append('\n')
        out.append("  异动计算器 · ").append(result.stockName).append(" (").append(result.stockCode).append(")\n")
        out.append("  基准指数: ").append(result.indexCode).append(" | ±")
        FastNumberFormat.appendPython(out, result.limitPct * 100.0, 0, signed = false)
        out.append("%板\n")
        out.append(EQUALS).append('\n')

        out.append("  ").append(today).append(" [").append(mode).append("] | ")
        if (result.baselineDate != null) {
            out.append("昨收基准: ")
            FastNumberFormat.appendPython(out, priceNow, 2, signed = false)
            val basePre = result.baselinePreClose
            if (basePre != null && basePre > 0.0) {
                val chg = (priceNow / basePre - 1.0) * 100.0
                out.append(" (").append(result.baselineDate).append("收 ")
                FastNumberFormat.appendPython(out, chg, 2, signed = true)
                out.append("%)")
            }
        } else {
            out.append("价格: ")
            FastNumberFormat.appendPython(out, priceNow, 2, signed = false)
        }
        out.append(" | 涨停: ")
        FastNumberFormat.appendPython(out, limitUp, 2, signed = false)
        out.append('\n')

        if (includePricePercent) {
            out.append("  价格旁 pct 均较昨收 ")
            FastNumberFormat.appendPython(out, preClose, 2, signed = false)
            out.append("；次日涨幅/空间另以现价为假设基准\n")
        }

        if (result.recentTriggers.isNotEmpty()) {
            out.append("\n  🚨 近期已触发异动（本地行情判定）\n")
            for (i in 0 until result.recentTriggers.size) {
                val trigger = result.recentTriggers[i]
                out.append("     ").append(trigger.ruleLabel).append(": ")
                when {
                    trigger.tradingDaysAgo == 0 && trigger.isRealtime ->
                        out.append("今日盘中触线，待收盘确认")
                    trigger.tradingDaysAgo == 0 -> out.append("今日收盘触发")
                    else -> out.append(trigger.triggerDate).append("触发，当前D+").append(trigger.tradingDaysAgo)
                }
                trigger.displayThroughDate?.let { out.append("，标注至").append(it) }
                out.append(" (").append(trigger.displayTradingDays).append("个后续交易日)\n")
            }
        }

        for (i in 0 until result.insufficientRuleWarnings.size) {
            out.append('\n').append(result.insufficientRuleWarnings[i]).append('\n')
        }

        for (i in 0 until result.windowResults.size) {
            val window = result.windowResults[i]
            out.append('\n').append(RULE_LINE).append('\n')
            out.append("  [").append(window.label).append("]  最敏感起算日: ").append(window.baseDate)
                .append(" | 基准价: ")
            FastNumberFormat.appendPython(out, window.basePrice, 2, signed = false)
            out.append('\n')

            out.append("  指数: ")
            FastNumberFormat.appendPython(out, window.baseIndex, 2, signed = false)
            out.append(" → ")
            FastNumberFormat.appendPython(out, indexNow, 2, signed = false)
            out.append(" [").append(indexSource).append("] | 涨幅")
            FastNumberFormat.appendPython(out, window.indexChange * 100.0, 2, signed = true)
            out.append("%\n")

            out.append("  偏离: ")
            FastNumberFormat.appendPython(out, window.deviation, 1, signed = false)
            if (window.deviation >= window.threshold) {
                out.append("% 🚨已触发(+")
                FastNumberFormat.appendPython(out, window.deviation - window.threshold, 1, signed = false)
                out.append("%)\n")
            } else {
                out.append("% ✅余")
                FastNumberFormat.appendPython(out, window.threshold - window.deviation, 1, signed = false)
                out.append("%\n")
            }

            out.append("  今日极限: ")
            FastNumberFormat.appendPython(out, window.rawTrigger, 4, signed = false)
            out.append(" → 触线: ")
            appendPrice(window.trigger)
            out.append(" (当日")
            FastNumberFormat.appendPython(out, (window.trigger / preClose - 1.0) * 100.0, 2, signed = true)
            out.append("%触发) | 安全: ")
            appendPrice(window.safe)
            out.append('\n')

            out.append("  明日滚动: ")
            FastNumberFormat.appendPython(out, window.rawTriggerTomorrow, 4, signed = false)
            out.append(" → 触线: ")
            appendPrice(window.triggerTomorrow)
            out.append(" (次日")
            FastNumberFormat.appendPython(out, (window.triggerTomorrow / priceNow - 1.0) * 100.0, 2, signed = true)
            out.append("%触发) | 安全: ")
            appendPrice(window.safeTomorrow)
            out.append('\n')

            val windowLength = parseLeadingWindowDays(window.label) ?: window.baseOffset
            val roll = (parseLeadingWindowDays(window.label)?.minus(window.baseOffset)) ?: 0
            out.append("  🔎 绑定诊断: 今日 n=").append(window.baseOffset).append('/').append(windowLength)
                .append('(').append(window.baseDate).append(") | 明日 n=").append(window.baseOffsetTomorrow)
                .append('/').append(windowLength).append('(').append(window.baseDateTomorrow).append(") [")
                .append(if (window.baseDate == window.baseDateTomorrow) "同一天" else "已错开→明日已抬升")
                .append("]\n")
            if (roll <= 0) {
                out.append("     └ 该低点已在窗口尾端, 明日即滚出 → 明日触线已高于今日\n")
            } else {
                out.append("     └ 约 ").append(roll).append(" 个交易日后此低点滚出").append(windowLength)
                    .append("日窗口 → 那天起明日触线抬升(前提: 它仍是最敏感低点)\n")
            }
        }

        out.append('\n').append(EQUALS).append('\n')
        out.append("  🎯 尾盘策略  (最严约束: ").append(tail.binding.label).append(")\n")
        out.append(EQUALS).append('\n')
        out.append("  机制: 14:57-15:00 收盘集合竞价，可申报、不可撤单，最终一口价成交\n")
        out.append("  规则: 卖单挂价≤收盘价才成交；买单挂价≥收盘价才成交\n")

        if (tail.binding.deviation >= tail.binding.threshold) {
            out.append("\n  🚨 ").append(tail.binding.label).append("已触发! 最严偏离")
            FastNumberFormat.appendPython(out, tail.binding.deviation, 1, signed = false)
            out.append("% >= ")
            FastNumberFormat.appendPython(out, tail.binding.threshold, 0, signed = false)
            out.append("%\n     若看尾盘能否解除，收盘需≤ ")
            appendPrice(tail.safeHighest)
            out.append("\n\n  🔴 今日异动触线: ")
            appendPrice(tail.trigger)
            out.append("  (今日收盘≥此价触发)\n  🟢 今日安全最高: ")
            appendPrice(tail.safeHighest)
            out.append("\n  🔵 明日滚动触线: ")
            appendPrice(tail.triggerTomorrow)
            out.append("  (明日收盘≥此价触发)\n\n  📤 卖单 (尾盘集合竞价限价卖)\n     ✅ 异动必出: ")
            appendPrice(tail.safeHighest)
            out.append("  (收盘≥")
            appendPrice(tail.trigger)
            out.append("时挂价低一档，按规则应成交)\n     🎯 红线确认: ")
            appendPrice(tail.trigger)
            out.append("  (只在收盘≥触线价卖；收盘=触线价时同价排队)\n\n  📥 买单 (尾盘集合竞价限价买)\n     🔥 无异动极限: ")
            appendPrice(tail.safeHighest)
            out.append("  (假设尾盘回落，不买到异动的最高价)\n     🛡️ 稳健缓冲: ")
            appendPrice(tail.saferBuy)
            out.append('\n')
        } else if (tail.triggerTomorrow > tail.nextLimitUp) {
            out.append("\n  🚀 明日无异动风险!\n     明日滚动红线 ")
            appendPrice(tail.triggerTomorrow)
            out.append(" > 明日涨停 ")
            appendPrice(tail.nextLimitUp)
            out.append("\n     即使涨停也不触发，可放心操作\n")
        } else {
            val spaceSafe = (tail.safeTomorrow - priceNow) / priceNow * 100.0
            val spaceTrigger = (tail.triggerTomorrow - priceNow) / priceNow * 100.0

            out.append("\n  🔴 今日异动触线: ")
            appendPrice(tail.trigger)
            out.append("  (今日收盘≥此价触发)\n  🟢 今日安全最高: ")
            appendPrice(tail.safeHighest)
            out.append("\n  🔵 明日滚动触线: ")
            appendPrice(tail.triggerTomorrow)
            out.append("  (明日收盘≥此价触发)\n\n  📤 卖单 (尾盘集合竞价限价卖)\n     ✅ 异动必出: ")
            appendPrice(tail.safeHighest)
            out.append("  (收盘≥")
            appendPrice(tail.trigger)
            out.append("时挂价低一档)\n     🎯 红线确认: ")
            appendPrice(tail.trigger)
            out.append("\n\n  📥 买单 (尾盘集合竞价限价买)\n     🔥 无异动极限: ")
            appendPrice(tail.safeTomorrow)
            out.append("  (不买到明日触发异动的最高价)\n     🛡️ 稳健缓冲: ")
            appendPrice(YidongConventions.round2(tail.safeTomorrow - 0.01))
            out.append("\n\n  当前 ")
            FastNumberFormat.appendPython(out, priceNow, 2, signed = false)
            out.append(" → 明日滚动安全空间 ")
            FastNumberFormat.appendPython(out, spaceSafe, 2, signed = true)
            out.append("% | 明日触线空间 ")
            FastNumberFormat.appendPython(out, spaceTrigger, 2, signed = true)
            out.append("%\n")
            if (spaceSafe < result.limitPct * 100.0) {
                out.append("  ⚠️ 明日涨幅超过 ")
                FastNumberFormat.appendPython(out, spaceSafe, 2, signed = false)
                out.append("% 就会贴近明日滚动上限!\n")
            }
        }

        if (result.windowResults.size > 1) {
            out.append('\n').append(RULE_LINE).append("\n  📋 约束对比:\n")
            for (i in 0 until result.windowResults.size) {
                val window = result.windowResults[i]
                out.append("  ").append(if (window === tail.binding) '→' else ' ')
                    .append(' ').append(window.label).append(": 指数")
                FastNumberFormat.appendPython(out, window.indexChange * 100.0, 2, signed = true)
                out.append("% | 偏离")
                FastNumberFormat.appendPython(out, window.deviation, 1, signed = false)
                out.append("% | 今日触线")
                appendPrice(window.trigger)
                out.append(" 明日滚动触线")
                appendPrice(window.triggerTomorrow)
                if (window.deviation >= window.threshold) {
                    out.append(" | 🚨触发\n")
                } else {
                    out.append(" | 余")
                    FastNumberFormat.appendPython(out, window.threshold - window.deviation, 1, signed = false)
                    out.append("%\n")
                }
            }
        }
        out.append(EQUALS).append('\n')

        if (includeDodgeGuidance) {
            result.dodgeAnalysis?.let { dodge ->
                out.append('\n').append(EQUALS).append('\n')
                out.append(if (dodge.isPreviewSession) "  🔄 绕异动预判 (" else "  🔄 绕异动实时 (")
                    .append(dodge.evalDate).append(")  [").append(dodge.badgeText).append("]\n")
                out.append(EQUALS).append('\n')
                dodge.baselineRecap?.let { out.append("  ").append(it.summary).append('\n') }
                out.append("  结论: ").append(dodge.verdictText).append('\n')
                when (dodge.outcome) {
                    DodgeOutcome.TRIGGERED_ANOMALY -> {
                        out.append("  挂单: 触线 ")
                        FastNumberFormat.appendPython(out, dodge.tightTrigger, 2, signed = false)
                        out.append(" · 挂单 ")
                        appendPrice(dodge.tightHang)
                        out.append('\n')
                    }
                    DodgeOutcome.SEALED_LIMIT_UP -> {
                        appendDodgeTomorrowLine(out, dodge, priceNow)
                    }
                    DodgeOutcome.FIRST_QUALIFIED, DodgeOutcome.FIRST_NEED_RALLY -> {
                        out.append("  绕异动带(≥")
                        FastNumberFormat.appendPython(out, dodge.dev10MinFirst, 0, signed = false)
                        out.append("%): ")
                        appendBand(out, dodge.requiredFloor, dodge.dodgeCeil)
                        out.append(" (")
                        if (kotlin.math.abs(dodge.requiredFloor - dodge.dodgeCeil) < 0.005) {
                            PriceDisplay.appendPercent(out, dodge.dodgeCeil, preClose)
                        } else {
                            PriceDisplay.appendPercent(out, dodge.requiredFloor, preClose)
                            out.append('~')
                            PriceDisplay.appendPercent(out, dodge.dodgeCeil, preClose)
                        }
                        out.append(") | 触线挂单: ")
                        appendPrice(dodge.tightHang)
                        out.append("\n  续持底线(≥")
                        FastNumberFormat.appendPython(out, dodge.dev10MinContinue, 0, signed = false)
                        out.append("%): ")
                        appendPrice(dodge.continueDeviationFloor)
                        out.append(" | MA5: ")
                        dodge.ma5Current?.let {
                            out.append('现')
                            FastNumberFormat.appendPython(out, it, 2, signed = false)
                            out.append(" / ")
                        }
                        out.append("底线 ")
                        dodge.ma5Floor?.let { FastNumberFormat.appendPython(out, it, 2, signed = false) } ?: out.append('—')
                        out.append("\n  条件: ")
                        appendCompactDodgeConditions(out, dodge)
                        out.append("\n  规则: 收在带内且上影≤")
                        out.append(f3Trim(dodge.maxShadowYuan))
                        out.append("元、实体≥+3%、守MA5→转绕异动；≥")
                        FastNumberFormat.appendPython(out, dodge.tightTrigger, 2, signed = false)
                        out.append("挂")
                        FastNumberFormat.appendPython(out, dodge.tightHang, 2, signed = false)
                        out.append("卖；其余走原纪律\n")
                        appendDodgeTomorrowLine(out, dodge, priceNow)
                    }
                    DodgeOutcome.FIRST_IMPOSSIBLE -> {
                        if (dodge.continueDeviationFloor <= dodge.dodgeCeil) {
                            out.append("  续持底线(≥")
                            FastNumberFormat.appendPython(out, dodge.dev10MinContinue, 0, signed = false)
                            out.append("%): ")
                            appendPrice(dodge.continueDeviationFloor)
                            out.append(" | MA5底线: ")
                            dodge.ma5Floor?.let { FastNumberFormat.appendPython(out, it, 2, signed = false) } ?: out.append('—')
                            out.append(" | 触线挂单: ")
                            appendPrice(dodge.tightHang)
                            out.append('\n')
                        } else {
                            out.append("  触线 ")
                            FastNumberFormat.appendPython(out, dodge.tightTrigger, 2, signed = false)
                            out.append(" | 挂单: ")
                            appendPrice(dodge.tightHang)
                            out.append('\n')
                        }
                        appendDodgeTomorrowLine(out, dodge, priceNow)
                    }
                    DodgeOutcome.CONTINUE_QUALIFIED, DodgeOutcome.CONTINUE_WATCH -> {
                        out.append("  续持底线(≥")
                        FastNumberFormat.appendPython(out, dodge.dev10MinContinue, 0, signed = false)
                        out.append("%): ")
                        appendPrice(dodge.continueDeviationFloor)
                        out.append(" (现")
                        FastNumberFormat.appendPython(out, dodge.currentDev10, 1, signed = false)
                        out.append("%) | MA5: ")
                        dodge.ma5Current?.let {
                            out.append('现')
                            FastNumberFormat.appendPython(out, it, 2, signed = false)
                            out.append(" / ")
                        }
                        out.append("底线 ")
                        dodge.ma5Floor?.let { FastNumberFormat.appendPython(out, it, 2, signed = false) } ?: out.append('—')
                        out.append(" | 挂单: ")
                        appendPrice(dodge.tightHang)
                        out.append("\n  状态: ")
                        appendContinueDodgeConditions(out, dodge)
                        out.append('\n')
                        appendDodgeTomorrowLine(out, dodge, priceNow)
                    }
                    DodgeOutcome.PRE_OPEN_WATCH -> {
                        if (dodge.prevWall) {
                            out.append("  首次带(≥")
                            FastNumberFormat.appendPython(out, dodge.dev10MinFirst, 0, signed = false)
                            out.append("%): ")
                            if (dodge.hasValidFirstBand && dodge.requiredFloor <= dodge.dodgeCeil + 1e-9) {
                                appendBand(out, dodge.requiredFloor, dodge.dodgeCeil)
                            } else {
                                out.append("无有效区间")
                            }
                            out.append(" | 触线挂单: ")
                            appendPrice(dodge.tightHang)
                            out.append(" | MA5底线: ")
                            dodge.ma5Floor?.let { FastNumberFormat.appendPython(out, it, 2, signed = false) } ?: out.append('—')
                            out.append("\n  开盘门槛: 偏离≥")
                            FastNumberFormat.appendPython(out, dodge.dev10MinFirst, 0, signed = false)
                            out.append("% · 实体≥+3%(+")
                            out.append(f3Trim(dodge.minBodyYuan))
                            out.append("元) · 上影≤3%(≤")
                            out.append(f3Trim(dodge.maxShadowYuan))
                            out.append("元) · 守MA5（续持线")
                            FastNumberFormat.appendPython(out, dodge.continueDeviationFloor, 2, signed = false)
                            out.append("）\n")
                        } else {
                            out.append("  续持底线(≥")
                            FastNumberFormat.appendPython(out, dodge.dev10MinContinue, 0, signed = false)
                            out.append("%): ")
                            appendPrice(dodge.continueDeviationFloor)
                            out.append(" (基准")
                            FastNumberFormat.appendPython(out, dodge.currentDev10, 1, signed = false)
                            out.append("%) | MA5底线: ")
                            dodge.ma5Floor?.let { FastNumberFormat.appendPython(out, it, 2, signed = false) } ?: out.append('—')
                            out.append(" | 挂单: ")
                            appendPrice(dodge.tightHang)
                            out.append("\n  续持门槛: 偏离≥")
                            FastNumberFormat.appendPython(out, dodge.dev10MinContinue, 0, signed = false)
                            out.append("% · 守MA5 · 收阳 · 未封板（封板恢复断板卖）\n")
                        }
                        appendDodgeTomorrowLine(out, dodge, priceNow)
                    }
                    DodgeOutcome.TOMORROW_PREVIEW -> {
                        out.append("  明日10日触线: ")
                        FastNumberFormat.appendPython(out, dodge.tenDayTriggerTomorrow, 2, signed = false)
                        out.append(" (安全 ")
                        FastNumberFormat.appendPython(out, dodge.tenDaySafeTomorrow, 2, signed = false)
                        out.append(") | 续持底线: ")
                        appendPrice(dodge.continueDeviationFloor)
                        out.append(" | MA5底线: ")
                        dodge.ma5Floor?.let { FastNumberFormat.appendPython(out, it, 2, signed = false) } ?: out.append('—')
                        out.append('\n')
                    }
                }
                out.append(EQUALS).append('\n')
            }
        }

        val board = result.boardPath
        if (board != null) {
            out.append('\n').append(EQUALS).append('\n')
            out.append("  🪜 连板不异动测算 · 顶格爬升 (指数横盘 @ ")
            FastNumberFormat.appendPython(out, indexNow, 2, signed = false)
            out.append(")\n  每天涨到 min(涨停价, 异动线);  🚀=满板  🔴=被异动线卡住\n")
            if (board.referenceDate != null) {
                out.append("  起算 ").append(board.rows.first().date).append("（第1板）；基准 ")
                    .append(board.referenceDate).append(" @ ")
                FastNumberFormat.appendPython(out, board.referencePrice!!, 2, signed = false)
                out.append("\n  北京时间15:00前含当日，收盘后从下一交易日起算；D+1为起算日\n")
            }
            out.append(EQUALS).append('\n')
            val rows = board.rows
            for (i in 0 until rows.size) {
                val row = rows[i]
                val dNum = i + 1
                out.append("   D+").append(dNum)
                if (dNum < 10) out.append(' ')
                out.append(' ').append(row.date).append(' ')
                if (row.isBoard) {
                    out.append("🚀满板  ")
                } else {
                    out.append("🔴卡").append(row.bindLabel)
                }
                out.append("  收")
                FastNumberFormat.appendPython(out, row.close, 2, signed = false)
                out.append(" (异动线")
                FastNumberFormat.appendPython(out, row.safe, 2, signed = false)
                if (!row.isBoard) {
                    out.append(", 涨停")
                    FastNumberFormat.appendPython(out, row.limitUp, 2, signed = false)
                    out.append("越线")
                }
                out.append(") 累计")
                FastNumberFormat.appendPython(out, row.cumulativeChange, 1, signed = true)
                out.append('%')
                if (i >= 1 && row.safe > rows[i - 1].safe * 1.03) {
                    out.append("  ← 触线跳升(").append(rows[i - 1].bindBase).append("滚出)")
                }
                out.append('\n')
            }

            out.append("\n  小结:\n")
            if (board.leadCount == 0) {
                out.append(
                    if (board.referenceDate == null) "   · 今起顶格也拉不满板 (明日即被异动线卡住), 需等最敏感低点滚出\n"
                    else "   · 起算日顶格也拉不满板，需等最敏感低点滚出\n",
                )
            } else {
                out.append(if (board.referenceDate == null) "   · 今起可连 " else "   · 自起算日可连 ")
                    .append(board.leadCount).append(" 个满板 (至 ")
                    .append(rows[board.leadCount - 1].date).append("), 随后被异动线卡住\n")
            }
            if (board.longestCount > board.leadCount) {
                out.append("   · 最长连板窗口: ").append(rows[board.longestStartIndex].date)
                    .append(" 起可连 ").append(board.longestCount).append(" 个满板 (低点滚出后30日约束放松)\n")
            }
            board.firstJump?.let { jump ->
                out.append("   · 最敏感低点 ").append(jump.previousBindBase)
                    .append(" 约在 D+").append(jump.dayOffset).append('(').append(jump.date)
                    .append(") 滚出 → 异动线 ")
                FastNumberFormat.appendPython(out, jump.previousSafe, 2, signed = false)
                out.append(" 跳至 ")
                FastNumberFormat.appendPython(out, jump.newSafe, 2, signed = false)
                out.append('\n')
            }
            out.append("   · 连板天花板另受 10日")
            FastNumberFormat.appendPython(out, board.tenDayThreshold, 0, signed = false)
            out.append("% 约束 (冷启动≈").append(board.coldStartCeiling).append("个满板封顶)\n")
            out.append(EQUALS).append('\n')
        } else {
            result.boardPathSkipReason?.let { reason ->
                out.append("\n  ⚠️ 连板测算跳过: ").append(reason).append('\n')
            }
        }

        return out.toString()
    }

    private fun parseLeadingWindowDays(label: String): Int? {
        val idx = label.indexOf('日')
        if (idx <= 0) return null
        var v = 0
        for (i in 0 until idx) {
            val d = label[i].code - '0'.code
            if (d !in 0..9) return null
            v = v * 10 + d
        }
        return v
    }

    private fun appendBand(out: StringBuilder, floor: Double, ceil: Double) {
        if (kotlin.math.abs(floor - ceil) < 0.005) {
            FastNumberFormat.appendPython(out, ceil, 2, signed = false)
        } else {
            FastNumberFormat.appendPython(out, floor, 2, signed = false)
            out.append(" ~ ")
            FastNumberFormat.appendPython(out, ceil, 2, signed = false)
        }
    }

    private fun appendDodgeTomorrowLine(out: StringBuilder, dodge: DodgeAnalysis, priceNow: Double) {
        if (dodge.isPreviewSession) {
            out.append("  后日: 横盘收 ")
            FastNumberFormat.appendPython(out, priceNow, 2, signed = false)
            out.append(" 时涨停 ")
            FastNumberFormat.appendPython(out, dodge.nextLimitUp, 2, signed = false)
            out.append(if (dodge.tomorrowWall) " 仍触10日线(" else " 不触10日线(")
            FastNumberFormat.appendPython(out, dodge.tenDayTriggerTomorrow, 2, signed = false)
            out.append(")\n")
        } else {
            out.append("  明日: 涨停 ")
            FastNumberFormat.appendPython(out, dodge.nextLimitUp, 2, signed = false)
            out.append(if (dodge.tomorrowWall) " 仍触10日线(" else " 不触10日线(")
            FastNumberFormat.appendPython(out, dodge.tenDayTriggerTomorrow, 2, signed = false)
            out.append(if (dodge.tomorrowWall) ")·继续压顶\n" else ")·10日开窗\n")
        }
    }

    private fun appendCompactDodgeConditions(out: StringBuilder, dodge: DodgeAnalysis) {
        fun mark(passed: Boolean?): Char = when (passed) {
            true -> '✓'
            false -> '✕'
            null -> '•'
        }
        out.append(mark(dodge.conditions.getOrNull(0)?.passed)).append(" 偏离")
        FastNumberFormat.appendPython(out, dodge.currentDev10, 1, signed = false)
        out.append("% · ")
        val shadow = dodge.currentShadowPct
        if (shadow != null) {
            out.append(mark(dodge.conditions.getOrNull(1)?.passed)).append(" 上影")
            FastNumberFormat.appendPython(out, shadow, 2, signed = false)
            out.append('%')
        } else {
            out.append("• 上影待开盘")
        }
        out.append(" · ")
        val body = dodge.currentBodyPct
        if (body != null) {
            out.append(mark(dodge.conditions.getOrNull(2)?.passed)).append(" 实体")
            FastNumberFormat.appendPython(out, body, 2, signed = true)
            out.append('%')
        } else {
            out.append("• 实体待开盘")
        }
        out.append(" · ")
        when (dodge.aboveMa5) {
            true -> out.append("✓ 守MA5")
            false -> out.append("✕ 破MA5")
            null -> out.append("• MA5不足")
        }
    }

    private fun appendContinueDodgeConditions(out: StringBuilder, dodge: DodgeAnalysis) {
        val devOk = dodge.currentDev10 + 1e-9 >= dodge.dev10MinContinue
        out.append(if (devOk) '✓' else '✕').append(" 偏离")
        FastNumberFormat.appendPython(out, dodge.currentDev10, 1, signed = false)
        out.append("% · ")
        when (dodge.aboveMa5) {
            true -> out.append("✓ 守MA5")
            false -> out.append("✕ 破MA5")
            null -> out.append("• MA5不足")
        }
        out.append(" · ")
        val body = dodge.currentBodyPct
        if (body != null) {
            out.append(if (body > 1e-9) "✓ 收阳" else "✕ 未收阳")
            FastNumberFormat.appendPython(out, body, 2, signed = true)
            out.append('%')
        } else {
            out.append("• 待开盘")
        }
    }

    private fun f3Trim(value: Double): String = FastNumberFormat.f3TrimHalfUp(value)
}
