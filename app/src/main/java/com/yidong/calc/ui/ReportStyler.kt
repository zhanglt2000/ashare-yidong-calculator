package com.yidong.calc.ui

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan

/**
 * 对 [com.yidong.calc.engine.YidongReportFormatter] 输出的纯文本做显示层着色，
 * 不改动报告内容本身：分隔线压暗、标题与关键价位突出、触发/安全语义上色。
 */
object ReportStyler {

    private val PRICE_LINE_KEYWORDS = arrayOf("触线", "安全", "价格:", "涨停:", "挂价", "✅余")

    fun style(context: Context, text: CharSequence): CharSequence {
        val primary = AppTheme.color(context, com.yidong.calc.R.color.yidong_text_primary)
        val secondary = AppTheme.color(context, com.yidong.calc.R.color.yidong_text_secondary)
        val muted = AppTheme.color(context, com.yidong.calc.R.color.yidong_text_muted)
        val accent = AppTheme.color(context, com.yidong.calc.R.color.yidong_accent_soft)
        val danger = AppTheme.color(context, com.yidong.calc.R.color.yidong_danger)
        val safe = AppTheme.color(context, com.yidong.calc.R.color.yidong_safe)
        val warn = AppTheme.color(context, com.yidong.calc.R.color.yidong_warn)

        val spanned = SpannableString(text)
        val len = text.length
        var start = 0
        while (start <= len) {
            var end = start
            while (end < len && text[end] != '\n') end++

            var ts = start
            while (ts < end && text[ts] <= ' ') ts++
            var te = end
            while (te > ts && text[te - 1] <= ' ') te--
            val tLen = te - ts

            if (tLen > 0) {
                val lineColor: Int? = when {
                    tLen >= 8 && isRuleSeparator(text, ts, te) -> muted
                    startsWith(text, ts, te, "异动计算器 ·") -> {
                        spanned.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        spanned.setSpan(RelativeSizeSpan(1.15f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        accent
                    }
                    startsWith(text, ts, te, "🎯") || startsWith(text, ts, te, "🔄") -> {
                        spanned.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        spanned.setSpan(RelativeSizeSpan(1.08f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        warn
                    }
                    startsWith(text, ts, te, "🚨") -> {
                        spanned.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        danger
                    }
                    startsWith(text, ts, te, "🔴") -> {
                        spanned.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        spanned.setSpan(RelativeSizeSpan(1.12f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        danger
                    }
                    startsWith(text, ts, te, "🟢") -> {
                        spanned.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        spanned.setSpan(RelativeSizeSpan(1.12f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        safe
                    }
                    startsWith(text, ts, te, "🔵") -> {
                        spanned.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        spanned.setSpan(RelativeSizeSpan(1.12f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        accent
                    }
                    startsWith(text, ts, te, "✅余") -> safe
                    startsWith(text, ts, te, "📤") || startsWith(text, ts, te, "📥") -> {
                        spanned.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        accent
                    }
                    startsWith(text, ts, te, "🔎") || text[ts] == '└' -> muted
                    startsWith(text, ts, te, "基准指数") ||
                        startsWith(text, ts, te, "机制:") ||
                        startsWith(text, ts, te, "规则:") -> secondary
                    else -> null
                }
                if (lineColor != null) {
                    spanned.setSpan(ForegroundColorSpan(lineColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }

                if (containsAnyKeyword(text, start, end)) {
                    highlightPrices(spanned, text, start, end, if (lineColor == null) primary else 0)
                }
            }

            if (end >= len) break
            start = end + 1
        }
        return spanned
    }

    private fun isRuleSeparator(text: CharSequence, start: Int, end: Int): Boolean {
        for (i in start until end) {
            val c = text[i]
            if (c != '=' && c != '─') return false
        }
        return true
    }

    private fun startsWith(text: CharSequence, start: Int, end: Int, prefix: String): Boolean {
        val pLen = prefix.length
        if (end - start < pLen) return false
        for (i in 0 until pLen) {
            if (text[start + i] != prefix[i]) return false
        }
        return true
    }

    private fun containsAnyKeyword(text: CharSequence, start: Int, end: Int): Boolean {
        for (kw in PRICE_LINE_KEYWORDS) {
            if (indexOf(text, start, end, kw) >= 0) return true
        }
        return false
    }

    private fun indexOf(text: CharSequence, start: Int, end: Int, needle: String): Int {
        val nLen = needle.length
        val limit = end - nLen
        val first = needle[0]
        var i = start
        while (i <= limit) {
            if (text[i] == first) {
                var matched = true
                for (j in 1 until nLen) {
                    if (text[i + j] != needle[j]) {
                        matched = false
                        break
                    }
                }
                if (matched) return i
            }
            i++
        }
        return -1
    }

    /** Zero-regex scanner matching `\d+\.\d{2,4}` inside `[start, end)`. */
    private fun highlightPrices(
        spanned: SpannableString,
        text: CharSequence,
        start: Int,
        end: Int,
        highlightColor: Int,
    ) {
        var i = start
        while (i < end) {
            if (text[i] in '0'..'9') {
                val numStart = i
                while (i < end && text[i] in '0'..'9') i++
                if (i < end && text[i] == '.') {
                    val fracStart = i + 1
                    var j = fracStart
                    val maxFracEnd = minOf(end, fracStart + 4)
                    while (j < maxFracEnd && text[j] in '0'..'9') j++
                    val fracLen = j - fracStart
                    if (fracLen >= 2) {
                        spanned.setSpan(StyleSpan(Typeface.BOLD), numStart, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        spanned.setSpan(RelativeSizeSpan(1.12f), numStart, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        if (highlightColor != 0) {
                            spanned.setSpan(ForegroundColorSpan(highlightColor), numStart, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        i = j
                        continue
                    }
                }
            } else {
                i++
            }
        }
    }
}
