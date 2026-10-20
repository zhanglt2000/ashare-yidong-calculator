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
import com.zhanglt2000.yidong.engine.PriceDisplay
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
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }

        (result.warningsBeforeHeader + result.insufficientRuleWarnings)
            .filter { it.isNotBlank() }
            .forEach { warning ->
                root.addView(
                    banner(context, warning, AppTheme.color(context, R.color.yidong_warn)),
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
                    "近期已触发异动 · ${trigger.ruleLabel}\n$timing$through",
                    AppTheme.color(context, R.color.yidong_danger),
                ),
            )
        }

        root.addView(heroCard(context, result))
        result.windowResults.forEach { root.addView(windowCard(context, it, result.preClose)) }
        result.tailStrategy?.let { root.addView(tailCard(context, result, it)) }
        result.boardPath?.let { root.addView(boardCard(context, it)) }
            ?: result.boardPathSkipReason?.let {
                root.addView(banner(context, "连板测算跳过: $it", AppTheme.color(context, R.color.yidong_warn)))
            }
        return root
    }

    // ---------- Hero ----------

    private fun heroCard(context: Context, result: YidongResult): View {
        val card = card(context).apply {
            background = AppTheme.accentGradient(context, 20)
            elevation = dp(context, if (AppTheme.dark) 0 else 6).toFloat()
        }

        val topRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val nameBlock = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        nameBlock.addView(
            TextView(context).apply {
                text = result.stockName
                setTextColor(AppTheme.color(context, R.color.yidong_hero_text))
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
            },
        )
        nameBlock.addView(
            TextView(context).apply {
                text = "${result.stockCode} · ${result.today.orEmpty()} ${result.mode.orEmpty()}"
                setTextColor(AppTheme.color(context, R.color.yidong_hero_muted))
                textSize = 11f
            },
        )
        topRow.addView(nameBlock, LinearLayout.LayoutParams(0, -2, 1f))
        topRow.addView(
            pill(
                context,
                "±${f0(result.limitPct * 100.0)}%板",
                AppTheme.color(context, R.color.yidong_cyan),
                AppTheme.color(context, R.color.yidong_cyan),
            ),
        )
        card.addView(topRow)

        val priceNow = result.priceNow
        val preClose = result.preClose
        if (priceNow != null && preClose != null && preClose > 0) {
            val changePct = (priceNow / preClose - 1.0) * 100.0
            val changeColor = AppTheme.color(context,
                if (changePct >= 0) R.color.yidong_hero_up else R.color.yidong_hero_down,
            )
            val priceRow = LinearLayout(context).apply {
                gravity = Gravity.BOTTOM
                setPadding(0, dp(context, 6), 0, 0)
            }
            priceRow.addView(
                TextView(context).apply {
                    text = f2(priceNow)
                    setTextColor(changeColor)
                    textSize = 34f
                    typeface = Typeface.create("monospace", Typeface.NORMAL)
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
                    setTextColor(AppTheme.color(context, R.color.yidong_hero_muted))
                    textSize = 11f
                    setPadding(0, dp(context, 4), 0, 0)
                },
            )
        }
        return card
    }

    // ---------- 窗口卡 ----------

    private fun windowCard(context: Context, window: WindowResult, preClose: Double?): View {
        val card = card(context)
        val triggered = window.deviation >= window.threshold

        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(
            TextView(context).apply {
                text = "${window.label}窗口"
                setTextColor(AppTheme.color(context, R.color.yidong_text_primary))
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
                    AppTheme.color(context, R.color.yidong_danger),
                    withAlpha(AppTheme.color(context, R.color.yidong_danger), 0x26),
                )
            } else {
                pill(
                    context,
                    "剩余 ${f1(window.threshold - window.deviation)}%",
                    AppTheme.color(context, R.color.yidong_safe),
                    withAlpha(AppTheme.color(context, R.color.yidong_safe), 0x1F),
                )
            },
        )
        card.addView(header)

        val ratio = (window.deviation / window.threshold).coerceIn(0.0, 1.0)
        val barColor = AppTheme.color(context,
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
                progressDrawable = roundedTrack(context, barColor)
            },
            LinearLayout.LayoutParams(-1, dp(context, 6)).apply {
                topMargin = dp(context, 12)
            },
        )
        card.addView(
            TextView(context).apply {
                text = "偏离 ${f1(window.deviation)}% / 阈值 ${f0(window.threshold)}%\n价格下方涨跌幅均相对昨收 ${preClose?.let { f2(it) } ?: "—"}"
                setTextColor(AppTheme.color(context, R.color.yidong_text_muted))
                textSize = 11f
                setPadding(0, dp(context, 4), 0, 0)
            },
        )

        val grid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(context, 10), 0, 0)
        }
        val primary = AppTheme.color(context, R.color.yidong_text_primary)
        val safe = AppTheme.color(context, R.color.yidong_safe)
        grid.addView(
            metricRow(
                context,
                metric(context, "今日触线", f2(window.trigger), primary, pct = PriceDisplay.percent(window.trigger, preClose)),
                metric(context, "今日安全", f2(window.safe), safe, pct = PriceDisplay.percent(window.safe, preClose)),
            ),
        )
        grid.addView(
            metricRow(
                context,
                metric(context, "明日触线", f2(window.triggerTomorrow), primary, pct = PriceDisplay.percent(window.triggerTomorrow, preClose)),
                metric(context, "明日安全", f2(window.safeTomorrow), safe, pct = PriceDisplay.percent(window.safeTomorrow, preClose)),
            ),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 8) },
        )
        card.addView(grid)

        card.addView(
            TextView(context).apply {
                text = "基准 ${window.baseDate} @${f2(window.basePrice)} · " +
                    "指数 ${signed2(window.indexChange * 100.0)}%"
                setTextColor(AppTheme.color(context, R.color.yidong_text_muted))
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
                setTextColor(AppTheme.color(context, R.color.yidong_text_primary))
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        header.addView(
            pill(
                context,
                "最严约束 ${tail.binding.label}",
                AppTheme.color(context, R.color.yidong_warn),
                withAlpha(AppTheme.color(context, R.color.yidong_warn), 0x1F),
            ),
        )
        card.addView(header)
        card.addView(actionLine(context, "价格涨跌幅均相对昨收 ${result.preClose?.let { f2(it) } ?: "—"}", AppTheme.color(context, R.color.yidong_text_muted)))

        if (triggered) {
            card.addView(
                banner(
                    context,
                    "${tail.binding.label}已触发 · 收盘 ≤ ${PriceDisplay.label(tail.safeHighest, result.preClose)} 可解除",
                    AppTheme.color(context, R.color.yidong_danger),
                    topMargin = 10,
                ),
            )
        } else if (noRiskTomorrow) {
            card.addView(
                banner(
                    context,
                    "明日无异动风险 · 涨停(${PriceDisplay.label(tail.nextLimitUp, result.preClose)})也不触发",
                    AppTheme.color(context, R.color.yidong_safe),
                    topMargin = 10,
                ),
            )
        }

        card.addView(
            metricRow(
                context,
                metric(context, "今日触线", f2(tail.trigger), AppTheme.color(context, R.color.yidong_danger), 16f, PriceDisplay.percent(tail.trigger, result.preClose)),
                metric(context, "今日安全", f2(tail.safeHighest), AppTheme.color(context, R.color.yidong_safe), 16f, PriceDisplay.percent(tail.safeHighest, result.preClose)),
                metric(context, "明日触线", f2(tail.triggerTomorrow), AppTheme.color(context, R.color.yidong_accent_soft), 16f, PriceDisplay.percent(tail.triggerTomorrow, result.preClose)),
            ),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 12) },
        )

        val secondary = AppTheme.color(context, R.color.yidong_text_secondary)
        if (triggered) {
            card.addView(actionLine(context, "异动必出 ${PriceDisplay.label(tail.safeHighest, result.preClose)} · 红线确认 ${PriceDisplay.label(tail.trigger, result.preClose)}", secondary))
            card.addView(actionLine(context, "无异动极限 ${PriceDisplay.label(tail.safeHighest, result.preClose)} · 稳健缓冲 ${PriceDisplay.label(tail.saferBuy, result.preClose)}", secondary))
        } else if (!noRiskTomorrow) {
            card.addView(actionLine(context, "异动必出 ${PriceDisplay.label(tail.safeHighest, result.preClose)} · 红线确认 ${PriceDisplay.label(tail.trigger, result.preClose)}", secondary))
            card.addView(
                actionLine(
                    context,
                    "无异动极限 ${PriceDisplay.label(tail.safeTomorrow, result.preClose)} · 稳健缓冲 ${PriceDisplay.label(tail.safeTomorrow - 0.01, result.preClose)}",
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
                        AppTheme.color(context, R.color.yidong_text_muted),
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
                setTextColor(AppTheme.color(context, R.color.yidong_text_primary))
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
            },
        )
        val secondary = AppTheme.color(context, R.color.yidong_text_secondary)
        val bullets = mutableListOf<String>()
        val startDate = prettyDate(board.rows.first().date)
        when {
            board.longestCount == 0 -> bullets += "未来 ${board.rows.size} 个交易日内暂无满板窗口"
            board.longestStartIndex == 0 ->
                bullets += "$startDate 起最多连 ${board.longestCount} 个满板，无需再压异动"
            else -> {
                bullets += "还需压异动 ${board.longestStartIndex} 个交易日（$startDate 起，含起算日）"
                bullets += "${prettyDate(board.rows[board.longestStartIndex].date)} 起最多连 ${board.longestCount} 个满板"
            }
        }
        bullets.forEach {
            card.addView(actionLine(context, "· $it", secondary))
        }
        return card
    }

    // ---------- 构件 ----------

    private fun card(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(context, 18), dp(context, 18), dp(context, 18), dp(context, 18))
        background = GradientDrawable().apply {
            setColor(AppTheme.color(context, R.color.yidong_surface))
            // Light themes rely on a soft shadow; dark themes keep a hairline edge.
            setStroke(dp(context, 1), withAlpha(AppTheme.color(context, R.color.yidong_stroke), if (AppTheme.dark) 0xFF else 0x99))
            cornerRadius = dp(context, 20).toFloat()
        }
        elevation = dp(context, if (AppTheme.dark) 0 else 2).toFloat()
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(context, 12) }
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
        setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
        setLineSpacing(0f, 1.2f)
        background = GradientDrawable().apply {
            setColor(withAlpha(color, 0x14))
            setStroke(dp(context, 1), withAlpha(color, 0x33))
            cornerRadius = dp(context, 12).toFloat()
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
            setPadding(dp(context, 10), dp(context, 4), dp(context, 10), dp(context, 4))
            background = GradientDrawable().apply {
                setColor(withAlpha(bg, 0x1F))
                cornerRadius = dp(context, 999).toFloat()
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
        pct: String? = null,
    ): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(context, 10), dp(context, 9), dp(context, 8), dp(context, 9))
        background = GradientDrawable().apply {
            setColor(AppTheme.color(context, R.color.yidong_surface_raised))
            cornerRadius = dp(context, 14).toFloat()
        }
        addView(
            TextView(context).apply {
                text = label
                setTextColor(AppTheme.color(context, R.color.yidong_text_muted))
                textSize = 11f
                setSingleLine(true)
            },
        )
        addView(
            TextView(context).apply {
                text = value
                setTextColor(valueColor)
                textSize = valueSize
                typeface = Typeface.create("monospace", Typeface.BOLD)
                setSingleLine(true)
                setAutoSizeTextTypeUniformWithConfiguration(11, valueSize.toInt(), 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                setPadding(0, dp(context, 2), 0, 0)
            },
        )
        if (pct != null) addView(TextView(context).apply {
            text = pct
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(AppTheme.color(context, R.color.yidong_text_secondary))
            setPadding(0, dp(context, 3), 0, 0)
        })
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    }

    private fun metricRow(context: Context, vararg metrics: View): LinearLayout =
        LinearLayout(context).apply {
            metrics.forEachIndexed { index, metric ->
                addView(metric)
                if (index < metrics.lastIndex) (metric.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(context, 8)
            }
        }

    private fun actionLine(context: Context, text: String, color: Int): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(color)
            textSize = 12f
            setPadding(0, dp(context, 6), 0, 0)
        }

    private fun roundedTrack(context: Context, fill: Int): android.graphics.drawable.LayerDrawable {
        val radius = dp(context, 3).toFloat()
        val track = GradientDrawable().apply { setColor(AppTheme.color(context, R.color.yidong_surface_raised)); cornerRadius = radius }
        val bar = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(withAlpha(fill, 0xB3), fill),
        ).apply { cornerRadius = radius }
        return android.graphics.drawable.LayerDrawable(
            arrayOf(track, android.graphics.drawable.ClipDrawable(bar, Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL)),
        ).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }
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
