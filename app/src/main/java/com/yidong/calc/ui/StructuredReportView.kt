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
import com.yidong.calc.engine.DodgeAnalysis
import com.yidong.calc.engine.DodgeOutcome
import com.yidong.calc.engine.FastNumberFormat
import com.yidong.calc.engine.PriceDisplay
import com.yidong.calc.engine.TailStrategy
import com.yidong.calc.engine.WindowResult
import com.yidong.calc.engine.YidongResult
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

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
            val baseLabel = result.baselineDate?.let { "${shortMd(it)}收盘价 " } ?: "昨收 "
            root.addView(
                TextView(context).apply {
                    text = "以下临界价下方涨跌幅均相对${baseLabel}${f2(preClose)}"
                    setTextColor(AppTheme.current.muted)
                    textSize = 11f
                    setPadding(dp(context, 4), 0, dp(context, 4), dp(context, 10))
                },
            )
        }

        val shanghaiToday = LocalDate.now(shanghaiZone).format(DateTimeFormatter.BASIC_ISO_DATE)
        val isFutureSession = result.baselineDate != null && result.today != null && result.today > shanghaiToday
        val targetLabel = if (isFutureSession) shortMd(result.today!!) else "今日"
        val nextLabel = if (isFutureSession) {
            result.boardPath?.rows?.getOrNull(1)?.date?.let { shortMd(it) } ?: "下日"
        } else {
            "明日"
        }

        result.windowResults.forEach { root.addView(windowCard(context, it, preClose, targetLabel, nextLabel)) }
        result.tailStrategy?.let { root.addView(tailCard(context, result, it, targetLabel, nextLabel)) }
        result.dodgeAnalysis?.let { root.addView(dodgeCard(context, result, it, targetLabel, nextLabel)) }
        result.boardPath?.let { root.addView(boardCard(context, result, shanghaiToday, isFutureSession)) }
            ?: result.boardPathSkipReason?.let {
                root.addView(banner(context, "连板测算跳过: $it", AppTheme.current.warn))
            }
        return root
    }

    private val shanghaiZone: ZoneId = ZoneId.of("Asia/Shanghai")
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
            val baseDate = result.baselineDate
            val basePre = result.baselinePreClose
            val changePct = if (baseDate != null && basePre != null && basePre > 0) {
                (priceNow / basePre - 1.0) * 100.0
            } else {
                (priceNow / preClose - 1.0) * 100.0
            }
            val changeColor = if (baseDate != null && (basePre == null || basePre <= 0)) {
                p.text
            } else if (changePct >= 0) {
                p.danger
            } else {
                p.safe
            }
            val badgeText = when {
                baseDate != null && basePre != null && basePre > 0 ->
                    "${shortMd(baseDate)}收 ${signed2(changePct)}%"
                baseDate != null -> "昨收基准"
                else -> "${signed2(changePct)}%"
            }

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
                    badgeText,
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

    private fun windowCard(
        context: Context,
        window: WindowResult,
        preClose: Double?,
        targetLabel: String,
        nextLabel: String,
    ): View {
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
                    tag = "● ${targetLabel}安全",
                    value = f2(window.safe),
                    pct = PriceDisplay.percent(window.safe, preClose),
                    tone = MetricTone.SAFE,
                ),
                semanticMetric(
                    context = context,
                    tag = "▲ ${targetLabel}触线",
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
                    tag = "● ${nextLabel}安全",
                    value = f2(window.safeTomorrow),
                    pct = PriceDisplay.percent(window.safeTomorrow, preClose),
                    tone = MetricTone.SAFE,
                ),
                semanticMetric(
                    context = context,
                    tag = "▲ ${nextLabel}触线",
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

    private fun tailCard(
        context: Context,
        result: YidongResult,
        tail: TailStrategy,
        targetLabel: String,
        nextLabel: String,
    ): View {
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
            val closePrefix = if (targetLabel == "今日") "" else targetLabel
            card.addView(
                banner(
                    context,
                    "${tail.binding.label}已触发 · ${closePrefix}收盘 ≤ ${PriceDisplay.label(tail.safeHighest, result.preClose)} 可解除",
                    p.danger,
                    topMargin = 10,
                    bottomMargin = 2,
                ),
            )
        } else if (noRiskTomorrow) {
            card.addView(
                banner(
                    context,
                    "${nextLabel}无异动风险 · 涨停(${PriceDisplay.label(tail.nextLimitUp, result.preClose)})也不触发",
                    p.safe,
                    topMargin = 10,
                    bottomMargin = 2,
                ),
            )
        }

        card.addView(
            metricRow(
                context,
                metric(context, "${targetLabel}触线", f2(tail.trigger), p.danger, 16f, PriceDisplay.percent(tail.trigger, result.preClose)),
                metric(context, "${targetLabel}安全", f2(tail.safeHighest), p.safe, 16f, PriceDisplay.percent(tail.safeHighest, result.preClose)),
                metric(context, "${nextLabel}触线", f2(tail.triggerTomorrow), p.accent, 16f, PriceDisplay.percent(tail.triggerTomorrow, result.preClose)),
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
                val priceRole = if (result.baselineDate != null) "基准" else "当前"
                card.addView(divider(context, top = 12, bottom = 8))
                card.addView(
                    TextView(context).apply {
                        text = "$priceRole ${f2(priceNow)} → ${nextLabel}安全空间 ${signed2(spaceSafe)}% · 触线空间 ${signed2(spaceTrigger)}%"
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

    private fun boardCard(
        context: Context,
        result: YidongResult,
        shanghaiToday: String,
        isFutureSession: Boolean,
    ): View {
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

        val targetToday = result.today ?: shanghaiToday
        val dayLabel = if (isFutureSession) shortMd(targetToday) else "今日"
        val startOverride = if (isFutureSession) "从${shortMd(targetToday)}起" else null
        val bullets = boardSummary(result, today = targetToday, dayLabel = dayLabel, startLabel = startOverride)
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
            val waitDays = board.rows.take(board.longestStartIndex).count { it.date >= targetToday }
            val startTag = when {
                isFutureSession -> "${shortMd(targetToday)}起"
                board.rows.first().date == targetToday -> "含今日"
                else -> "下个交易日起"
            }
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

    // ---------- 绕异动卡片（场景自适应极简版） ----------

    private fun dodgeCard(
        context: Context,
        result: YidongResult,
        dodge: DodgeAnalysis,
        targetLabel: String,
        nextLabel: String,
    ): View {
        val p = AppTheme.current
        val card = card(context)

        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(
            TextView(context).apply {
                text = if (dodge.isPreviewSession) "${targetLabel}绕异动预判" else "绕异动实时"
                setTextColor(p.text)
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        val badgeColor = when (dodge.outcome) {
            DodgeOutcome.TRIGGERED_ANOMALY -> p.danger
            DodgeOutcome.FIRST_QUALIFIED, DodgeOutcome.CONTINUE_QUALIFIED -> p.safe
            DodgeOutcome.FIRST_IMPOSSIBLE, DodgeOutcome.CONTINUE_WATCH -> p.warn
            else -> p.accent
        }
        header.addView(
            pill(
                context,
                dodge.badgeText,
                badgeColor,
                AppTheme.alpha(badgeColor, if (p.dark) 0x26 else 0x16),
            ),
        )
        card.addView(header)

        dodge.baselineRecap?.let { recap ->
            val recapColor = when {
                recap.triggered -> p.danger
                recap.qualifiesFirst || recap.qualifiesContinue -> p.safe
                else -> p.warn
            }
            card.addView(
                banner(
                    context,
                    recap.summary,
                    recapColor,
                    topMargin = 10,
                    bottomMargin = 0,
                ),
            )
        }

        val verdictIcon = when (dodge.outcome) {
            DodgeOutcome.TRIGGERED_ANOMALY -> "▲"
            DodgeOutcome.FIRST_QUALIFIED, DodgeOutcome.CONTINUE_QUALIFIED -> "●"
            else -> "◆"
        }
        card.addView(
            TextView(context).apply {
                text = "$verdictIcon  ${dodge.verdictText}"
                setTextColor(badgeColor)
                textSize = 12.5f
                typeface = tabularMedium
                fontFeatureSettings = "tnum"
                setLineSpacing(0f, 1.35f)
                setPadding(dp(context, 13), dp(context, 10), dp(context, 13), dp(context, 10))
                background = GradientDrawable().apply {
                    setColor(AppTheme.alpha(badgeColor, if (p.dark) 0x1D else 0x10))
                    cornerRadius = dp(context, 14).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 10) }
            },
        )

        when (dodge.outcome) {
            DodgeOutcome.TRIGGERED_ANOMALY -> Unit

            DodgeOutcome.SEALED_LIMIT_UP -> {
                addDodgeTomorrowLine(card, context, result, dodge, targetLabel, nextLabel)
            }

            DodgeOutcome.FIRST_QUALIFIED, DodgeOutcome.FIRST_NEED_RALLY -> {
                card.addView(
                    firstBandMetricsRow(context, result, dodge, title = "● 绕异动带"),
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 10) },
                )
                addFirstConditionChips(card, context, dodge)
                addDodgeTomorrowLine(card, context, result, dodge, targetLabel, nextLabel)
            }

            DodgeOutcome.FIRST_IMPOSSIBLE -> {
                val note = if (dodge.continueDeviationFloor <= dodge.dodgeCeil) {
                    "已持绕异动：偏离 ≥${f0(dodge.dev10MinContinue)}%(${f2(dodge.continueDeviationFloor)}) 且守 MA5(${dodge.ma5Floor?.let(::f2) ?: "—"}) 可续持 · 触线挂卖 ${f2(dodge.tightHang)}"
                } else {
                    "触线 ${f2(dodge.tightTrigger)} · 尾盘挂单 ${f2(dodge.tightHang)}"
                }
                card.addView(
                    TextView(context).apply {
                        text = note
                        setTextColor(p.secondary)
                        textSize = 11.5f
                        fontFeatureSettings = "tnum"
                        setLineSpacing(0f, 1.32f)
                        setPadding(0, dp(context, 9), 0, 0)
                    },
                )
                addDodgeTomorrowLine(card, context, result, dodge, targetLabel, nextLabel)
            }

            DodgeOutcome.CONTINUE_QUALIFIED, DodgeOutcome.CONTINUE_WATCH -> {
                card.addView(
                    continueMetricsRow(context, result, dodge),
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 10) },
                )
                val devOk = dodge.currentDev10 + 1e-9 >= dodge.dev10MinContinue
                val bodyOk = dodge.currentBodyPct?.let { it > 1e-9 }
                val bodyChip = dodge.currentBodyPct?.let {
                    if (it > 1e-9) "收阳 ${signed2(it)}%" else "未收阳 ${signed2(it)}%"
                } ?: "缺开盘"
                val maChip = when (dodge.aboveMa5) {
                    true -> "守 MA5"
                    false -> "破 MA5"
                    null -> "MA5 未知"
                }
                card.addView(
                    metricRow(
                        context,
                        conditionChip(context, "偏离 ${f1(dodge.currentDev10)}%", devOk),
                        conditionChip(context, maChip, dodge.aboveMa5),
                        conditionChip(context, bodyChip, bodyOk),
                    ),
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 8) },
                )
                addDodgeTomorrowLine(card, context, result, dodge, targetLabel, nextLabel)
            }

            DodgeOutcome.PRE_OPEN_WATCH -> {
                if (dodge.prevWall) {
                    card.addView(
                        firstBandMetricsRow(context, result, dodge, title = "● 首次绕异动带"),
                        LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 10) },
                    )
                    card.addView(
                        TextView(context).apply {
                            text = "开盘门槛：偏离 ≥${f0(dodge.dev10MinFirst)}% · 实体 ≥+3%(+${f3Trim(dodge.minBodyYuan)}元) · 上影 ≤3%(≤${f3Trim(dodge.maxShadowYuan)}元) · 守MA5"
                            setTextColor(p.secondary)
                            textSize = 11.5f
                            fontFeatureSettings = "tnum"
                            setLineSpacing(0f, 1.32f)
                            setPadding(0, dp(context, 8), 0, 0)
                        },
                    )
                } else {
                    card.addView(
                        continueMetricsRow(context, result, dodge),
                        LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 10) },
                    )
                    card.addView(
                        TextView(context).apply {
                            text = "续持门槛：偏离 ≥${f0(dodge.dev10MinContinue)}% · 守 MA5 · 收阳 · 未封板（封板恢复断板卖）"
                            setTextColor(p.secondary)
                            textSize = 11.5f
                            fontFeatureSettings = "tnum"
                            setLineSpacing(0f, 1.32f)
                            setPadding(0, dp(context, 8), 0, 0)
                        },
                    )
                }
                addDodgeTomorrowLine(card, context, result, dodge, targetLabel, nextLabel)
            }

            DodgeOutcome.TOMORROW_PREVIEW -> {
                card.addView(
                    metricRow(
                        context,
                        semanticMetric(
                            context = context,
                            tag = "▲ ${nextLabel}10日触线",
                            value = f2(dodge.tenDayTriggerTomorrow),
                            pct = "安全 ${f2(dodge.tenDaySafeTomorrow)}",
                            tone = MetricTone.TRIGGER,
                        ),
                        metric(
                            context = context,
                            label = "已持续持底线",
                            value = f2(dodge.continueDeviationFloor),
                            valueColor = p.accent,
                            valueSize = 16f,
                            pct = "MA5底线 ${dodge.ma5Floor?.let(::f2) ?: "—"}",
                        ),
                    ),
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 10) },
                )
            }
        }
        return card
    }

    private fun continueMetricsRow(
        context: Context,
        result: YidongResult,
        dodge: DodgeAnalysis,
    ): LinearLayout {
        val p = AppTheme.current
        val devSub = if (dodge.isPreviewSession) "基准 ${f1(dodge.currentDev10)}%" else "现 ${f1(dodge.currentDev10)}%"
        val maSub = if (dodge.isPreviewSession) {
            dodge.ma5Floor?.let { PriceDisplay.percent(it, result.preClose) } ?: "不足5日"
        } else {
            when (dodge.aboveMa5) {
                true -> "站上 ${dodge.ma5Current?.let(::f2) ?: ""}".trim()
                false -> "已破 ${dodge.ma5Current?.let(::f2) ?: ""}".trim()
                null -> "不足5日"
            }
        }
        val maColor = if (dodge.isPreviewSession) {
            p.text
        } else {
            when (dodge.aboveMa5) {
                true -> p.safe
                false -> p.danger
                null -> p.text
            }
        }
        return metricRow(
            context,
            metric(
                context = context,
                label = "续持底线 (≥${f0(dodge.dev10MinContinue)}%)",
                value = f2(dodge.continueDeviationFloor),
                valueColor = p.accent,
                valueSize = 15.5f,
                pct = devSub,
            ),
            metric(
                context = context,
                label = "MA5 底线",
                value = dodge.ma5Floor?.let(::f2) ?: "—",
                valueColor = maColor,
                valueSize = 15.5f,
                pct = maSub,
            ),
            metric(
                context = context,
                label = "触线挂卖",
                value = f2(dodge.tightHang),
                valueColor = p.danger,
                valueSize = 15.5f,
                pct = "触线 ${f2(dodge.tightTrigger)}",
            ),
        )
    }

    private fun firstBandMetricsRow(
        context: Context,
        result: YidongResult,
        dodge: DodgeAnalysis,
        title: String,
    ): LinearLayout {
        val p = AppTheme.current
        val hasBand = dodge.hasReachableFirstBand || (dodge.isPreviewSession && dodge.hasValidFirstBand && dodge.requiredFloor <= dodge.dodgeCeil + 1e-9)
        val lo = dodge.requiredFloor
        val hi = dodge.dodgeCeil
        val bandText: String
        val bandSub: String
        val bandTone: MetricTone
        if (hasBand) {
            bandText = if (kotlin.math.abs(lo - hi) < 0.005) f2(hi) else "${f2(lo)}~${f2(hi)}"
            bandSub = if (kotlin.math.abs(lo - hi) < 0.005) {
                PriceDisplay.percent(hi, result.preClose)
            } else {
                "${PriceDisplay.percent(lo, result.preClose)}~${PriceDisplay.percent(hi, result.preClose)}"
            }
            bandTone = MetricTone.SAFE
        } else {
            bandText = "无有效区间"
            bandSub = "条件受阻"
            bandTone = MetricTone.TRIGGER
        }

        val maSub = when {
            dodge.isPreviewSession -> "续持 ${f2(dodge.continueDeviationFloor)}"
            dodge.ma5Current != null -> "现${f2(dodge.ma5Current)} · 续${f2(dodge.continueDeviationFloor)}"
            else -> "续持 ${f2(dodge.continueDeviationFloor)}"
        }
        val maColor = when (dodge.aboveMa5) {
            true -> p.safe
            false -> p.danger
            null -> p.text
        }
        return metricRow(
            context,
            semanticMetric(
                context = context,
                tag = title,
                value = bandText,
                pct = bandSub,
                tone = bandTone,
                weight = 1.35f,
                valueSize = 15.5f,
                minValueSize = 10,
            ),
            semanticMetric(
                context = context,
                tag = "▲ 触线挂卖",
                value = f2(dodge.tightHang),
                pct = "触线 ${f2(dodge.tightTrigger)}",
                tone = MetricTone.TRIGGER,
                weight = 0.95f,
                valueSize = 15.5f,
                minValueSize = 10,
            ),
            metric(
                context = context,
                label = "MA5 底线",
                value = dodge.ma5Floor?.let(::f2) ?: "—",
                valueColor = maColor,
                valueSize = 15.5f,
                pct = maSub,
                weight = 1.0f,
                minValueSize = 10,
            ),
        )
    }

    private fun addFirstConditionChips(card: LinearLayout, context: Context, dodge: DodgeAnalysis) {
        val devOk = dodge.currentDev10 + 1e-9 >= dodge.dev10MinFirst
        val devText = if (devOk) {
            "偏离 ${f1(dodge.currentDev10)}% (≥${f0(dodge.dev10MinFirst)}%)"
        } else {
            "偏离 ${f1(dodge.currentDev10)}% (需${f2(dodge.firstDeviationFloor)})"
        }

        val shadowOk = dodge.conditions.getOrNull(1)?.passed
        val shadowPct = dodge.currentShadowPct
        val shadowText = when {
            shadowPct == null -> "上影 ≤3% (缺高价)"
            shadowOk == false && dodge.shadowMinClose != null && dodge.shadowMinClose > dodge.dodgeCeil + 1e-9 ->
                "上影 ${f2(shadowPct)}% (耗尽)"
            shadowOk == false -> "上影 ${f2(shadowPct)}% (>3%)"
            else -> "上影 ${f2(shadowPct)}% (≤3%)"
        }

        val bodyOk = dodge.conditions.getOrNull(2)?.passed
        val bodyPct = dodge.currentBodyPct
        val bodyText = when {
            bodyPct == null -> "实体 ≥+3% (缺开盘)"
            bodyOk == false && dodge.bodyMinClose != null ->
                "实体 ${signed2(bodyPct)}% (需${f2(dodge.bodyMinClose)})"
            bodyOk == false -> "实体 ${signed2(bodyPct)}% (<+3%)"
            else -> "实体 ${signed2(bodyPct)}% (≥+3%)"
        }

        val maOk = dodge.conditions.getOrNull(3)?.passed
        val maText = when (dodge.aboveMa5) {
            true -> "守MA5 · 未封板"
            false -> "破MA5 (需${dodge.ma5Floor?.let(::f2) ?: "—"})"
            null -> "MA5 不足5日"
        }

        card.addView(
            metricRow(
                context,
                conditionChip(context, devText, devOk),
                conditionChip(context, shadowText, shadowOk),
            ),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 8) },
        )
        card.addView(
            metricRow(
                context,
                conditionChip(context, bodyText, bodyOk),
                conditionChip(context, maText, maOk),
            ),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 6) },
        )
    }

    private fun addDodgeTomorrowLine(
        card: LinearLayout,
        context: Context,
        result: YidongResult,
        dodge: DodgeAnalysis,
        targetLabel: String,
        nextLabel: String,
    ) {
        val priceRef = result.priceNow?.takeIf { it > 0 } ?: return
        val text = if (dodge.isPreviewSession) {
            "${nextLabel}：${targetLabel}横盘收 ${f2(priceRef)} 时涨停(${f2(dodge.nextLimitUp)}) " +
                if (dodge.tomorrowWall) "仍触10日线(${f2(dodge.tenDayTriggerTomorrow)})"
                else "不触10日线(${f2(dodge.tenDayTriggerTomorrow)})"
        } else {
            "${nextLabel}：涨停(${f2(dodge.nextLimitUp)}) " +
                if (dodge.tomorrowWall) "仍触10日线(${f2(dodge.tenDayTriggerTomorrow)})·继续压顶"
                else "不触10日线(${f2(dodge.tenDayTriggerTomorrow)})·10日开窗"
        }
        card.addView(divider(context, top = 10, bottom = 7))
        card.addView(
            TextView(context).apply {
                this.text = text
                setTextColor(AppTheme.current.muted)
                textSize = 11f
                fontFeatureSettings = "tnum"
                setLineSpacing(0f, 1.3f)
            },
        )
    }

    private fun conditionChip(context: Context, label: String, passed: Boolean?): View {
        val p = AppTheme.current
        val fg = when (passed) {
            true -> p.safe
            false -> p.danger
            null -> p.secondary
        }
        val bg = when (passed) {
            true -> AppTheme.alpha(p.safe, if (p.dark) 0x20 else 0x10)
            false -> AppTheme.alpha(p.danger, if (p.dark) 0x24 else 0x12)
            null -> AppTheme.blend(p.surface, p.raised, 0.78f)
        }
        val icon = when (passed) {
            true -> "✓"
            false -> "✕"
            null -> "•"
        }
        return TextView(context).apply {
            text = "$icon $label"
            setTextColor(fg)
            textSize = 11f
            typeface = tabularMedium
            fontFeatureSettings = "tnum"
            setSingleLine(true)
            setAutoSizeTextTypeUniformWithConfiguration(9, 11, 1, TypedValue.COMPLEX_UNIT_SP)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 10), dp(context, 7), dp(context, 10), dp(context, 7))
            background = GradientDrawable().apply {
                setColor(bg)
                cornerRadius = dp(context, 11).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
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
        weight: Float = 1f,
        valueSize: Float = 17f,
        minValueSize: Int = 12,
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
                    textSize = valueSize
                    typeface = tabularBold
                    fontFeatureSettings = "tnum"
                    setSingleLine(true)
                    setAutoSizeTextTypeUniformWithConfiguration(minValueSize, valueSize.toInt(), 1, TypedValue.COMPLEX_UNIT_SP)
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
            layoutParams = LinearLayout.LayoutParams(0, -2, weight)
        }
    }

    private fun metric(
        context: Context,
        label: String,
        value: String,
        valueColor: Int,
        valueSize: Float = 15f,
        pct: String? = null,
        weight: Float = 1f,
        minValueSize: Int = 11,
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
                    setAutoSizeTextTypeUniformWithConfiguration(minValueSize, valueSize.toInt(), 1, TypedValue.COMPLEX_UNIT_SP)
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
            layoutParams = LinearLayout.LayoutParams(0, -2, weight)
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
        val len = text.length
        var i = 0
        while (i < len) {
            if (text[i] in '0'..'9') {
                val start = i
                while (i < len && text[i] in '0'..'9') i++
                val matchEnd = when {
                    i < len && text[i] == '天' -> i + 1
                    i + 3 <= len && text[i] == '个' && text[i + 1] == '满' && text[i + 2] == '板' -> i + 3
                    else -> -1
                }
                if (matchEnd > start) {
                    spanned.setSpan(StyleSpan(Typeface.BOLD), start, matchEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    spanned.setSpan(ForegroundColorSpan(color), start, matchEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = matchEnd
                }
            } else {
                i++
            }
        }
        return spanned
    }

    private fun prettyDate(ymd: String): String =
        if (ymd.length == 8) "${ymd.substring(0, 4)}-${ymd.substring(4, 6)}-${ymd.substring(6, 8)}" else ymd

    private fun shortMd(ymd: String): String =
        if (ymd.length == 8) "${ymd.substring(4, 6)}-${ymd.substring(6, 8)}" else ymd

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun f0(value: Double): String = FastNumberFormat.f0HalfUp(value)
    private fun f1(value: Double): String = FastNumberFormat.f1HalfUp(value)
    private fun f2(value: Double): String = FastNumberFormat.f2HalfUp(value)
    private fun f3Trim(value: Double): String = FastNumberFormat.f3TrimHalfUp(value)
    private fun signed2(value: Double): String = FastNumberFormat.signed2HalfUp(value)
}
