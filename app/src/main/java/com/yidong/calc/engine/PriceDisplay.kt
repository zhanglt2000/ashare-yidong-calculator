package com.yidong.calc.engine

/** Display percentages use the same cent-rounded price the user sees. */
object PriceDisplay {
    fun percent(price: Double, previousClose: Double?): String {
        if (!price.isFinite() || previousClose == null || !previousClose.isFinite() || previousClose <= 0.0) return "—"
        val shownPrice = FastNumberFormat.round2HalfUp(price)
        val pct = (shownPrice / previousClose - 1.0) * 100.0
        if (!pct.isFinite()) return "—"
        val normalized = if (kotlin.math.abs(pct) < 0.005) 0.0 else pct
        return FastNumberFormat.signed2HalfUp(normalized) + "%"
    }

    fun label(price: Double, previousClose: Double?): String =
        buildString(28) {
            appendLabel(this, price, previousClose)
        }

    internal fun appendPercent(sb: StringBuilder, price: Double, previousClose: Double?) {
        if (!price.isFinite() || previousClose == null || !previousClose.isFinite() || previousClose <= 0.0) {
            sb.append('—')
            return
        }
        val shownPrice = FastNumberFormat.round2HalfUp(price)
        val pct = (shownPrice / previousClose - 1.0) * 100.0
        if (!pct.isFinite()) {
            sb.append('—')
            return
        }
        val normalized = if (kotlin.math.abs(pct) < 0.005) 0.0 else pct
        FastNumberFormat.appendHalfUp(sb, normalized, 2, signed = true)
        sb.append('%')
    }

    internal fun appendLabel(sb: StringBuilder, price: Double, previousClose: Double?) {
        FastNumberFormat.appendHalfUp(sb, price, 2, signed = false)
        sb.append("（较昨收 ")
        appendPercent(sb, price, previousClose)
        sb.append('）')
    }
}
