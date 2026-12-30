package com.yidong.calc.data

enum class MarketBoard(val suffix: String, val providerPrefix: String) {
    SH("SH", "sh"),
    SZ("SZ", "sz"),
    BJ("BJ", "bj")
}

/** Code and date normalization shared by all adapters. */
object MarketSymbols {
    private val indexAliases = mapOf(
        "上证A股" to "000002.SH",
        "沪A" to "000002.SH",
        "深证A指" to "399107.SZ",
        "深A" to "399107.SZ",
        "上证指数" to "000001.SH",
        "上证" to "000001.SH",
        "创业板指" to "399006.SZ",
        "创业板" to "399006.SZ",
        "创业板综" to "399102.SZ",
        "创业板综指" to "399102.SZ",
        "科创板综" to "000698.SH",
        "科创板综指" to "000698.SH",
        "北证50" to "899050.BJ",
        "沪深300" to "000300.SH",
        "上证50" to "000016.SH"
    )

    fun canonicalCode(raw: String): String {
        // Ultra-fast path: already canonical "DDDDDD.SH" / "DDDDDD.SZ" / "DDDDDD.BJ"
        if (raw.length == 9 && raw[6] == '.' && isSixDigits(raw, 0)) {
            val s7 = raw[7]
            val s8 = raw[8]
            if ((s7 == 'S' && (s8 == 'H' || s8 == 'Z')) || (s7 == 'B' && s8 == 'J')) {
                return raw
            }
        }
        val compact = compactAsciiUpper(raw)
            ?: throw IllegalArgumentException("unsupported market code: $raw")
        val len = compact.length
        if (len == 6 && isSixDigits(compact, 0)) {
            return compact + "." + inferBoard(compact).suffix
        }
        if (len == 8) {
            // Prefix form: SH600664
            if (isBoardPair(compact, 0) && isSixDigits(compact, 2)) {
                return compact.substring(2, 8) + "." + compact.substring(0, 2)
            }
            // Undotted suffix form: 600664SH
            if (isSixDigits(compact, 0) && isBoardPair(compact, 6)) {
                return compact.substring(0, 6) + "." + compact.substring(6, 8)
            }
        }
        if (len == 9 && compact[6] == '.' && isSixDigits(compact, 0) && isBoardPair(compact, 7)) {
            return compact
        }
        throw IllegalArgumentException("unsupported market code: $raw")
    }

    /**
     * Index inference equivalent to the Python core's _idx(): plain 000xxx
     * indices are Shanghai, while plain 399xxx indices are Shenzhen.
     * Callers should still pass an explicit suffix whenever the code is
     * ambiguous outside the known index catalog.
     */
    fun canonicalIndexCode(raw: String): String {
        val trimmed = raw.trim()
        indexAliases[trimmed]?.let { return it }
        val compact = compactAsciiUpper(trimmed)
            ?: return canonicalCode(raw)
        if (compact.length == 6 && isSixDigits(compact, 0)) {
            val board = when {
                compact[0] == '8' || (compact[0] == '9' && compact[1] == '2') -> MarketBoard.BJ
                compact[0] == '0' && compact[1] == '0' && compact[2] == '0' -> MarketBoard.SH
                else -> MarketBoard.SZ
            }
            return compact + "." + board.suffix
        }
        return canonicalCode(raw)
    }

    fun board(raw: String): MarketBoard {
        val canonical = canonicalCode(raw)
        return when (canonical[7]) {
            'S' -> if (canonical[8] == 'H') MarketBoard.SH else MarketBoard.SZ
            'B' -> MarketBoard.BJ
            else -> error("unsupported market suffix: $canonical")
        }
    }

    fun toTencentSymbol(raw: String): String {
        val canonical = canonicalCode(raw)
        val chars = CharArray(8)
        when (canonical[7]) {
            'S' -> {
                chars[0] = 's'
                chars[1] = if (canonical[8] == 'H') 'h' else 'z'
            }
            'B' -> {
                chars[0] = 'b'
                chars[1] = 'j'
            }
            else -> error("unsupported market suffix: $canonical")
        }
        for (i in 0 until 6) chars[i + 2] = canonical[i]
        return String(chars)
    }

    fun toSinaSymbol(raw: String): String = toTencentSymbol(raw)

    fun canonicalFromProviderSymbol(raw: String): String {
        var s = 0
        var e = raw.length
        while (s < e && raw[s] <= ' ') s++
        while (e > s && raw[e - 1] <= ' ') e--
        if (e - s == 8 && isSixDigits(raw, s + 2)) {
            val c0 = asciiUpper(raw[s])
            val c1 = asciiUpper(raw[s + 1])
            if ((c0 == 'S' && (c1 == 'H' || c1 == 'Z')) || (c0 == 'B' && c1 == 'J')) {
                val out = CharArray(9)
                for (i in 0 until 6) out[i] = raw[s + 2 + i]
                out[6] = '.'
                out[7] = c0
                out[8] = c1
                return String(out)
            }
        }
        throw IllegalArgumentException("unsupported provider symbol: $raw")
    }

    private fun inferBoard(code: String): MarketBoard {
        val c0 = code[0]
        return when {
            c0 == '8' || (c0 == '9' && code[1] == '2') -> MarketBoard.BJ
            c0 == '6' -> MarketBoard.SH
            else -> MarketBoard.SZ
        }
    }

    private fun isSixDigits(s: String, offset: Int): Boolean {
        if (offset + 6 > s.length) return false
        for (i in 0 until 6) {
            val c = s[offset + i]
            if (c < '0' || c > '9') return false
        }
        return true
    }

    private fun isBoardPair(s: String, offset: Int): Boolean {
        val c0 = s[offset]
        val c1 = s[offset + 1]
        return (c0 == 'S' && (c1 == 'H' || c1 == 'Z')) || (c0 == 'B' && c1 == 'J')
    }

    private fun asciiUpper(c: Char): Char =
        if (c in 'a'..'z') (c.code - 32).toChar() else c

    /** Trims, removes spaces, and uppercases ASCII characters; returns null if length > 9 or empty. */
    private fun compactAsciiUpper(raw: String): String? {
        val len = raw.length
        var start = 0
        while (start < len && raw[start] <= ' ') start++
        var end = len
        while (end > start && raw[end - 1] <= ' ') end--
        if (start >= end) return null

        var hasSpaceOrLower = false
        for (i in start until end) {
            val c = raw[i]
            if (c == ' ' || c in 'a'..'z') {
                hasSpaceOrLower = true
                break
            }
        }
        if (!hasSpaceOrLower) {
            val sliceLen = end - start
            if (sliceLen > 9) return null
            return if (start == 0 && end == len) raw else raw.substring(start, end)
        }

        val buf = CharArray(9)
        var out = 0
        for (i in start until end) {
            val c = raw[i]
            if (c == ' ') continue
            if (out >= 9) return null
            buf[out++] = asciiUpper(c)
        }
        return if (out == 0) null else String(buf, 0, out)
    }
}

object DateTokens {
    fun normalize(raw: String): String {
        val len = raw.length
        // Ultra-fast path: already trimmed 8-char "YYYYMMDD"
        if (len == 8) {
            val y = parse4Digits(raw, 0)
            val m = parse2Digits(raw, 4)
            val d = parse2Digits(raw, 6)
            if (y >= 0 && m >= 0 && d >= 0) {
                if (!isValidDate(y, m, d)) throw IllegalArgumentException("invalid date: $raw")
                return raw
            }
        } else if (len == 10 && raw[4] == '-' && raw[7] == '-') {
            val y = parse4Digits(raw, 0)
            val m = parse2Digits(raw, 5)
            val d = parse2Digits(raw, 8)
            if (y >= 0 && m >= 0 && d >= 0) {
                if (!isValidDate(y, m, d)) throw IllegalArgumentException("invalid date: $raw")
                return pack8Ascii(raw, 0, 5, 8)
            }
        }
        return normalizeSlice(raw, 0, len)
    }

    internal fun normalizeSlice(src: String, startInclusive: Int, endExclusive: Int): String {
        var s = startInclusive
        var e = endExclusive
        while (s < e && src[s] <= ' ') s++
        while (e > s && src[e - 1] <= ' ') e--
        val len = e - s
        if (len == 0) throw IllegalArgumentException("date must not be blank")

        if (len == 8) {
            val y = parse4Digits(src, s)
            val m = parse2Digits(src, s + 4)
            val d = parse2Digits(src, s + 6)
            if (y < 0 || m < 0 || d < 0) {
                throw IllegalArgumentException("unsupported date: ${src.substring(s, e)}")
            }
            if (!isValidDate(y, m, d)) {
                throw IllegalArgumentException("invalid date: ${src.substring(s, e)}")
            }
            return if (s == 0 && e == src.length) src else src.substring(s, e)
        }
        if (len == 10 && src[s + 4] == '-' && src[s + 7] == '-') {
            val y = parse4Digits(src, s)
            val m = parse2Digits(src, s + 5)
            val d = parse2Digits(src, s + 8)
            if (y < 0 || m < 0 || d < 0) {
                throw IllegalArgumentException("unsupported date: ${src.substring(s, e)}")
            }
            if (!isValidDate(y, m, d)) {
                throw IllegalArgumentException("invalid date: ${src.substring(s, e)}")
            }
            return pack8Ascii(src, s, s + 5, s + 8)
        }
        throw IllegalArgumentException("unsupported date: ${src.substring(s, e)}")
    }

    /** Parses 8-digit date at `src[offset..offset+8)` into YYYYMMDD int, or -1 if invalid. */
    internal fun parse8DigitYmdInt(src: String, offset: Int): Int {
        val y = parse4Digits(src, offset)
        val m = parse2Digits(src, offset + 4)
        val d = parse2Digits(src, offset + 6)
        if (y < 0 || m < 0 || d < 0 || !isValidDate(y, m, d)) return -1
        return y * 10000 + m * 100 + d
    }

    fun isBefore(left: String, right: String): Boolean = normalize(left) < normalize(right)

    fun isAfter(left: String, right: String): Boolean = normalize(left) > normalize(right)

    private fun pack8Ascii(src: String, yOff: Int, mOff: Int, dOff: Int): String {
        val bytes = ByteArray(8)
        bytes[0] = src[yOff].code.toByte()
        bytes[1] = src[yOff + 1].code.toByte()
        bytes[2] = src[yOff + 2].code.toByte()
        bytes[3] = src[yOff + 3].code.toByte()
        bytes[4] = src[mOff].code.toByte()
        bytes[5] = src[mOff + 1].code.toByte()
        bytes[6] = src[dOff].code.toByte()
        bytes[7] = src[dOff + 1].code.toByte()
        return String(bytes, Charsets.ISO_8859_1)
    }

    private fun parse2Digits(s: String, offset: Int): Int {
        val d0 = s[offset].code - '0'.code
        val d1 = s[offset + 1].code - '0'.code
        return if ((d0 or d1) >= 0 && d0 <= 9 && d1 <= 9) d0 * 10 + d1 else -1
    }

    private fun parse4Digits(s: String, offset: Int): Int {
        val d0 = s[offset].code - '0'.code
        val d1 = s[offset + 1].code - '0'.code
        val d2 = s[offset + 2].code - '0'.code
        val d3 = s[offset + 3].code - '0'.code
        return if ((d0 or d1 or d2 or d3) >= 0 && d0 <= 9 && d1 <= 9 && d2 <= 9 && d3 <= 9) {
            d0 * 1000 + d1 * 100 + d2 * 10 + d3
        } else {
            -1
        }
    }

    private fun isValidDate(year: Int, month: Int, day: Int): Boolean {
        if (month < 1 || month > 12 || day < 1) return false
        val maxDay = when (month) {
            2 -> if ((year and 3) == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }
        return day <= maxDay
    }
}
