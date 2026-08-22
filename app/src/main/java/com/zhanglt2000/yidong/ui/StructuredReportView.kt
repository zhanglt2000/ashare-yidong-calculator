package com.zhanglt2000.yidong.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.zhanglt2000.yidong.R
import com.zhanglt2000.yidong.engine.BoardPathResult
import com.zhanglt2000.yidong.engine.TailStrategy
import com.zhanglt2000.yidong.engine.WindowResult
import com.zhanglt2000.yidong.engine.YidongResult
import java.util.Locale

/**
 * 把 [YidongResult] 渲染成结构化卡片：hero 价格卡、窗口偏离卡、尾盘三价位卡、
 * 连板小结卡。完整文本报告仍由调用方放在下方（可折叠），此处只负责"重点"。
 */
object StructuredReportView {

    fun build(context: Context, result: YidongResult): View {
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        (result.warningsBeforeHeader + result.insufficientRuleWarnings)
            .filter { it.isNotBlank() }
            .forEach { warning ->
                root.addView(
                    banner(context, warning, context.getColor(R.color.yidong_warn)),
                )
            }

        result.recentTriggers.forEach { trigger ->
            val timing = when {
                trigger.tradingDaysAgo == 0 && trigger.isRealtime -> "今日盘中触线 · 待收盘确认"
                trigger.tradingDaysAgo == 0 -> "今日收盘触发"
                else -> "${prettyDate(trigger.triggerDate)} 触发 · D+${trigger.tradingDaysAgo}"
            }
            val through = trigger.displayThroughDate
                ?.let { " · 标注至 ${prettyDate(it)}" }
                .orEmpty()
            root.addView(
                banner(
                    context,
                    "🚨 近期已触发异动 · ${trigger.ruleLabel}\n$timing$through",
                    context.getColor(R.color.yidong_danger),
                ),
            )
        }

        root.addView(heroCard(context, result))
        result.windowResults.forEach { root.addView(windowCard(context, it)) }
        result.tailStrategy?.let { root.addView(tailCard(context, result, it)) }
        result.boardPath?.let { root.addView(boardCard(context, it)) }
            ?: result.boardPathSkipReason?.let {
                root.addView(banner(context, "⚠️ 连板测算跳过: $it", context.getColor(R.color.yidong_warn)))
            }
        return root
    }

    // ---------- Hero ----------

    private fun heroCard(context: Context, result: YidongResult): View {
        val card = card(context)

        val topRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val nameBlock = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        nameBlock.addView(
            TextView(context).apply {
                text = result.stockName
                setTextColor(context.getColor(R.color.yidong_text_primary))
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
            },
        )
        nameBlock.addView(
            TextView(context).apply {
                text = "${result.stockCode} · ${result.today.orEmpty()} ${result.mode.orEmpty()}"
                setTextColor(context.getColor(R.color.yidong_text_muted))
                textSize = 11f
            },
        )
        topRow.addView(nameBlock, LinearLayout.LayoutParams(0, -2, 1f))
        topRow.addView(
            pill(
                context,
                "±${f0(result.limitPct * 100.0)}%板",
                context.getColor(R.color.yidong_accent_soft),
                withAlpha(context.getColor(R.color.yidong_button), 0x26),
            ),
        )
        card.addView(topRow)

        val priceNow = result.priceNow
        val preClose = result.preClose
        if (priceNow != null && preClose != null && preClose > 0) {
            val changePct = (priceNow / preClose - 1.0) * 100.0
            val changeColor = context.getColor(
                if (changePct >= 0) R.color.yidong_danger else R.color.yidong_safe,
            )
            val priceRow = LinearLayout(context).apply {
                gravity = Gravity.BOTTOM
                setPadding(0, dp(context, 6), 0, 0)
            }
            priceRow.addView(
                TextView(context).apply {
                    text = f2(priceNow)
                    setTextColor(changeColor)
                    textSize = 28f
                    typeface = Typeface.DEFAULT_BOLD
                },
            )
            priceRow.addView(
                TextView(context).apply {
                    text = "  ${signed2(changePct)}%"
                    setTextColor(changeColor)
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(context, 6), 0, 0, dp(context, 3))
                },
            )
            card.addView(priceRow)

            card.addView(
                TextView(context).apply {
                    text = "涨停 ${f2(result.limitUp ?: 0.0)} · 昨收 ${f2(preClose)} · " +
                        "基准指数 ${result.indexCode}"
                    setTextColor(context.getColor(R.color.yidong_text_muted))
                    textSize = 11f
                    setPadding(0, dp(context, 4), 0, 0)
                },
            )
        }
        return card
    }

    // ---------- 窗口卡 ----------

    private fun windowCard(context: Context, window: WindowResult): View {
        val card = card(context)
        val triggered = window.deviation >= window.threshold

        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(
            TextView(context).apply {
                text = "${window.label}窗口"
                setTextColor(context.getColor(R.color.yidong_text_primary))
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        header.addView(
            if (triggered) {
                pill(
                    context,
                    "已触发 +${f1(window.deviation - window.threshold)}%",
                    context.getColor(R.color.yidong_danger),
                    withAlpha(context.getColor(R.color.yidong_danger), 0x26),
                )
            } else {
                pill(
                    context,
                    "余 ${f1(window.threshold - window.deviation)}%",
                    context.getColor(R.color.yidong_safe),
                    withAlpha(context.getColor(R.color.yidong_safe), 0x1F),
                )
            },
        )
        card.addView(header)

        val ratio = (window.deviation / window.threshold).coerceIn(0.0, 1.0)
        val barColor = context.getColor(
            when {
                triggered -> R.color.yidong_danger
                ratio >= 0.8 -> R.color.yidong_warn
                else -> R.color.yidong_button
            },
        )
        card.addView(
            ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = (ratio * 1000).toInt()
                progressTintList = android.content.res.ColorStateList.valueOf(barColor)
                progressBackgroundTintList =
                    android.content.res.ColorStateList.valueOf(context.getColor(R.color.yidong_stroke_strong))
            },
            LinearLayout.LayoutParams(-1, dp(context, 6)).apply {
                topMargin = dp(context, 10)
            },
        )
        card.addView(
            TextView(context).apply {
                text = "偏离 ${f1(window.deviation)}% / 阈值 ${f0(window.threshold)}%"
                setTextColor(context.getColor(R.color.yidong_text_muted))
                textSize = 11f
                setPadding(0, dp(context, 4), 0, 0)
            },
        )

        val grid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(context, 10), 0, 0)
        }
        val primary = context.getColor(R.color.yidong_text_primary)
        val safe = context.getColor(R.color.yidong_safe)
        grid.addView(
            metricRow(
                context,
                metric(context, "今日触线", f2(window.trigger), primary),
                metric(context, "今日安全", f2(window.safe), safe),
            ),
        )
        grid.addView(
            metricRow(
                context,
                metric(context, "明日触线", f2(window.triggerTomorrow), primary),
                metric(context, "明日安全", f2(window.safeTomorrow), safe),
            ),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 8) },
        )
        card.addView(grid)

        card.addView(
            TextView(context).apply {
                text = "基准 ${window.baseDate} @${f2(window.basePrice)} · " +
                    "指数 ${signed2(window.indexChange * 100.0)}%"
                setTextColor(context.getColor(R.color.yidong_text_muted))
                textSize = 11f
                setPadding(0, dp(context, 8), 0, 0)
            },
        )
        return card
    }

    // ---------- 尾盘策略卡 ----------

    private fun tailCard(context: Context, result: YidongResult, tail: TailStrategy): View {
        val card = card(context)
        val triggered = tail.binding.deviation >= tail.binding.threshold
        val noRiskTomorrow = !triggered && tail.triggerTomorrow > tail.nextLimitUp

        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(
            TextView(context).apply {
                text = "尾盘策略"
                setTextColor(context.getColor(R.color.yidong_text_primary))
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        header.addView(
            pill(
                context,
                "最严约束 ${tail.binding.label}",
                context.getColor(R.color.yidong_warn),
                withAlpha(context.getColor(R.color.yidong_warn), 0x1F),
            ),
        )
        card.addView(header)

        if (triggered) {
            card.addView(
                banner(
                    context,
                    "🚨 ${tail.binding.label}已触发 · 收盘 ≤ ${f2(tail.safeHighest)} 可解除",
                    context.getColor(R.color.yidong_danger),
                    topMargin = 10,
                ),
            )
        } else if (noRiskTomorrow) {
            card.addView(
                banner(
                    context,
                    "🚀 明日无异动风险 · 涨停(${f2(tail.nextLimitUp)})也不触发",
                    context.getColor(R.color.yidong_safe),
                    topMargin = 10,
                ),
            )
        }

        card.addView(
            metricRow(
                context,
                metric(context, "今日触线", f2(tail.trigger), context.getColor(R.color.yidong_danger), 17f),
                metric(context, "今日安全", f2(tail.safeHighest), context.getColor(R.color.yidong_safe), 17f),
                metric(context, "明日触线", f2(tail.triggerTomorrow), context.getColor(R.color.yidong_accent_soft), 17f),
            ),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 12) },
        )

        val secondary = context.getColor(R.color.yidong_text_secondary)
        if (triggered) {
            card.addView(actionLine(context, "📤 异动必出 ${f2(tail.safeHighest)} · 红线确认 ${f2(tail.trigger)}", secondary))
            card.addView(actionLine(context, "📥 无异动极限 ${f2(tail.safeHighest)} · 稳健缓冲 ${f2(tail.saferBuy)}", secondary))
        } else if (!noRiskTomorrow) {
            card.addView(actionLine(context, "📤 异动必出 ${f2(tail.safeHighest)} · 红线确认 ${f2(tail.trigger)}", secondary))
            card.addView(
                actionLine(
                    context,
                    "📥 无异动极限 ${f2(tail.safeTomorrow)} · 稳健缓冲 ${f2(tail.safeTomorrow - 0.01)}",
                    secondary,
                ),
            )
            val priceNow = result.priceNow
            if (priceNow != null && priceNow > 0) {
                val spaceSafe = (tail.safeTomorrow - priceNow) / priceNow * 100.0
                val spaceTrigger = (tail.triggerTomorrow - priceNow) / priceNow * 100.0
                card.addView(
                    actionLine(
                        context,
                        "当前 ${f2(priceNow)} → 明日安全空间 ${signed2(spaceSafe)}% · 触线空间 ${signed2(spaceTrigger)}%",
                        context.getColor(R.color.yidong_text_muted),
                    ),
                )
            }
        }
        return card
    }

    // ---------- 连板小结卡 ----------

    private fun boardCard(context: Context, board: BoardPathResult): View {
        val card = card(context)
        card.addView(
            TextView(context).apply {
                text = "连板测算"
                setTextColor(context.getColor(R.color.yidong_text_primary))
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
            },
        )
        val secondary = context.getColor(R.color.yidong_text_secondary)
        val bullets = mutableListOf<String>()
        if (board.leadCount == 0) {
            bullets += "今起顶格也拉不满板，需等最敏感低点滚出"
        } else {
            bullets += "今起可连 ${board.leadCount} 个满板（至 ${board.rows[board.leadCount - 1].date}）"
        }
        if (board.longestCount > board.leadCount) {
            bullets += "最长连板窗口：${board.rows[board.longestStartIndex].date} 起可连 ${board.longestCount} 个满板"
        }
        board.firstJump?.let { jump ->
            bullets += "最敏感低点 ${jump.previousBindBase} 约 D+${jump.dayOffset}（${jump.date}）滚出 → 异动线 ${f2(jump.previousSafe)} 跳至 ${f2(jump.newSafe)}"
        }
        bullets += "10日${f0(board.tenDayThreshold)}%约束：冷启动≈${board.coldStartCeiling}个满板封顶"
        bullets.forEach {
            card.addView(actionLine(context, "· $it", secondary))
        }
        return card
    }

    // ---------- 构件 ----------

    private fun card(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12))
        background = GradientDrawable().apply {
            setColor(context.getColor(R.color.yidong_surface))
            setStroke(dp(context, 1), context.getColor(R.color.yidong_stroke))
            cornerRadius = dp(context, 12).toFloat()
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(context, 10) }
    }

    private fun banner(
        context: Context,
        text: String,
        color: Int,
        topMargin: Int = 0,
    ): TextView = TextView(context).apply {
        this.text = text
        setTextColor(color)
        textSize = 12f
        setPadding(dp(context, 10), dp(context, 8), dp(context, 10), dp(context, 8))
        background = GradientDrawable().apply {
            setColor(withAlpha(color, 0x14))
            setStroke(dp(context, 1), withAlpha(color, 0x55))
            cornerRadius = dp(context, 10).toFloat()
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(context, 10)
            this.topMargin = dp(context, topMargin)
        }
    }

    private fun pill(context: Context, text: String, fg: Int, bg: Int): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(fg)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(context, 8), dp(context, 3), dp(context, 8), dp(context, 3))
            background = GradientDrawable().apply {
                setColor(bg)
                cornerRadius = dp(context, 10).toFloat()
            }
        }

    private fun prettyDate(ymd: String): String =
        if (ymd.length == 8) "${ymd.substring(0, 4)}-${ymd.substring(4, 6)}-${ymd.substring(6, 8)}" else ymd

    private fun metric(
        context: Context,
        label: String,
        value: String,
        valueColor: Int,
        valueSize: Float = 15f,
    ): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(
            TextView(context).apply {
                text = label
                setTextColor(context.getColor(R.color.yidong_text_muted))
                textSize = 11f
                setSingleLine(true)
            },
        )
        addView(
            TextView(context).apply {
                text = value
                setTextColor(valueColor)
                textSize = valueSize
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(context, 2), 0, 0)
            },
        )
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    }

    private fun metricRow(context: Context, vararg metrics: View): LinearLayout =
        LinearLayout(context).apply {
            metrics.forEach { addView(it) }
        }

    private fun actionLine(context: Context, text: String, color: Int): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(color)
            textSize = 12f
            setPadding(0, dp(context, 6), 0, 0)
        }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun f0(value: Double): String = String.format(Locale.US, "%.0f", value)
    private fun f1(value: Double): String = String.format(Locale.US, "%.1f", value)
    private fun f2(value: Double): String = String.format(Locale.US, "%.2f", value)
    private fun signed2(value: Double): String = String.format(Locale.US, "%+.2f", value)
}
