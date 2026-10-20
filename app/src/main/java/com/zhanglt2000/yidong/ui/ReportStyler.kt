package com.zhanglt2000.yidong.ui

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan

/**
 * 对 [com.zhanglt2000.yidong.engine.YidongReportFormatter] 输出的纯文本做显示层着色，
 * 不改动报告内容本身：分隔线压暗、标题与关键价位突出、触发/安全语义上色。
 */
object ReportStyler {

    private val PRICE_PATTERN = Regex("""\d+\.\d{2,4}""")
    private val PRICE_LINE_KEYWORDS = listOf("触线", "安全", "价格:", "涨停:", "挂价", "✅余")

    fun style(context: Context, text: CharSequence): CharSequence {
        val primary = AppTheme.color(context, com.zhanglt2000.yidong.R.color.yidong_text_primary)
        val secondary = AppTheme.color(context, com.zhanglt2000.yidong.R.color.yidong_text_secondary)
        val muted = AppTheme.color(context, com.zhanglt2000.yidong.R.color.yidong_text_muted)
        val accent = AppTheme.color(context, com.zhanglt2000.yidong.R.color.yidong_accent_soft)
        val danger = AppTheme.color(context, com.zhanglt2000.yidong.R.color.yidong_danger)
        val safe = AppTheme.color(context, com.zhanglt2000.yidong.R.color.yidong_safe)
        val warn = AppTheme.color(context, com.zhanglt2000.yidong.R.color.yidong_warn)

        val spanned = SpannableString(text)
        var offset = 0
        for (line in text.split('\n')) {
            val start = offset
            val end = offset + line.length
            offset = end + 1
            if (line.isBlank()) continue
            val trimmed = line.trim()

            // 整行级着色
            val lineColor: Int? = when {
                trimmed.length >= 8 && trimmed.all { it == '=' || it == '─' } -> muted
                trimmed.startsWith("异动计算器 ·") -> {
                    spanned.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    spanned.setSpan(RelativeSizeSpan(1.15f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    accent
                }
                trimmed.startsWith("🎯") -> {
                    spanned.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    spanned.setSpan(RelativeSizeSpan(1.08f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    warn
                }
                trimmed.startsWith("🚨") -> {
                    spanned.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    danger
                }
                trimmed.startsWith("🔴") || trimmed.startsWith("🟢") || trimmed.startsWith("🔵") -> {
                    spanned.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    spanned.setSpan(RelativeSizeSpan(1.12f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    when {
                        trimmed.startsWith("🔴") -> danger
                        trimmed.startsWith("🟢") -> safe
                        else -> accent
                    }
                }
                trimmed.startsWith("✅余") -> safe
                trimmed.startsWith("📤") || trimmed.startsWith("📥") -> {
                    spanned.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    accent
                }
                trimmed.startsWith("🔎") || trimmed.startsWith("└") -> muted
                trimmed.startsWith("基准指数") || trimmed.startsWith("机制:") || trimmed.startsWith("规则:") -> secondary
                else -> null
            }
            if (lineColor != null) {
                spanned.setSpan(ForegroundColorSpan(lineColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }

            // 关键价格数字加粗放大；无整行着色的行再补一道亮色
            if (PRICE_LINE_KEYWORDS.any { it in line }) {
                for (match in PRICE_PATTERN.findAll(line)) {
                    val s = start + match.range.first
                    val e = start + match.range.last + 1
                    spanned.setSpan(StyleSpan(Typeface.BOLD), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    spanned.setSpan(RelativeSizeSpan(1.12f), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (lineColor == null) {
                        spanned.setSpan(ForegroundColorSpan(primary), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            }
        }
        return spanned
    }
}
