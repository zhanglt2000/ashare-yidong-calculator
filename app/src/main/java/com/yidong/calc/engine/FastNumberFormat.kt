package com.yidong.calc.engine

import java.util.Locale
import kotlin.math.abs

/**
 * Zero-Formatter fixed-point decimal formatter matching `String.format(Locale.US, ...)`.
 *
 * Supports both Python half-even rounding (`pythonRound`) and Java `String.format`
 * half-up rounding, falling back to `String.format` on non-finite values, huge magnitudes,
 * or exact half-integer ULP boundaries so output stays 100% character-for-character identical.
 */
internal object FastNumberFormat {
    private val POW10_DOUBLE = doubleArrayOf(1.0, 10.0, 100.0, 1_000.0, 10_000.0)
    private val POW10_LONG = longArrayOf(1L, 10L, 100L, 1_000L, 10_000L)

    fun f0Python(value: Double): String = formatPython(value, 0, signed = false)
    fun f1Python(value: Double): String = formatPython(value, 1, signed = false)
    fun f2Python(value: Double): String = formatPython(value, 2, signed = false)
    fun f4Python(value: Double): String = formatPython(value, 4, signed = false)
    fun signed1Python(value: Double): String = formatPython(value, 1, signed = true)
    fun signed2Python(value: Double): String = formatPython(value, 2, signed = true)

    fun f0HalfUp(value: Double): String = formatHalfUp(value, 0, signed = false)
    fun f1HalfUp(value: Double): String = formatHalfUp(value, 1, signed = false)
    fun f2HalfUp(value: Double): String = formatHalfUp(value, 2, signed = false)
    fun signed2HalfUp(value: Double): String = formatHalfUp(value, 2, signed = true)

    fun f3TrimHalfUp(value: Double): String {
        val raw = formatHalfUp(value, 3, signed = false)
        return if (raw.endsWith('0')) raw.substring(0, raw.length - 1) else raw
    }

    fun formatPython(value: Double, decimals: Int, signed: Boolean): String {
        if (!value.isFinite()) {
            val fmt = if (signed) "%+.${decimals}f" else "%.${decimals}f"
            return String.format(Locale.US, fmt, YidongConventions.pythonRound(value, decimals))
        }
        val negative = value < 0.0 ||
            (value == 0.0 && java.lang.Double.doubleToRawLongBits(value) < 0L)
        val absVal = abs(value)
        val scaled = YidongConventions.pythonRoundScaledLong(absVal, decimals)
        if (scaled >= 0L) {
            return formatScaled(scaled, decimals, negative, signed)
        }
        val fmt = if (signed) "%+.${decimals}f" else "%.${decimals}f"
        return String.format(Locale.US, fmt, YidongConventions.pythonRound(value, decimals))
    }

    fun formatHalfUp(value: Double, decimals: Int, signed: Boolean): String {
        if (!value.isFinite() || abs(value) >= 1e11) {
            val fmt = if (signed) "%+.${decimals}f" else "%.${decimals}f"
            return String.format(Locale.US, fmt, value)
        }
        val negative = value < 0.0 ||
            (value == 0.0 && java.lang.Double.doubleToRawLongBits(value) < 0L)
        val absVal = abs(value)
        val scaledDouble = absVal * POW10_DOUBLE[decimals]
        val floored = kotlin.math.floor(scaledDouble)
        val frac = scaledDouble - floored
        val margin = 4.0 * Math.ulp(scaledDouble) + 1e-12
        if (abs(frac - 0.5) <= margin) {
            val fmt = if (signed) "%+.${decimals}f" else "%.${decimals}f"
            return String.format(Locale.US, fmt, value)
        }
        val scaled = if (frac > 0.5) floored.toLong() + 1L else floored.toLong()
        return formatScaled(scaled, decimals, negative, signed)
    }

    fun appendPython(sb: StringBuilder, value: Double, decimals: Int, signed: Boolean) {
        if (!value.isFinite()) {
            val fmt = if (signed) "%+.${decimals}f" else "%.${decimals}f"
            sb.append(String.format(Locale.US, fmt, YidongConventions.pythonRound(value, decimals)))
            return
        }
        val negative = value < 0.0 ||
            (value == 0.0 && java.lang.Double.doubleToRawLongBits(value) < 0L)
        val absVal = abs(value)
        val scaled = YidongConventions.pythonRoundScaledLong(absVal, decimals)
        if (scaled >= 0L) {
            appendScaled(sb, scaled, decimals, negative, signed)
            return
        }
        val fmt = if (signed) "%+.${decimals}f" else "%.${decimals}f"
        sb.append(String.format(Locale.US, fmt, YidongConventions.pythonRound(value, decimals)))
    }

    fun appendHalfUp(sb: StringBuilder, value: Double, decimals: Int, signed: Boolean) {
        if (!value.isFinite() || abs(value) >= 1e11) {
            val fmt = if (signed) "%+.${decimals}f" else "%.${decimals}f"
            sb.append(String.format(Locale.US, fmt, value))
            return
        }
        val negative = value < 0.0 ||
            (value == 0.0 && java.lang.Double.doubleToRawLongBits(value) < 0L)
        val absVal = abs(value)
        val scaledDouble = absVal * POW10_DOUBLE[decimals]
        val floored = kotlin.math.floor(scaledDouble)
        val frac = scaledDouble - floored
        val margin = 4.0 * Math.ulp(scaledDouble) + 1e-12
        if (abs(frac - 0.5) <= margin) {
            val fmt = if (signed) "%+.${decimals}f" else "%.${decimals}f"
            sb.append(String.format(Locale.US, fmt, value))
            return
        }
        val scaled = if (frac > 0.5) floored.toLong() + 1L else floored.toLong()
        appendScaled(sb, scaled, decimals, negative, signed)
    }

    /** Rounds [value] to 2 decimal places using String.format HALF_UP semantics. */
    fun round2HalfUp(value: Double): Double {
        if (!value.isFinite() || abs(value) >= 1e11) {
            return String.format(Locale.US, "%.2f", value).toDouble()
        }
        val negative = value < 0.0
        val absVal = if (negative) -value else value
        val scaled = absVal * 100.0
        val floored = kotlin.math.floor(scaled)
        val frac = scaled - floored
        val margin = 4.0 * Math.ulp(scaled) + 1e-12
        if (abs(frac - 0.5) <= margin) {
            return String.format(Locale.US, "%.2f", value).toDouble()
        }
        val cents = if (frac > 0.5) floored + 1.0 else floored
        val res = cents / 100.0
        return if (negative) -res else res
    }

    private fun formatScaled(scaled: Long, decimals: Int, negative: Boolean, signed: Boolean): String {
        val buf = CharArray(24)
        var pos = buf.size
        var n = scaled
        if (decimals > 0) {
            for (i in 0 until decimals) {
                buf[--pos] = ('0'.code + (n % 10L).toInt()).toChar()
                n /= 10L
            }
            buf[--pos] = '.'
        }
        if (n == 0L) {
            buf[--pos] = '0'
        } else {
            while (n > 0L) {
                buf[--pos] = ('0'.code + (n % 10L).toInt()).toChar()
                n /= 10L
            }
        }
        if (negative) {
            buf[--pos] = '-'
        } else if (signed) {
            buf[--pos] = '+'
        }
        return String(buf, pos, buf.size - pos)
    }

    private fun appendScaled(sb: StringBuilder, scaled: Long, decimals: Int, negative: Boolean, signed: Boolean) {
        if (negative) {
            sb.append('-')
        } else if (signed) {
            sb.append('+')
        }
        val divisor = POW10_LONG[decimals]
        val intPart = scaled / divisor
        sb.append(intPart)
        if (decimals > 0) {
            sb.append('.')
            val fracPart = (scaled - intPart * divisor).toInt()
            when (decimals) {
                1 -> sb.append(('0'.code + fracPart).toChar())
                2 -> {
                    sb.append(('0'.code + fracPart / 10).toChar())
                    sb.append(('0'.code + fracPart % 10).toChar())
                }
                3 -> {
                    sb.append(('0'.code + fracPart / 100).toChar())
                    sb.append(('0'.code + (fracPart / 10) % 10).toChar())
                    sb.append(('0'.code + fracPart % 10).toChar())
                }
                4 -> {
                    sb.append(('0'.code + fracPart / 1000).toChar())
                    sb.append(('0'.code + (fracPart / 100) % 10).toChar())
                    sb.append(('0'.code + (fracPart / 10) % 10).toChar())
                    sb.append(('0'.code + fracPart % 10).toChar())
                }
            }
        }
    }
}
