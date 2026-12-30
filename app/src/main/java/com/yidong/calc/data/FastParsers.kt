package com.yidong.calc.data

/**
 * Zero-allocation ASCII double parser & lightweight JSON scanning utilities
 * shared by the market-data parsers.
 */
internal object FastParsers {
    private val POW10 = doubleArrayOf(
        1.0,
        1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8,
        1e9, 1e10, 1e11, 1e12, 1e13, 1e14, 1e15
    )

    /**
     * Parses a decimal number from `src[start..end)` without allocating a substring.
     * Exact bit-for-bit IEEE-754 parity with [String.toDouble] for all standard decimals
     * up to 15 significant digits; delegates larger or exponent forms to [String.toDoubleOrNull].
     * Returns [Double.NaN] on empty or malformed input.
     */
    fun parseDoubleSlice(src: String, startInclusive: Int, endExclusive: Int): Double {
        var s = startInclusive
        var e = endExclusive
        while (s < e && src[s] <= ' ') s++
        while (e > s && src[e - 1] <= ' ') e--
        if (s >= e) return Double.NaN

        var i = s
        var negative = false
        val first = src[i]
        if (first == '-') {
            negative = true
            i++
        } else if (first == '+') {
            i++
        }
        if (i >= e) return Double.NaN

        var mantissa = 0L
        var sigDigits = 0
        var fracDigits = 0
        var seenDot = false
        var seenDigit = false

        while (i < e) {
            val c = src[i]
            if (c in '0'..'9') {
                seenDigit = true
                val d = (c.code - '0'.code).toLong()
                if (mantissa != 0L || d != 0L) {
                    sigDigits++
                    if (sigDigits > 15) {
                        return src.substring(s, e).toDoubleOrNull() ?: Double.NaN
                    }
                    mantissa = mantissa * 10L + d
                }
                if (seenDot) {
                    fracDigits++
                    if (fracDigits > 15) {
                        return src.substring(s, e).toDoubleOrNull() ?: Double.NaN
                    }
                }
            } else if (c == '.' && !seenDot) {
                seenDot = true
            } else if (c == 'e' || c == 'E') {
                return src.substring(s, e).toDoubleOrNull() ?: Double.NaN
            } else {
                return Double.NaN
            }
            i++
        }

        if (!seenDigit) return Double.NaN
        val value = if (fracDigits == 0) {
            mantissa.toDouble()
        } else {
            mantissa.toDouble() / POW10[fracDigits]
        }
        return if (negative) -value else value
    }

    /** Matches JSON integer/decimal zero scalars (`0`, `0.0`, `00`, `0e0`) with an O(1) fast path for `"0"`. */
    fun isZeroScalar(raw: String?): Boolean {
        if (raw == null) return false
        if (raw == "0") return true
        val parsed = parseDoubleSlice(raw, 0, raw.length)
        return parsed.isFinite() && parsed == 0.0
    }

    /** Minimal strict JSON cursor for streaming market-data payloads without DOM allocation. */
    class JsonCursor(val src: String) {
        val len = src.length
        var pos = 0

        fun skipWs() {
            while (pos < len) {
                val c = src[pos]
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++ else break
            }
        }

        fun peek(): Char =
            if (pos < len) src[pos] else throw IllegalArgumentException("unexpected EOF")

        fun expect(ch: Char) {
            if (pos >= len || src[pos] != ch) {
                throw IllegalArgumentException("expected '$ch' at $pos")
            }
            pos++
        }

        /** Reads a JSON string, returning its unescaped content. */
        fun readString(): String {
            expect('"')
            val s = pos
            var hasEscape = false
            while (pos < len) {
                val c = src[pos]
                if (c == '"') break
                if (c == '\\') {
                    hasEscape = true
                    pos += 2
                    continue
                }
                if (c < ' ') throw IllegalArgumentException("unescaped control char at $pos")
                pos++
            }
            if (pos >= len) throw IllegalArgumentException("unterminated string")
            val e = pos
            pos++
            return if (!hasEscape) src.substring(s, e) else unescape(s, e)
        }

        /**
         * Reads a simple JSON string without allocating when there are no escapes.
         * Writes bounds `[outBounds[0], outBounds[1])` and returns null if unescaped,
         * or returns the unescaped String when escapes were present.
         */
        fun readStringSlice(outBounds: IntArray): String? {
            expect('"')
            val s = pos
            var hasEscape = false
            while (pos < len) {
                val c = src[pos]
                if (c == '"') break
                if (c == '\\') {
                    hasEscape = true
                    pos += 2
                    continue
                }
                if (c < ' ') throw IllegalArgumentException("unescaped control char at $pos")
                pos++
            }
            if (pos >= len) throw IllegalArgumentException("unterminated string")
            val e = pos
            pos++
            outBounds[0] = s
            outBounds[1] = e
            return if (hasEscape) unescape(s, e) else null
        }

        /** Reads either a quoted string or raw JSON primitive scalar as a String (returns null for JSON null). */
        fun readScalarAsStringOrNull(): String? {
            skipWs()
            return when (peek()) {
                '"' -> readString()
                'n' -> {
                    readNull()
                    null
                }
                '{', '[' -> {
                    skipValue()
                    null
                }
                else -> {
                    val s = pos
                    skipPrimitive()
                    src.substring(s, pos)
                }
            }
        }

        /** Reads a JSON string or number as a Double without intermediate substring allocation. */
        fun readDoubleOrNaN(): Double {
            skipWs()
            val c = peek()
            return if (c == '"') {
                pos++
                val s = pos
                var hasEscape = false
                while (pos < len) {
                    val ch = src[pos]
                    if (ch == '"') break
                    if (ch == '\\') {
                        hasEscape = true
                        pos += 2
                        continue
                    }
                    pos++
                }
                if (pos >= len) throw IllegalArgumentException("unterminated string")
                val e = pos
                pos++
                if (!hasEscape) {
                    parseDoubleSlice(src, s, e)
                } else {
                    unescape(s, e).trim().toDoubleOrNull() ?: Double.NaN
                }
            } else if (c == 'n') {
                readNull()
                Double.NaN
            } else if (c == '{' || c == '[') {
                skipValue()
                Double.NaN
            } else {
                val s = pos
                skipPrimitive()
                parseDoubleSlice(src, s, pos)
            }
        }

        fun readNull() {
            if (pos + 4 <= len && src.regionMatches(pos, "null", 0, 4)) {
                pos += 4
            } else {
                throw IllegalArgumentException("expected null at $pos")
            }
        }

        fun skipPrimitive() {
            val s = pos
            while (pos < len) {
                val c = src[pos]
                if (c == ',' || c == ']' || c == '}' || c == ' ' || c == '\t' || c == '\n' || c == '\r') break
                pos++
            }
            if (pos == s) throw IllegalArgumentException("expected value at $pos")
        }

        fun skipValue() {
            skipWs()
            when (peek()) {
                '"' -> {
                    pos++
                    while (pos < len) {
                        val c = src[pos++]
                        if (c == '"') return
                        if (c == '\\') {
                            if (pos >= len) throw IllegalArgumentException("unterminated escape")
                            pos++
                        }
                    }
                    throw IllegalArgumentException("unterminated string")
                }
                '{' -> {
                    pos++
                    skipWs()
                    if (peek() == '}') { pos++; return }
                    while (true) {
                        skipWs()
                        if (peek() != '"') throw IllegalArgumentException("expected key at $pos")
                        skipValue() // key string
                        skipWs()
                        expect(':')
                        skipValue()
                        skipWs()
                        when (peek()) {
                            ',' -> pos++
                            '}' -> { pos++; return }
                            else -> throw IllegalArgumentException("bad object at $pos")
                        }
                    }
                }
                '[' -> {
                    pos++
                    skipWs()
                    if (peek() == ']') { pos++; return }
                    while (true) {
                        skipValue()
                        skipWs()
                        when (peek()) {
                            ',' -> pos++
                            ']' -> { pos++; return }
                            else -> throw IllegalArgumentException("bad array at $pos")
                        }
                    }
                }
                't' -> {
                    if (pos + 4 <= len && src.regionMatches(pos, "true", 0, 4)) pos += 4
                    else throw IllegalArgumentException("bad literal at $pos")
                }
                'f' -> {
                    if (pos + 5 <= len && src.regionMatches(pos, "false", 0, 5)) pos += 5
                    else throw IllegalArgumentException("bad literal at $pos")
                }
                'n' -> readNull()
                else -> {
                    val s = pos
                    if (pos < len && src[pos] == '-') pos++
                    val ds = pos
                    while (pos < len && src[pos] in '0'..'9') pos++
                    if (pos == ds) throw IllegalArgumentException("expected number at $s")
                    if (pos < len && src[pos] == '.') {
                        pos++
                        val fs = pos
                        while (pos < len && src[pos] in '0'..'9') pos++
                        if (pos == fs) throw IllegalArgumentException("expected fraction at $pos")
                    }
                    if (pos < len && (src[pos] == 'e' || src[pos] == 'E')) {
                        pos++
                        if (pos < len && (src[pos] == '+' || src[pos] == '-')) pos++
                        val es = pos
                        while (pos < len && src[pos] in '0'..'9') pos++
                        if (pos == es) throw IllegalArgumentException("expected exponent at $pos")
                    }
                }
            }
        }

        private fun unescape(start: Int, end: Int): String {
            val sb = StringBuilder(end - start)
            var i = start
            while (i < end) {
                val c = src[i++]
                if (c != '\\') {
                    sb.append(c)
                } else {
                    if (i >= end) throw IllegalArgumentException("bad escape")
                    when (val esc = src[i++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (i + 4 > end) throw IllegalArgumentException("bad unicode escape")
                            sb.append(src.substring(i, i + 4).toInt(16).toChar())
                            i += 4
                        }
                        else -> throw IllegalArgumentException("invalid escape \\$esc")
                    }
                }
            }
            return sb.toString()
        }
    }
}
