package com.yidong.calc.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.yidong.calc.R
import com.yidong.calc.data.IntradaySeries
import com.yidong.calc.engine.PriceDisplay
import com.yidong.calc.engine.TailStrategy
import com.yidong.calc.engine.WindowResult
import com.yidong.calc.engine.YidongResult
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Renders [YidongResult] as structured financial instrument cards:
 * Hero ticker + intraday price caliper, deviation window gauges,
 * tail-session 2x2 order bracket matrix, and board-path summary.
 */
object StructuredReportView {

    fun build(context: Context, result: YidongResult, intraday: IntradaySeries? = null): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        (result.warningsBeforeHeader + result.insufficientRuleWarnings)
            .filter { it.isNotBlank() }
            .forEach { warning ->
                root.addView(banner(context, warning, AppTheme.current.warn))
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
                    AppTheme.current.danger,
                ),
            )
        }

        root.addView(heroCard(context, result, intraday))

        val preClose = result.preClose
        if (preClose != null && preClose > 0 && result.windowResults.isNotEmpty()) {
            root.addView(
                TextView(context).apply {
                    text = "以下临界价下方涨跌幅均相对昨收 ${f2(preClose)}"
                    setTextColor(AppTheme.current.muted)
                    textSize = 11f
                    setPadding(dp(context, 4), 0, dp(context, 4), dp(context, 10))
                },
            )
        }

        result.windowResults.forEach { root.addView(windowCard(context, it, preClose)) }
        result.tailStrategy?.let { root.addView(tailCard(context, result, it)) }
        result.boardPath?.let { root.addView(boardCard(context, result)) }
            ?: result.boardPathSkipReason?.let {
                root.addView(banner(context, "连板测算跳过: $it", AppTheme.current.warn))
            }
        return root
    }

    private val tabularRegular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val tabularMedium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val tabularBold: Typeface = Typeface.create("sans-serif", Typeface.BOLD)

    // ---------- Hero Ticker + Intraday Caliper ----------

    private fun heroCard(context: Context, result: YidongResult, intraday: IntradaySeries?): View {
        val p = AppTheme.current
        val shell = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = AppTheme.heroBackground(context, 22)
            elevation = dp(context, if (p.dark) 0 else 2).toFloat()
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(context, 12) }
            setPadding(dp(context, 14), dp(context, 16), dp(context, 16), dp(context, 16))
        }

        // Left soft capsule accent bar
        shell.addView(
            View(context).apply {
                background = GradientDrawable().apply {
                    setColor(AppTheme.alpha(p.accent, 0xB0))
                    cornerRadius = dp(context, 999).toFloat()
                }
            },
            LinearLayout.LayoutParams(dp(context, 3), -1).apply {
                marginEnd = dp(context, 12)
                topMargin = dp(context, 4)
                bottomMargin = dp(context, 4)
            },
        )

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val topRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val nameBlock = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        nameBlock.addView(
            TextView(context).apply {
                text = result.stockName
                setTextColor(p.text)
                textSize = 19.5f
                typeface = tabularBold
            },
        )
        val dateText = result.today?.let { prettyDate(it) }.orEmpty()
        nameBlock.addView(
            TextView(context).apply {
                text = "${result.stockCode} · $dateText ${result.mode.orEmpty()}".trim()
                setTextColor(p.muted)
                textSize = 11f
                typeface = tabularRegular
                fontFeatureSettings = "tnum"
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(context, 2), dp(context, 6), 0)
            },
        )
        topRow.addView(nameBlock, LinearLayout.LayoutParams(0, -2, 1f))
        topRow.addView(
            pill(
                context,
                "±${f0(result.limitPct * 100.0)}%板",
                p.accent,
                AppTheme.alpha(p.accent, if (p.dark) 0x22 else 0x12),
            ),
        )
        content.addView(topRow)

        val priceNow = result.priceNow
        val preClose = result.preClose
        if (priceNow != null && preClose != null && preClose > 0) {
            val changePct = (priceNow / preClose - 1.0) * 100.0
            val changeColor = if (changePct >= 0) p.danger else p.safe

            val midRow = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(context, 10), 0, dp(context, 4))
            }

            val priceCluster = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
            priceCluster.addView(
                TextView(context).apply {
                    text = f2(priceNow)
                    setTextColor(changeColor)
                    textSize = 31f
                    typeface = tabularBold
                    fontFeatureSettings = "tnum"
                    letterSpacing = -0.02f
                    setSingleLine(true)
                },
            )
            priceCluster.addView(
                pill(
                    context,
                    "${signed2(changePct)}%",
                    changeColor,
                    AppTheme.alpha(changeColor, if (p.dark) 0x22 else 0x12),
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                        marginStart = dp(context, 9)
                    }
                },
            )
            midRow.addView(priceCluster, LinearLayout.LayoutParams(0, -2, 1f))

            // Right compact metadata column
            val rightMeta = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
            }
            rightMeta.addView(
                TextView(context).apply {
                    text = "基准指数"
                    setTextColor(p.muted)
                    textSize = 10f
                    gravity = Gravity.END
                },
            )
            rightMeta.addView(
                TextView(context).apply {
                    text = result.indexCode
                    setTextColor(p.secondary)
                    textSize = 11.5f
                    typeface = tabularMedium
                    fontFeatureSettings = "tnum"
                    gravity = Gravity.END
                },
            )
            midRow.addView(rightMeta)
            content.addView(midRow)

            // Intraday minute chart (when available for this session)
            val usableIntraday = intraday?.takeIf {
                it.points.size >= 2 && (result.today == null || it.tradeDateYmd == result.today)
            }
            if (usableIntraday != null) {
                content.addView(buildIntradaySection(context, usableIntraday, result.tailStrategy?.trigger))
            }
        }

        shell.addView(content, LinearLayout.LayoutParams(0, -2, 1f))
        return shell
    }

    private fun buildIntradaySection(
        context: Context,
        series: IntradaySeries,
        tightTrigger: Double?,
    ): View {
        val p = AppTheme.current
        val section = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(context, 8), 0, dp(context, 2))
        }

        val lastPt = series.points.last()
        val legendRow = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 2), 0, dp(context, 2), dp(context, 5))
        }
        val leftLegend = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        leftLegend.addView(legendSwatch(context, p.danger, widthDp = 6))
        leftLegend.addView(
            legendSwatch(context, p.safe, widthDp = 6).apply {
                (layoutParams as LinearLayout.LayoutParams).marginStart = dp(context, 1)
            },
        )
        leftLegend.addView(
            TextView(context).apply {
                text = "水上红/水下绿"
                setTextColor(p.muted)
                textSize = 10f
                setPadding(dp(context, 4), 0, dp(context, 10), 0)
            },
        )
        lastPt.avgPrice?.let { avg ->
            leftLegend.addView(legendSwatch(context, p.warn))
            leftLegend.addView(
                TextView(context).apply {
                    text = "均价 ${f2(avg)}"
                    setTextColor(p.muted)
                    textSize = 10f
                    typeface = tabularRegular
                    fontFeatureSettings = "tnum"
                    setPadding(dp(context, 4), 0, dp(context, 10), 0)
                },
            )
        }
        val showTrigger = tightTrigger != null && run {
            var maxDiff = series.preClose * 0.003
            series.points.forEach { pt ->
                maxDiff = maxOf(maxDiff, kotlin.math.abs(pt.price - series.preClose))
                pt.avgPrice?.let { maxDiff = maxOf(maxDiff, kotlin.math.abs(it - series.preClose)) }
            }
            kotlin.math.abs(tightTrigger - series.preClose) <= maxDiff * 1.15
        }
        if (showTrigger && tightTrigger != null) {
            leftLegend.addView(legendSwatch(context, p.danger))
            leftLegend.addView(
                TextView(context).apply {
                    text = "触线 ${f2(tightTrigger)}"
                    setTextColor(p.danger)
                    textSize = 10f
                    typeface = tabularMedium
                    fontFeatureSettings = "tnum"
                    setPadding(dp(context, 4), 0, 0, 0)
                },
            )
        }
        legendRow.addView(leftLegend, LinearLayout.LayoutParams(0, -2, 1f))
        legendRow.addView(
            TextView(context).apply {
                text = "${series.sourceName} · ${lastPt.timeHhmm}"
                setTextColor(p.muted)
                textSize = 10f
                typeface = tabularRegular
                fontFeatureSettings = "tnum"
                gravity = Gravity.END
            },
        )
        section.addView(legendRow)

        section.addView(
            IntradayChartView(context).apply {
                setSeries(series, tightTrigger)
            },
            LinearLayout.LayoutParams(-1, dp(context, 128)),
        )
        return section
    }

    private fun legendSwatch(context: Context, color: Int, widthDp: Int = 10): View {
        return View(context).apply {
            background = GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(context, 999).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(context, widthDp), dp(context, 3))
        }
    }

    // ---------- 窗口偏离卡 ----------

    private fun windowCard(context: Context, window: WindowResult, preClose: Double?): View {
        val p = AppTheme.current
        val card = card(context)
        val triggered = window.deviation >= window.threshold

        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(
            TextView(context).apply {
                text = "${window.label}窗口"
                setTextColor(p.text)
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        header.addView(
            if (triggered) {
                pill(
                    context,
                    "已触发 +${f1(window.deviation - window.threshold)}%",
                    p.danger,
                    AppTheme.alpha(p.danger, if (p.dark) 0x2C else 0x1A),
                )
            } else {
                pill(
                    context,
                    "剩余 ${f1(window.threshold - window.deviation)}%",
                    p.safe,
                    AppTheme.alpha(p.safe, if (p.dark) 0x26 else 0x16),
                )
            },
        )
        card.addView(header)

        val ratio = (window.deviation / window.threshold).coerceIn(0.0, 1.0)
        val barColor = when {
            triggered -> p.danger
            ratio >= 0.8 -> p.warn
            else -> p.accent
        }
        card.addView(
            ThresholdGaugeView(context).apply { configure(ratio, barColor) },
            LinearLayout.LayoutParams(-1, dp(context, 8)).apply {
                topMargin = dp(context, 12)
            },
        )

        val gaugeMeta = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 6), 0, dp(context, 12))
        }
        gaugeMeta.addView(
            TextView(context).apply {
                text = "偏离 ${f1(window.deviation)}% / 阈值 ${f0(window.threshold)}%"
                setTextColor(p.muted)
                textSize = 11f
                typeface = tabularRegular
                fontFeatureSettings = "tnum"
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        gaugeMeta.addView(
            TextView(context).apply {
                text = "指数 ${signed2(window.indexChange * 100.0)}%"
                setTextColor(p.muted)
                textSize = 11f
                typeface = tabularRegular
                fontFeatureSettings = "tnum"
            },
        )
        card.addView(gaugeMeta)

        // Asymmetric semantic tiles: Safe ceiling highlighted vs Trigger redline
        card.addView(
            metricRow(
                context,
                semanticMetric(
                    context = context,
                    tag = "● 今日安全",
                    value = f2(window.safe),
                    pct = PriceDisplay.percent(window.safe, preClose),
                    tone = MetricTone.SAFE,
                ),
                semanticMetric(
                    context = context,
                    tag = "▲ 今日触线",
                    value = f2(window.trigger),
                    pct = PriceDisplay.percent(window.trigger, preClose),
                    tone = MetricTone.TRIGGER,
                ),
            ),
        )
        card.addView(
            metricRow(
                context,
                semanticMetric(
                    context = context,
                    tag = "● 明日安全",
                    value = f2(window.safeTomorrow),
                    pct = PriceDisplay.percent(window.safeTomorrow, preClose),
                    tone = MetricTone.SAFE,
                ),
                semanticMetric(
                    context = context,
                    tag = "▲ 明日触线",
                    value = f2(window.triggerTomorrow),
                    pct = PriceDisplay.percent(window.triggerTomorrow, preClose),
                    tone = MetricTone.TRIGGER,
                ),
            ),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 8) },
        )

        card.addView(divider(context, top = 12, bottom = 8))
        card.addView(
            TextView(context).apply {
                text = "最敏感基准 ${prettyDate(window.baseDate)} @${f2(window.basePrice)}"
                setTextColor(p.muted)
                textSize = 11f
                typeface = tabularRegular
                fontFeatureSettings = "tnum"
            },
        )
        return card
    }

    // ---------- 尾盘策略卡 ----------

    private fun tailCard(context: Context, result: YidongResult, tail: TailStrategy): View {
        val p = AppTheme.current
        val card = card(context)
        val triggered = tail.binding.deviation >= tail.binding.threshold
        val noRiskTomorrow = !triggered && tail.triggerTomorrow > tail.nextLimitUp

        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(
            TextView(context).apply {
                text = "尾盘策略"
                setTextColor(p.text)
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        header.addView(
            pill(
                context,
                "最严约束 ${tail.binding.label}",
                p.warn,
                AppTheme.alpha(p.warn, if (p.dark) 0x24 else 0x14),
            ),
        )
        card.addView(header)

        if (triggered) {
            card.addView(
                banner(
                    context,
                    "${tail.binding.label}已触发 · 收盘 ≤ ${PriceDisplay.label(tail.safeHighest, result.preClose)} 可解除",
                    p.danger,
                    topMargin = 10,
                    bottomMargin = 2,
                ),
            )
        } else if (noRiskTomorrow) {
            card.addView(
                banner(
                    context,
                    "明日无异动风险 · 涨停(${PriceDisplay.label(tail.nextLimitUp, result.preClose)})也不触发",
                    p.safe,
                    topMargin = 10,
                    bottomMargin = 2,
                ),
            )
        }

        card.addView(
            metricRow(
                context,
                metric(context, "今日触线", f2(tail.trigger), p.danger, 16f, PriceDisplay.percent(tail.trigger, result.preClose)),
                metric(context, "今日安全", f2(tail.safeHighest), p.safe, 16f, PriceDisplay.percent(tail.safeHighest, result.preClose)),
                metric(context, "明日触线", f2(tail.triggerTomorrow), p.accent, 16f, PriceDisplay.percent(tail.triggerTomorrow, result.preClose)),
            ),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 12) },
        )

        if (triggered || !noRiskTomorrow) {
            card.addView(
                TextView(context).apply {
                    text = "尾盘集合竞价挂单参考"
                    setTextColor(p.muted)
                    textSize = 11f
                    setPadding(0, dp(context, 14), 0, dp(context, 8))
                },
            )
            val buyLimit = if (triggered) tail.safeHighest else tail.safeTomorrow
            val buyBuffer = if (triggered) tail.saferBuy else tail.safeTomorrow - 0.01

            card.addView(
                metricRow(
                    context,
                    orderCell(context, "卖 · 异动必出", tail.safeHighest, result.preClose, p.safe),
                    orderCell(context, "卖 · 红线确认", tail.trigger, result.preClose, p.danger),
                ),
            )
            card.addView(
                metricRow(
                    context,
                    orderCell(context, "买 · 无异动极限", buyLimit, result.preClose, p.accent),
                    orderCell(context, "买 · 稳健缓冲", buyBuffer, result.preClose, p.secondary),
                ),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 8) },
            )

            val priceNow = result.priceNow
            if (!triggered && priceNow != null && priceNow > 0) {
                val spaceSafe = (tail.safeTomorrow - priceNow) / priceNow * 100.0
                val spaceTrigger = (tail.triggerTomorrow - priceNow) / priceNow * 100.0
                card.addView(divider(context, top = 12, bottom = 8))
                card.addView(
                    TextView(context).apply {
                        text = "当前 ${f2(priceNow)} → 明日安全空间 ${signed2(spaceSafe)}% · 触线空间 ${signed2(spaceTrigger)}%"
                        setTextColor(p.muted)
                        textSize = 11f
                        typeface = tabularRegular
                        fontFeatureSettings = "tnum"
                    },
                )
            }
        }
        return card
    }

    // ---------- 连板测算卡 ----------

    private fun boardCard(context: Context, result: YidongResult): View {
        val p = AppTheme.current
        val card = card(context)

        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(
            TextView(context).apply {
                text = "连板测算"
                setTextColor(p.text)
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        if (result.boardPath != null) {
            header.addView(
                TextView(context).apply {
                    text = "指数横盘假设"
                    setTextColor(p.muted)
                    textSize = 11f
                },
            )
        }
        card.addView(header)

        val bullets = boardSummary(result)
        val firstLine = bullets.firstOrNull().orEmpty()
        val secondLine = bullets.getOrNull(1).orEmpty()

        val verdictColor = when {
            "不会触发" in firstLine -> p.safe
            "会触发" in firstLine -> p.danger
            else -> p.warn
        }
        val verdictIcon = when {
            "不会触发" in firstLine -> "●"
            "会触发" in firstLine -> "▲"
            else -> "◆"
        }
        card.addView(
            TextView(context).apply {
                text = "$verdictIcon  $firstLine"
                setTextColor(verdictColor)
                textSize = 13f
                typeface = tabularMedium
                setPadding(dp(context, 13), dp(context, 10), dp(context, 13), dp(context, 10))
                background = GradientDrawable().apply {
                    setColor(AppTheme.alpha(verdictColor, if (p.dark) 0x1D else 0x10))
                    cornerRadius = dp(context, 14).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 10) }
            },
        )

        val board = result.boardPath
        if (board != null && board.longestCount > 0 && board.rows.isNotEmpty()) {
            val shanghaiToday = LocalDate.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.BASIC_ISO_DATE)
            val waitDays = board.rows.take(board.longestStartIndex).count { it.date >= shanghaiToday }
            val startTag = if (board.rows.first().date == shanghaiToday) "含今日" else "下个交易日起"
            card.addView(
                metricRow(
                    context,
                    boardStatTile(context, "需压异动等待 ($startTag)", "${waitDays} 天", p.text),
                    boardStatTile(context, "窗口连续满板", "${board.longestCount} 个满板", p.accent),
                ),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 10) },
            )
        }

        if (secondLine.isNotBlank()) {
            card.addView(
                TextView(context).apply {
                    text = highlightNumbers(secondLine, p.text)
                    setTextColor(p.secondary)
                    textSize = 12f
                    setLineSpacing(0f, 1.35f)
                    setPadding(0, dp(context, 10), 0, 0)
                },
            )
        }
        return card
    }

    // ---------- 构件 ----------

    private enum class MetricTone { SAFE, TRIGGER }

    private fun card(context: Context): LinearLayout {
        val p = AppTheme.current
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18), dp(context, 18), dp(context, 18), dp(context, 18))
            background = GradientDrawable().apply {
                setColor(p.surface)
                setStroke(
                    dp(context, 1),
                    if (p.dark) AppTheme.alpha(p.border, 0x78) else AppTheme.alpha(p.border, 0x55),
                )
                cornerRadius = dp(context, 22).toFloat()
            }
            elevation = dp(context, if (p.dark) 0 else 1).toFloat()
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(context, 12) }
        }
    }

    private fun banner(
        context: Context,
        text: String,
        color: Int,
        topMargin: Int = 0,
        bottomMargin: Int = 10,
    ): View {
        val p = AppTheme.current
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 13), dp(context, 10), dp(context, 13), dp(context, 10))
            background = GradientDrawable().apply {
                setColor(AppTheme.alpha(color, if (p.dark) 0x1C else 0x0F))
                cornerRadius = dp(context, 16).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                this.topMargin = dp(context, topMargin)
                this.bottomMargin = dp(context, bottomMargin)
            }
        }
        box.addView(
            View(context).apply {
                background = GradientDrawable().apply {
                    setColor(AppTheme.alpha(color, 0xB8))
                    cornerRadius = dp(context, 999).toFloat()
                }
            },
            LinearLayout.LayoutParams(dp(context, 3), -1).apply {
                marginEnd = dp(context, 10)
                this.topMargin = dp(context, 2)
                this.bottomMargin = dp(context, 2)
            },
        )
        box.addView(
            TextView(context).apply {
                this.text = text
                setTextColor(color)
                textSize = 12f
                typeface = tabularRegular
                fontFeatureSettings = "tnum"
                setLineSpacing(0f, 1.32f)
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        return box
    }

    private fun pill(
        context: Context,
        text: String,
        fg: Int,
        bg: Int,
        borderColor: Int? = null,
    ): TextView = TextView(context).apply {
        this.text = text
        setTextColor(fg)
        textSize = 11f
        typeface = tabularMedium
        fontFeatureSettings = "tnum"
        setSingleLine(true)
        setPadding(dp(context, 10), dp(context, 4), dp(context, 10), dp(context, 4))
        background = GradientDrawable().apply {
            setColor(bg)
            cornerRadius = dp(context, 999).toFloat()
            if (borderColor != null) setStroke(dp(context, 1), borderColor)
        }
    }

    private fun semanticMetric(
        context: Context,
        tag: String,
        value: String,
        pct: String,
        tone: MetricTone,
    ): View {
        val p = AppTheme.current
        val isSafe = tone == MetricTone.SAFE
        val accentColor = if (isSafe) p.safe else p.danger
        val valueColor = if (isSafe) p.safe else p.text
        val bgColor = if (isSafe) {
            AppTheme.blend(p.surface, p.safe, if (p.dark) 0.14f else 0.08f)
        } else {
            AppTheme.blend(p.surface, p.raised, 0.78f)
        }

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 13), dp(context, 11), dp(context, 11), dp(context, 11))
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dp(context, 16).toFloat()
            }
            addView(
                TextView(context).apply {
                    text = tag
                    setTextColor(if (isSafe) accentColor else p.muted)
                    textSize = 11f
                    typeface = tabularMedium
                    setSingleLine(true)
                },
            )
            addView(
                TextView(context).apply {
                    text = value
                    setTextColor(valueColor)
                    textSize = 17f
                    typeface = tabularBold
                    fontFeatureSettings = "tnum"
                    setSingleLine(true)
                    setAutoSizeTextTypeUniformWithConfiguration(12, 17, 1, TypedValue.COMPLEX_UNIT_SP)
                    setPadding(0, dp(context, 3), 0, 0)
                },
            )
            addView(
                TextView(context).apply {
                    text = pct
                    textSize = 11f
                    typeface = tabularRegular
                    fontFeatureSettings = "tnum"
                    setTextColor(p.secondary)
                    setPadding(0, dp(context, 2), 0, 0)
                },
            )
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
    }

    private fun metric(
        context: Context,
        label: String,
        value: String,
        valueColor: Int,
        valueSize: Float = 15f,
        pct: String? = null,
    ): View {
        val p = AppTheme.current
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 11), dp(context, 10), dp(context, 9), dp(context, 10))
            background = GradientDrawable().apply {
                setColor(AppTheme.blend(p.surface, p.raised, 0.78f))
                cornerRadius = dp(context, 15).toFloat()
            }
            addView(
                TextView(context).apply {
                    text = label
                    setTextColor(p.muted)
                    textSize = 11f
                    setSingleLine(true)
                },
            )
            addView(
                TextView(context).apply {
                    text = value
                    setTextColor(valueColor)
                    textSize = valueSize
                    typeface = tabularBold
                    fontFeatureSettings = "tnum"
                    setSingleLine(true)
                    setAutoSizeTextTypeUniformWithConfiguration(11, valueSize.toInt(), 1, TypedValue.COMPLEX_UNIT_SP)
                    setPadding(0, dp(context, 2), 0, 0)
                },
            )
            if (pct != null) {
                addView(
                    TextView(context).apply {
                        text = pct
                        textSize = 11f
                        typeface = tabularRegular
                        fontFeatureSettings = "tnum"
                        setTextColor(p.secondary)
                        setPadding(0, dp(context, 3), 0, 0)
                    },
                )
            }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
    }

    private fun orderCell(
        context: Context,
        label: String,
        price: Double,
        preClose: Double?,
        accentColor: Int,
    ): View {
        val p = AppTheme.current
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 12), dp(context, 10), dp(context, 11), dp(context, 10))
            background = GradientDrawable().apply {
                setColor(AppTheme.blend(p.surface, p.raised, 0.78f))
                cornerRadius = dp(context, 14).toFloat()
            }
            addView(
                TextView(context).apply {
                    text = label
                    setTextColor(p.muted)
                    textSize = 11f
                    setSingleLine(true)
                },
            )
            val valRow = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(context, 3), 0, 0)
            }
            valRow.addView(
                TextView(context).apply {
                    text = f2(price)
                    setTextColor(accentColor)
                    textSize = 14.5f
                    typeface = tabularBold
                    fontFeatureSettings = "tnum"
                    setSingleLine(true)
                    setAutoSizeTextTypeUniformWithConfiguration(11, 15, 1, TypedValue.COMPLEX_UNIT_SP)
                },
                LinearLayout.LayoutParams(0, -2, 1f),
            )
            valRow.addView(
                TextView(context).apply {
                    text = PriceDisplay.percent(price, preClose)
                    setTextColor(p.secondary)
                    textSize = 11f
                    typeface = tabularRegular
                    fontFeatureSettings = "tnum"
                    setSingleLine(true)
                },
            )
            addView(valRow)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
    }

    private fun boardStatTile(
        context: Context,
        label: String,
        value: String,
        valueColor: Int,
    ): View {
        val p = AppTheme.current
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
            background = GradientDrawable().apply {
                setColor(AppTheme.blend(p.surface, p.raised, 0.78f))
                cornerRadius = dp(context, 15).toFloat()
            }
            addView(
                TextView(context).apply {
                    text = label
                    setTextColor(p.muted)
                    textSize = 11f
                    setSingleLine(true)
                },
            )
            addView(
                TextView(context).apply {
                    text = value
                    setTextColor(valueColor)
                    textSize = 16f
                    typeface = tabularBold
                    fontFeatureSettings = "tnum"
                    setSingleLine(true)
                    setPadding(0, dp(context, 3), 0, 0)
                },
            )
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
    }

    private fun metricRow(context: Context, vararg metrics: View): LinearLayout =
        LinearLayout(context).apply {
            metrics.forEachIndexed { index, metric ->
                addView(metric)
                if (index < metrics.lastIndex) {
                    (metric.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(context, 8)
                }
            }
        }

    private fun divider(context: Context, top: Int, bottom: Int): View = View(context).apply {
        setBackgroundColor(AppTheme.alpha(AppTheme.current.border, 0x65))
        layoutParams = LinearLayout.LayoutParams(-1, dp(context, 1)).apply {
            topMargin = dp(context, top)
            bottomMargin = dp(context, bottom)
        }
    }

    private fun highlightNumbers(text: String, color: Int): CharSequence {
        val spanned = SpannableString(text)
        for (m in Regex("""\d+天|\d+个满板""").findAll(text)) {
            spanned.setSpan(StyleSpan(Typeface.BOLD), m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            spanned.setSpan(ForegroundColorSpan(color), m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return spanned
    }

    private fun prettyDate(ymd: String): String =
        if (ymd.length == 8) "${ymd.substring(0, 4)}-${ymd.substring(4, 6)}-${ymd.substring(6, 8)}" else ymd

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun f0(value: Double): String = String.format(Locale.US, "%.0f", value)
    private fun f1(value: Double): String = String.format(Locale.US, "%.1f", value)
    private fun f2(value: Double): String = String.format(Locale.US, "%.2f", value)
    private fun signed2(value: Double): String = String.format(Locale.US, "%+.2f", value)
}
