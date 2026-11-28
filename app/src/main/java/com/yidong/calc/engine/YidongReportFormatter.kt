package com.yidong.calc.engine

import java.util.Locale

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

        fun price(value: Double): String = if (includePricePercent) PriceDisplay.label(value, preClose) else f2(value)

        val out = StringBuilder()
        fun line(value: String = "") {
            out.append(value).append('\n')
        }

        result.warningsBeforeHeader.forEach(::line)

        line(EQUALS)
        line("  异动计算器 · ${result.stockName} (${result.stockCode})")
        line("  基准指数: ${result.indexCode} | ±${f0(result.limitPct * 100.0)}%板")
        line(EQUALS)
        val priceLabel = if (result.baselineDate != null) {
            val prevNote = result.baselinePreClose?.takeIf { it > 0.0 }?.let { basePre ->
                val chg = (priceNow / basePre - 1.0) * 100.0
                " (${result.baselineDate}收 ${signed2(chg)}%)"
            }.orEmpty()
            "昨收基准: ${f2(priceNow)}$prevNote"
        } else {
            "价格: ${f2(priceNow)}"
        }
        line("  $today [$mode] | $priceLabel | 涨停: ${f2(limitUp)}")

        if (includePricePercent) line("  价格旁 pct 均较昨收 ${f2(preClose)}；次日涨幅/空间另以现价为假设基准")

        if (result.recentTriggers.isNotEmpty()) {
            line()
            line("  🚨 近期已触发异动（本地行情判定）")
            result.recentTriggers.forEach { trigger ->
                val timing = when {
                    trigger.tradingDaysAgo == 0 && trigger.isRealtime ->
                        "今日盘中触线，待收盘确认"
                    trigger.tradingDaysAgo == 0 -> "今日收盘触发"
                    else -> "${trigger.triggerDate}触发，当前D+${trigger.tradingDaysAgo}"
                }
                val through = trigger.displayThroughDate?.let { "，标注至$it" }.orEmpty()
                line(
                    "     ${trigger.ruleLabel}: $timing$through " +
                        "(${trigger.displayTradingDays}个后续交易日)",
                )
            }
        }

        result.insufficientRuleWarnings.forEach {
            line()
            line(it)
        }

        for (window in result.windowResults) {
            line()
            line(RULE_LINE)
            line("  [${window.label}]  最敏感起算日: ${window.baseDate} | 基准价: ${f2(window.basePrice)}")
            val status = if (window.deviation >= window.threshold) {
                "🚨已触发(+${f1(window.deviation - window.threshold)}%)"
            } else {
                "✅余${f1(window.threshold - window.deviation)}%"
            }
            line(
                "  指数: ${f2(window.baseIndex)} → ${f2(indexNow)} " +
                    "[$indexSource] | 涨幅${signed2(window.indexChange * 100.0)}%",
            )
            line("  偏离: ${f1(window.deviation)}% $status")
            line(
                "  今日极限: ${f4(window.rawTrigger)} → 触线: ${price(window.trigger)} " +
                    "(当日${signed2((window.trigger / preClose - 1.0) * 100.0)}%触发) | " +
                    "安全: ${price(window.safe)}",
            )
            line(
                "  明日滚动: ${f4(window.rawTriggerTomorrow)} → 触线: ${price(window.triggerTomorrow)} " +
                    "(次日${signed2((window.triggerTomorrow / priceNow - 1.0) * 100.0)}%触发) | " +
                    "安全: ${price(window.safeTomorrow)}",
            )
            val roll = window.label.substringBefore('日').toIntOrNull()
                ?.minus(window.baseOffset)
                ?: 0
            val same = if (window.baseDate == window.baseDateTomorrow) {
                "同一天"
            } else {
                "已错开→明日已抬升"
            }
            val windowLength = window.label.substringBefore('日').toIntOrNull()
                ?: window.baseOffset
            line(
                "  🔎 绑定诊断: 今日 n=${window.baseOffset}/$windowLength(${window.baseDate}) | " +
                    "明日 n=${window.baseOffsetTomorrow}/$windowLength(${window.baseDateTomorrow}) [$same]",
            )
            if (roll <= 0) {
                line("     └ 该低点已在窗口尾端, 明日即滚出 → 明日触线已高于今日")
            } else {
                line(
                    "     └ 约 $roll 个交易日后此低点滚出${windowLength}日窗口 → " +
                        "那天起明日触线抬升(前提: 它仍是最敏感低点)",
                )
            }
        }

        line()
        line(EQUALS)
        line("  🎯 尾盘策略  (最严约束: ${tail.binding.label})")
        line(EQUALS)
        line("  机制: 14:57-15:00 收盘集合竞价，可申报、不可撤单，最终一口价成交")
        line("  规则: 卖单挂价≤收盘价才成交；买单挂价≥收盘价才成交")

        if (tail.binding.deviation >= tail.binding.threshold) {
            line()
            line(
                "  🚨 ${tail.binding.label}已触发! 最严偏离${f1(tail.binding.deviation)}% " +
                    ">= ${f0(tail.binding.threshold)}%",
            )
            line("     若看尾盘能否解除，收盘需≤ ${price(tail.safeHighest)}")

            line()
            line("  🔴 今日异动触线: ${price(tail.trigger)}  (今日收盘≥此价触发)")
            line("  🟢 今日安全最高: ${price(tail.safeHighest)}")
            line("  🔵 明日滚动触线: ${price(tail.triggerTomorrow)}  (明日收盘≥此价触发)")

            line()
            line("  📤 卖单 (尾盘集合竞价限价卖)")
            line(
                "     ✅ 异动必出: ${price(tail.safeHighest)}  " +
                    "(收盘≥${price(tail.trigger)}时挂价低一档，按规则应成交)",
            )
            line(
                "     🎯 红线确认: ${price(tail.trigger)}  " +
                    "(只在收盘≥触线价卖；收盘=触线价时同价排队)",
            )

            line()
            line("  📥 买单 (尾盘集合竞价限价买)")
            line(
                "     🔥 无异动极限: ${price(tail.safeHighest)}  " +
                    "(假设尾盘回落，不买到异动的最高价)",
            )
            line("     🛡️ 稳健缓冲: ${price(tail.saferBuy)}")
        } else if (tail.triggerTomorrow > tail.nextLimitUp) {
            line()
            line("  🚀 明日无异动风险!")
            line("     明日滚动红线 ${price(tail.triggerTomorrow)} > 明日涨停 ${price(tail.nextLimitUp)}")
            line("     即使涨停也不触发，可放心操作")
        } else {
            val spaceSafe = (tail.safeTomorrow - priceNow) / priceNow * 100.0
            val spaceTrigger = (tail.triggerTomorrow - priceNow) / priceNow * 100.0

            line()
            line("  🔴 今日异动触线: ${price(tail.trigger)}  (今日收盘≥此价触发)")
            line("  🟢 今日安全最高: ${price(tail.safeHighest)}")
            line("  🔵 明日滚动触线: ${price(tail.triggerTomorrow)}  (明日收盘≥此价触发)")

            line()
            line("  📤 卖单 (尾盘集合竞价限价卖)")
            line("     ✅ 异动必出: ${price(tail.safeHighest)}  (收盘≥${price(tail.trigger)}时挂价低一档)")
            line("     🎯 红线确认: ${price(tail.trigger)}")

            line()
            line("  📥 买单 (尾盘集合竞价限价买)")
            line(
                "     🔥 无异动极限: ${price(tail.safeTomorrow)}  " +
                    "(不买到明日触发异动的最高价)",
            )
            line("     🛡️ 稳健缓冲: ${price(YidongConventions.round2(tail.safeTomorrow - 0.01))}")

            line()
            line(
                "  当前 ${f2(priceNow)} → 明日滚动安全空间 ${signed2(spaceSafe)}% | " +
                    "明日触线空间 ${signed2(spaceTrigger)}%",
            )
            if (spaceSafe < result.limitPct * 100.0) {
                line("  ⚠️ 明日涨幅超过 ${f2(spaceSafe)}% 就会贴近明日滚动上限!")
            }
        }

        if (result.windowResults.size > 1) {
            line()
            line(RULE_LINE)
            line("  📋 约束对比:")
            for (window in result.windowResults) {
                val tag = if (window === tail.binding) "→" else " "
                val status = if (window.deviation >= window.threshold) {
                    "🚨触发"
                } else {
                    "余${f1(window.threshold - window.deviation)}%"
                }
                line(
                    "  $tag ${window.label}: 指数${signed2(window.indexChange * 100.0)}% | " +
                        "偏离${f1(window.deviation)}% | 今日触线${price(window.trigger)} " +
                        "明日滚动触线${price(window.triggerTomorrow)} | $status",
                )
            }
        }
        line(EQUALS)

        if (includeDodgeGuidance) {
            result.dodgeAnalysis?.let { dodge ->
                line()
                line(EQUALS)
                val title = if (dodge.isPreviewSession) "🔄 绕异动预判 (${dodge.evalDate})" else "🔄 绕异动实时判断 (${dodge.evalDate})"
                line("  $title  [${dodge.badgeText}]")
                line(EQUALS)
                dodge.baselineRecap?.let { line("  ${it.summary}") }
                line("  结论: ${dodge.verdictText}")
                when {
                    !dodge.prevWall -> line("  首次转入: ${dodge.blockerReason}")
                    dodge.hasReachableFirstBand -> line(
                        "  首次合格带(≥${f0(dodge.dev10MinFirst)}%): ${price(dodge.requiredFloor)} ~ ${price(dodge.dodgeCeil)}" +
                            if (!dodge.isPreviewSession && dodge.requiredFloor > dodge.firstDeviationFloor + 0.005) {
                                " (纯10日偏离带 ${f2(dodge.firstDeviationFloor)}~${f2(dodge.dodgeCeil)})"
                            } else "",
                    )
                    dodge.hasValidFirstBand ->
                        line("  纯10日偏离带: ${f2(dodge.firstDeviationFloor)} ~ ${f2(dodge.dodgeCeil)}（其他条件受阻）")
                    else -> line("  首次合格带: 无有效区间（${dodge.blockerReason ?: "条件受阻"}）")
                }
                line("  续持底线(≥${f0(dodge.dev10MinContinue)}%): ${price(dodge.continueDeviationFloor)} | 10日触线: ${price(dodge.tenDayTrigger)} | 挂单: ${price(dodge.tightHang)}")
                dodge.ma5Floor?.let { floor ->
                    val maNowNote = dodge.ma5Current?.let { "当前MA5 ${f2(it)} / " }.orEmpty()
                    line("  MA5防守: ${maNowNote}不破底线 ${price(floor)}")
                }
                line()
                line("  四项条件:")
                dodge.conditions.forEach { cond ->
                    val mark = when (cond.passed) {
                        true -> "✅"
                        false -> "❌"
                        null -> "•"
                    }
                    line("   $mark ${cond.title}: 要求 ${cond.requirement} | 当前 ${cond.actual}")
                }
                line()
                line("  三种结局:")
                when {
                    !dodge.prevWall -> line(
                        "   1. 若已在绕异动持仓，偏离≥${f0(dodge.dev10MinContinue)}%、守MA5、收阳、未封板且未触线，才可按开窗日规则续持",
                    )
                    dodge.hasReachableFirstBand -> line(
                        "   1. 收在 ${f2(dodge.requiredFloor)}~${f2(dodge.dodgeCeil)} 且上影≤${f3Trim(dodge.maxShadowYuan)}元、实体≥+3%、守MA5 → 转绕异动续持",
                    )
                    dodge.continueDeviationFloor <= dodge.dodgeCeil -> line(
                        "   1. 首次绕异动未成带；若已在绕异动持仓，偏离≥${f0(dodge.dev10MinContinue)}%、守MA5、未封板且未触线，可续持",
                    )
                    else -> line("   1. 首次绕异动未成带（${dodge.blockerReason ?: "条件受阻"}）")
                }
                line("   2. 收盘 ≥ ${f2(dodge.tightTrigger)}(含涨停 ${f2(dodge.limitUp)}) → 触发${dodge.tightRuleLabel}，尾盘挂 ${f2(dodge.tightHang)} 卖出")
                line("   3. 其余情形 → 不合格，走原纪律（断板/破MA5尾盘清仓）")
                line(
                    if (dodge.isPreviewSession) {
                        "  后日推演: 若横盘收 ${f2(priceNow)}，再下一日涨停 ${f2(dodge.nextLimitUp)} " +
                            if (dodge.tomorrowWall) "仍触10日线(${f2(dodge.tenDayTriggerTomorrow)})"
                            else "不触10日线(${f2(dodge.tenDayTriggerTomorrow)})"
                    } else {
                        "  明日预告: 涨停 ${f2(dodge.nextLimitUp)} " +
                            if (dodge.tomorrowWall) "仍触10日线(${f2(dodge.tenDayTriggerTomorrow)})·继续压顶"
                            else "不触10日线(${f2(dodge.tenDayTriggerTomorrow)})·10日开窗"
                    },
                )
                line(EQUALS)
            }
        }

        result.boardPath?.let { board ->
            line()
            line(EQUALS)
            line("  🪜 连板不异动测算 · 顶格爬升 (指数横盘 @ ${f2(indexNow)})")
            line("  每天涨到 min(涨停价, 异动线);  🚀=满板  🔴=被异动线卡住")
            if (board.referenceDate != null) {
                line("  起算 ${board.rows.first().date}（第1板）；基准 ${board.referenceDate} @ ${f2(board.referencePrice!!)}")
                line("  北京时间15:00前含当日，收盘后从下一交易日起算；D+1为起算日")
            }
            line(EQUALS)
            for ((indexInRows, row) in board.rows.withIndex()) {
                val act = if (row.isBoard) "🚀满板  " else "🔴卡${row.bindLabel}"
                val mark = if (
                    indexInRows >= 1 && row.safe > board.rows[indexInRows - 1].safe * 1.03
                ) {
                    "  ← 触线跳升(${board.rows[indexInRows - 1].bindBase}滚出)"
                } else {
                    ""
                }
                val extra = if (row.isBoard) "" else ", 涨停${f2(row.limitUp)}越线"
                line(
                    "   D+${(indexInRows + 1).toString().padEnd(2, ' ')} ${row.date} $act  " +
                        "收${f2(row.close)} (异动线${f2(row.safe)}$extra) " +
                        "累计${signed1(row.cumulativeChange)}%$mark",
                )
            }

            line()
            line("  小结:")
            if (board.leadCount == 0) {
                line(if (board.referenceDate == null) "   · 今起顶格也拉不满板 (明日即被异动线卡住), 需等最敏感低点滚出"
                    else "   · 起算日顶格也拉不满板，需等最敏感低点滚出")
            } else {
                line(
                    (if (board.referenceDate == null) "   · 今起可连 " else "   · 自起算日可连 ") + "${board.leadCount} 个满板 " +
                        "(至 ${board.rows[board.leadCount - 1].date}), 随后被异动线卡住",
                )
            }
            if (board.longestCount > board.leadCount) {
                line(
                    "   · 最长连板窗口: ${board.rows[board.longestStartIndex].date} 起可连 " +
                        "${board.longestCount} 个满板 (低点滚出后30日约束放松)",
                )
            }
            board.firstJump?.let { jump ->
                line(
                    "   · 最敏感低点 ${jump.previousBindBase} 约在 D+${jump.dayOffset}" +
                        "(${jump.date}) 滚出 → 异动线 ${f2(jump.previousSafe)} 跳至 ${f2(jump.newSafe)}",
                )
            }
            line(
                "   · 连板天花板另受 10日${f0(board.tenDayThreshold)}% 约束 " +
                    "(冷启动≈${board.coldStartCeiling}个满板封顶)",
            )
            line(EQUALS)
        } ?: result.boardPathSkipReason?.let { reason ->
            line()
            line("  ⚠️ 连板测算跳过: $reason")
        }

        return out.toString()
    }

    private fun f0(value: Double): String =
        String.format(Locale.US, "%.0f", YidongConventions.pythonRound(value, 0))

    private fun f1(value: Double): String =
        String.format(Locale.US, "%.1f", YidongConventions.pythonRound(value, 1))

    private fun f2(value: Double): String =
        String.format(Locale.US, "%.2f", YidongConventions.pythonRound(value, 2))

    private fun f3Trim(value: Double): String {
        val raw = String.format(Locale.US, "%.3f", value)
        return if (raw.endsWith("0")) raw.dropLast(1) else raw
    }

    private fun f4(value: Double): String =
        String.format(Locale.US, "%.4f", YidongConventions.pythonRound(value, 4))

    private fun signed1(value: Double): String =
        String.format(Locale.US, "%+.1f", YidongConventions.pythonRound(value, 1))

    private fun signed2(value: Double): String =
        String.format(Locale.US, "%+.2f", YidongConventions.pythonRound(value, 2))
}
