package com.zhanglt2000.yidong.engine

import java.util.Locale

/** Display percentages use the same cent-rounded price the user sees. */
object PriceDisplay {
    fun percent(price: Double, previousClose: Double?): String {
        if (!price.isFinite() || previousClose == null || !previousClose.isFinite() || previousClose <= 0.0) return "—"
        val shownPrice = String.format(Locale.US, "%.2f", price).toDouble()
        val pct = (shownPrice / previousClose - 1.0) * 100.0
        if (!pct.isFinite()) return "—"
        return String.format(Locale.US, "%+.2f%%", if (kotlin.math.abs(pct) < 0.005) 0.0 else pct)
    }

    fun label(price: Double, previousClose: Double?): String =
        String.format(Locale.US, "%.2f", price) + "（较昨收 ${percent(price, previousClose)}）"
}
