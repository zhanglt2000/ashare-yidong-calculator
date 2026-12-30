package com.yidong.calc.data

private const val DEFAULT_INTRADAY_TIMEOUT_MILLIS = 4_000

object IntradayPayloadParsers {
    /**
     * Pre-interned `"HH:MM"` lookup table indexed by `hh * 60 + mm` (570..900)
     * for valid A-share trading minutes (09:30..11:30 and 13:00..15:00).
     */
    private val TRADING_HHMM_BY_MIN: Array<String?> = Array(901) { mins ->
        if (mins in 570..690 || mins in 780..900) {
            val h = mins / 60
            val m = mins % 60
            val chars = charArrayOf(
                ('0'.code + h / 10).toChar(),
                ('0'.code + h % 10).toChar(),
                ':',
                ('0'.code + m / 10).toChar(),
                ('0'.code + m % 10).toChar()
            )
            String(chars)
        } else {
            null
        }
    }

    fun parseTencentMinute(
        body: String,
        canonicalCode: String,
        fallbackPreClose: Double,
        fetchedAtMillis: Long
    ): IntradaySeries {
        val symbol = MarketSymbols.toTencentSymbol(canonicalCode)
        val c = FastParsers.JsonCursor(body)
        var codeOk = false
        var codeRaw: String? = null
        var seenData = false
        var seenInstrument = false
        var seenMinuteObj = false
        var dateRaw: String? = null
        var qtPreClose = Double.NaN
        var points: ArrayList<IntradayPoint>? = null

        try {
            c.skipWs()
            c.expect('{')
            c.skipWs()
            if (c.peek() != '}') {
                while (true) {
                    c.skipWs()
                    val key = c.readString()
                    c.skipWs()
                    c.expect(':')
                    c.skipWs()
                    when (key) {
                        "code" -> {
                            codeRaw = c.readScalarAsStringOrNull()
                            codeOk = FastParsers.isZeroScalar(codeRaw)
                        }
                        "data" -> {
                            if (c.peek() == '{') {
                                seenData = true
                                c.expect('{')
                                c.skipWs()
                                if (c.peek() != '}') {
                                    while (true) {
                                        c.skipWs()
                                        val symKey = c.readString()
                                        c.skipWs()
                                        c.expect(':')
                                        c.skipWs()
                                        if (symKey == symbol && c.peek() == '{') {
                                            seenInstrument = true
                                            c.expect('{')
                                            c.skipWs()
                                            if (c.peek() != '}') {
                                                while (true) {
                                                    c.skipWs()
                                                    val ik = c.readString()
                                                    c.skipWs()
                                                    c.expect(':')
                                                    c.skipWs()
                                                    when {
                                                        ik == "data" && c.peek() == '{' -> {
                                                            seenMinuteObj = true
                                                            c.expect('{')
                                                            c.skipWs()
                                                            if (c.peek() != '}') {
                                                                while (true) {
                                                                    c.skipWs()
                                                                    val mk = c.readString()
                                                                    c.skipWs()
                                                                    c.expect(':')
                                                                    c.skipWs()
                                                                    when {
                                                                        mk == "date" -> dateRaw = c.readScalarAsStringOrNull()
                                                                        mk == "data" && c.peek() == '[' -> points = parseTencentMinuteRows(c)
                                                                        else -> c.skipValue()
                                                                    }
                                                                    c.skipWs()
                                                                    when (c.peek()) {
                                                                        ',' -> c.pos++
                                                                        '}' -> { c.pos++; break }
                                                                        else -> throw IllegalArgumentException("bad minute obj at ${c.pos}")
                                                                    }
                                                                }
                                                            } else {
                                                                c.pos++
                                                            }
                                                        }
                                                        ik == "qt" && c.peek() == '{' -> {
                                                            qtPreClose = readQtPreClose(c, symbol)
                                                        }
                                                        else -> c.skipValue()
                                                    }
                                                    c.skipWs()
                                                    when (c.peek()) {
                                                        ',' -> c.pos++
                                                        '}' -> { c.pos++; break }
                                                        else -> throw IllegalArgumentException("bad instrument obj at ${c.pos}")
                                                    }
                                                }
                                            } else {
                                                c.pos++
                                            }
                                        } else {
                                            c.skipValue()
                                        }
                                        c.skipWs()
                                        when (c.peek()) {
                                            ',' -> c.pos++
                                            '}' -> { c.pos++; break }
                                            else -> throw IllegalArgumentException("bad data obj at ${c.pos}")
                                        }
                                    }
                                } else {
                                    c.pos++
                                }
                            } else {
                                c.skipValue()
                            }
                        }
                        else -> c.skipValue()
                    }
                    c.skipWs()
                    when (c.peek()) {
                        ',' -> c.pos++
                        '}' -> break
                        else -> throw IllegalArgumentException("bad root obj at ${c.pos}")
                    }
                }
            }
            c.expect('}')
        } catch (error: MarketDataException) {
            throw error
        } catch (error: Exception) {
            throw MarketDataException("腾讯分时响应不是 JSON", error)
        }

        if (!codeOk) {
            throw MarketDataException("腾讯分时接口报错 code=$codeRaw")
        }
        if (!seenData) throw MarketDataException("腾讯分时缺少 data")
        if (!seenInstrument) throw MarketDataException("腾讯分时缺少 $symbol")
        if (!seenMinuteObj) throw MarketDataException("腾讯分时缺少分钟节点")
        val dateYmd = DateTokens.normalize(dateRaw.orEmpty())

        val preClose = if (qtPreClose.isFinite() && qtPreClose > 0.0) qtPreClose else fallbackPreClose
        require(preClose.isFinite() && preClose > 0.0) { "腾讯分时缺少有效昨收" }

        val parsedPoints = points ?: throw MarketDataException("腾讯分时缺少分钟序列")
        if (parsedPoints.isEmpty()) throw MarketDataException("腾讯分时序列为空")
        return IntradaySeries(
            code = canonicalCode,
            tradeDateYmd = dateYmd,
            preClose = preClose,
            sourceName = "腾讯分时",
            points = parsedPoints,
            fetchedAtMillis = fetchedAtMillis
        )
    }

    private fun readQtPreClose(c: FastParsers.JsonCursor, symbol: String): Double {
        c.expect('{')
        c.skipWs()
        if (c.peek() == '}') { c.pos++; return Double.NaN }
        var result = Double.NaN
        while (true) {
            c.skipWs()
            val key = c.readString()
            c.skipWs()
            c.expect(':')
            c.skipWs()
            if (key == symbol && c.peek() == '[') {
                c.expect('[')
                c.skipWs()
                if (c.peek() == ']') {
                    c.pos++
                } else {
                    var idx = 0
                    while (true) {
                        c.skipWs()
                        if (idx == 4) {
                            result = c.readDoubleOrNaN()
                        } else {
                            c.skipValue()
                        }
                        idx++
                        c.skipWs()
                        when (c.peek()) {
                            ',' -> c.pos++
                            ']' -> { c.pos++; break }
                            else -> throw IllegalArgumentException("bad qt array at ${c.pos}")
                        }
                    }
                }
            } else {
                c.skipValue()
            }
            c.skipWs()
            when (c.peek()) {
                ',' -> c.pos++
                '}' -> { c.pos++; return result }
                else -> throw IllegalArgumentException("bad qt obj at ${c.pos}")
            }
        }
    }

    private fun parseTencentMinuteRows(c: FastParsers.JsonCursor): ArrayList<IntradayPoint> {
        c.expect('[')
        val points = ArrayList<IntradayPoint>(248)
        val src = c.src
        val len = c.len
        val bounds = IntArray(2)
        c.skipWs()
        if (c.peek() == ']') { c.pos++; return points }
        while (true) {
            val p = c.pos
            if (p < len && src[p] == '"') {
                // Single-pass fast path for standard unescaped `"HHMM price vol amt"` entries
                val nextPos = tryParseCompactTencentLine(src, p + 1, len, points)
                if (nextPos >= 0) {
                    c.pos = nextPos
                    if (nextPos < len) {
                        val next = src[nextPos]
                        if (next == ',') {
                            c.pos = nextPos + 1
                            if (c.pos < len && src[c.pos] == '"') continue
                            c.skipWs()
                            continue
                        } else if (next == ']') {
                            c.pos = nextPos + 1
                            return points
                        }
                    }
                } else {
                    val escaped = c.readStringSlice(bounds)
                    if (escaped != null) {
                        parseTencentMinuteLine(escaped, 0, escaped.length, points)
                    } else {
                        parseTencentMinuteLine(src, bounds[0], bounds[1], points)
                    }
                }
            } else {
                c.skipWs()
                if (c.peek() == '"') {
                    val escaped = c.readStringSlice(bounds)
                    if (escaped != null) {
                        parseTencentMinuteLine(escaped, 0, escaped.length, points)
                    } else {
                        parseTencentMinuteLine(src, bounds[0], bounds[1], points)
                    }
                } else {
                    c.skipValue()
                }
            }
            c.skipWs()
            when (c.peek()) {
                ',' -> { c.pos++; c.skipWs() }
                ']' -> { c.pos++; return points }
                else -> throw IllegalArgumentException("bad minute array at ${c.pos}")
            }
        }
    }

    /**
     * Single-pass parser for standard Tencent minute entry `"0930 12.25 5643 6912675.00"`.
     * Returns index right after closing `'"'` on success, or `-1` to delegate to general path.
     */
    private fun tryParseCompactTencentLine(
        src: String,
        start: Int,
        len: Int,
        out: ArrayList<IntradayPoint>
    ): Int {
        var i = start
        if (i + 6 >= len) return -1
        // Token 0: 4-digit HHMM followed by space
        val h0 = src[i].code - '0'.code
        val h1 = src[i + 1].code - '0'.code
        val m0 = src[i + 2].code - '0'.code
        val m1 = src[i + 3].code - '0'.code
        if ((h0 or h1 or m0 or m1) < 0 || h0 > 9 || h1 > 9 || m0 > 9 || m1 > 9 || src[i + 4] != ' ') {
            return -1
        }
        val hh = h0 * 10 + h1
        val mm = m0 * 10 + m1
        val mins = hh * 60 + mm
        val hhmm = if (mm <= 59 && hh <= 23 && mins in 570..900) TRADING_HHMM_BY_MIN[mins] else null
        i += 5

        // If outside trading hours, just scan to closing '"' in one tight loop
        if (hhmm == null) {
            while (i < len) {
                val c = src[i++]
                if (c == '"') return i
                if (c == '\\') return -1
            }
            return -1
        }

        // Token 1: price (inline decimal accumulation)
        var mant = 0L
        var frac = 0
        var dot = false
        var digits = 0
        while (i < len) {
            val c = src[i]
            if (c in '0'..'9') {
                mant = mant * 10L + (c.code - '0'.code)
                digits++
                if (dot) frac++
                i++
            } else if (c == '.' && !dot) {
                dot = true
                i++
            } else {
                break
            }
        }
        if (digits == 0 || digits > 15 || frac > 15 || mant == 0L || i >= len) return -1
        val price = if (frac == 0) mant.toDouble() else mant.toDouble() / POW10[frac]

        val afterPrice = src[i]
        if (afterPrice == '"') {
            out.add(IntradayPoint(hhmm, price, null))
            return i + 1
        }
        if (afterPrice != ' ') return -1
        i++

        // Token 2: volume
        var volMant = 0L
        var volFrac = 0
        var volDot = false
        var volDigits = 0
        while (i < len) {
            val c = src[i]
            if (c in '0'..'9') {
                volMant = volMant * 10L + (c.code - '0'.code)
                volDigits++
                if (volDot) volFrac++
                i++
            } else if (c == '.' && !volDot) {
                volDot = true
                i++
            } else {
                break
            }
        }
        if (volDigits == 0 || volDigits > 15 || volFrac > 15 || i >= len) return -1
        val afterVol = src[i]
        if (afterVol == '"') {
            out.add(IntradayPoint(hhmm, price, null))
            return i + 1
        }
        if (afterVol != ' ') return -1
        i++

        // Token 3: amount
        var amtMant = 0L
        var amtFrac = 0
        var amtDot = false
        var amtDigits = 0
        while (i < len) {
            val c = src[i]
            if (c in '0'..'9') {
                amtMant = amtMant * 10L + (c.code - '0'.code)
                amtDigits++
                if (amtDot) amtFrac++
                i++
            } else if (c == '.' && !amtDot) {
                amtDot = true
                i++
            } else {
                break
            }
        }
        if (amtDigits == 0 || amtDigits > 15 || amtFrac > 15 || i >= len || src[i] != '"') return -1
        var avg: Double? = null
        if (volMant > 0L && amtMant > 0L) {
            val vol = if (volFrac == 0) volMant.toDouble() else volMant.toDouble() / POW10[volFrac]
            val amt = if (amtFrac == 0) amtMant.toDouble() else amtMant.toDouble() / POW10[amtFrac]
            val candidate = amt / (vol * 100.0)
            if (candidate.isFinite() && candidate > 0.0) avg = candidate
        }
        out.add(IntradayPoint(hhmm, price, avg))
        return i + 1
    }

    private val POW10 = doubleArrayOf(
        1.0,
        1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8,
        1e9, 1e10, 1e11, 1e12, 1e13, 1e14, 1e15
    )

    private fun parseTencentMinuteLine(
        src: String,
        start: Int,
        end: Int,
        out: ArrayList<IntradayPoint>
    ) {
        var i = start
        while (i < end && src[i] <= ' ') i++
        // Token 0: 4-digit HHMM
        val t0s = i
        while (i < end && src[i] > ' ') i++
        if (i - t0s != 4) return
        val hhmm = lookupTradingHhmm4(src, t0s) ?: return

        // Token 1: price
        while (i < end && src[i] <= ' ') i++
        if (i >= end) return
        val t1s = i
        while (i < end && src[i] > ' ') i++
        val price = FastParsers.parseDoubleSlice(src, t1s, i)
        if (!price.isFinite() || price <= 0.0) return

        // Token 2 (optional): volume
        while (i < end && src[i] <= ' ') i++
        var avg: Double? = null
        if (i < end) {
            val t2s = i
            while (i < end && src[i] > ' ') i++
            val t2e = i
            while (i < end && src[i] <= ' ') i++
            if (i < end) {
                val t3s = i
                while (i < end && src[i] > ' ') i++
                val vol = FastParsers.parseDoubleSlice(src, t2s, t2e)
                if (vol.isFinite() && vol > 0.0) {
                    val amount = FastParsers.parseDoubleSlice(src, t3s, i)
                    if (amount.isFinite() && amount > 0.0) {
                        val candidate = amount / (vol * 100.0)
                        if (candidate.isFinite() && candidate > 0.0) avg = candidate
                    }
                }
            }
        }
        out.add(IntradayPoint(hhmm, price, avg))
    }

    private fun lookupTradingHhmm4(src: String, offset: Int): String? {
        val h0 = src[offset].code - '0'.code
        val h1 = src[offset + 1].code - '0'.code
        val m0 = src[offset + 2].code - '0'.code
        val m1 = src[offset + 3].code - '0'.code
        if ((h0 or h1 or m0 or m1) < 0 || h0 > 9 || h1 > 9 || m0 > 9 || m1 > 9) return null
        val hh = h0 * 10 + h1
        val mm = m0 * 10 + m1
        if (mm > 59 || hh > 23) return null
        val mins = hh * 60 + mm
        return if (mins in 570..900) TRADING_HHMM_BY_MIN[mins] else null
    }

    fun parseEastmoneyTrends(
        body: String,
        canonicalCode: String,
        fallbackPreClose: Double,
        fetchedAtMillis: Long
    ): IntradaySeries {
        val c = FastParsers.JsonCursor(body)
        var rcOk = false
        var rcRaw: String? = null
        var seenData = false
        var dataPreClose = Double.NaN
        var trendsSeen = false
        var resolvedDate: String? = null
        var points: ArrayList<IntradayPoint>? = null

        try {
            c.skipWs()
            c.expect('{')
            c.skipWs()
            if (c.peek() != '}') {
                while (true) {
                    c.skipWs()
                    val key = c.readString()
                    c.skipWs()
                    c.expect(':')
                    c.skipWs()
                    when (key) {
                        "rc" -> {
                            rcRaw = c.readScalarAsStringOrNull()
                            rcOk = FastParsers.isZeroScalar(rcRaw)
                        }
                        "data" -> {
                            if (c.peek() == '{') {
                                seenData = true
                                c.expect('{')
                                c.skipWs()
                                if (c.peek() != '}') {
                                    while (true) {
                                        c.skipWs()
                                        val dk = c.readString()
                                        c.skipWs()
                                        c.expect(':')
                                        c.skipWs()
                                        when {
                                            dk == "preClose" -> dataPreClose = c.readDoubleOrNaN()
                                            dk == "trends" && c.peek() == '[' -> {
                                                trendsSeen = true
                                                val parsed = parseEastmoneyTrendsArray(c)
                                                resolvedDate = parsed.first
                                                points = parsed.second
                                            }
                                            else -> c.skipValue()
                                        }
                                        c.skipWs()
                                        when (c.peek()) {
                                            ',' -> c.pos++
                                            '}' -> { c.pos++; break }
                                            else -> throw IllegalArgumentException("bad em data at ${c.pos}")
                                        }
                                    }
                                } else {
                                    c.pos++
                                }
                            } else {
                                c.skipValue()
                            }
                        }
                        else -> c.skipValue()
                    }
                    c.skipWs()
                    when (c.peek()) {
                        ',' -> c.pos++
                        '}' -> break
                        else -> throw IllegalArgumentException("bad em root at ${c.pos}")
                    }
                }
            }
            c.expect('}')
        } catch (error: MarketDataException) {
            throw error
        } catch (error: Exception) {
            throw MarketDataException("东财分时响应不是 JSON", error)
        }

        if (!rcOk) {
            throw MarketDataException("东财分时接口报错 rc=$rcRaw")
        }
        if (!seenData) throw MarketDataException("东财分时缺少 data")
        val preClose = if (dataPreClose.isFinite() && dataPreClose > 0.0) dataPreClose else fallbackPreClose
        require(preClose.isFinite() && preClose > 0.0) { "东财分时缺少有效昨收" }

        if (!trendsSeen) throw MarketDataException("东财分时缺少 trends")
        val dateYmd = resolvedDate ?: throw MarketDataException("东财分时序列为空")
        val parsedPoints = points ?: throw MarketDataException("东财分时序列为空")
        if (parsedPoints.isEmpty()) throw MarketDataException("东财分时序列为空")
        return IntradaySeries(
            code = canonicalCode,
            tradeDateYmd = dateYmd,
            preClose = preClose,
            sourceName = "东财分时",
            points = parsedPoints,
            fetchedAtMillis = fetchedAtMillis
        )
    }

    private fun parseEastmoneyTrendsArray(c: FastParsers.JsonCursor): Pair<String?, ArrayList<IntradayPoint>> {
        c.expect('[')
        val points = ArrayList<IntradayPoint>(248)
        val bounds = IntArray(2)
        var dateYmd: String? = null
        c.skipWs()
        if (c.peek() == ']') { c.pos++; return null to points }
        while (true) {
            c.skipWs()
            if (c.peek() == '"') {
                val escaped = c.readStringSlice(bounds)
                val lineSrc = escaped ?: c.src
                val s = if (escaped != null) 0 else bounds[0]
                val e = if (escaped != null) escaped.length else bounds[1]
                val parsedDate = parseEastmoneyTrendLine(lineSrc, s, e, dateYmd, points)
                if (dateYmd == null && parsedDate != null) dateYmd = parsedDate
            } else {
                c.skipValue()
            }
            c.skipWs()
            when (c.peek()) {
                ',' -> c.pos++
                ']' -> { c.pos++; return dateYmd to points }
                else -> throw IllegalArgumentException("bad trends array at ${c.pos}")
            }
        }
    }

    private fun parseEastmoneyTrendLine(
        src: String,
        start: Int,
        end: Int,
        existingDate: String?,
        out: ArrayList<IntradayPoint>
    ): String? {
        // Format: "YYYY-MM-DD HH:MM,open,close,high,low,vol,amt,avg"
        val c0 = src.indexOf(',', start)
        if (c0 < 0 || c0 >= end) return null
        val c1 = src.indexOf(',', c0 + 1)
        if (c1 < 0 || c1 >= end) return null
        var c2 = src.indexOf(',', c1 + 1)
        if (c2 < 0 || c2 > end) c2 = end

        // Trim field 0: "YYYY-MM-DD HH:MM"
        var ts = start
        var te = c0
        while (ts < te && src[ts] <= ' ') ts++
        while (te > ts && src[te - 1] <= ' ') te--
        if (te - ts < 16) return null
        if (src[ts + 4] != '-' || src[ts + 7] != '-') return null
        if (src[ts] !in '0'..'9' || src[ts + 1] !in '0'..'9' || src[ts + 2] !in '0'..'9' || src[ts + 3] !in '0'..'9' ||
            src[ts + 5] !in '0'..'9' || src[ts + 6] !in '0'..'9' ||
            src[ts + 8] !in '0'..'9' || src[ts + 9] !in '0'..'9'
        ) return null
        var sp = ts + 10
        if (src[sp] > ' ') return null
        while (sp < te && src[sp] <= ' ') sp++
        if (te - sp != 5 || src[sp + 2] != ':') return null
        val h0 = src[sp].code - '0'.code
        val h1 = src[sp + 1].code - '0'.code
        val m0 = src[sp + 3].code - '0'.code
        val m1 = src[sp + 4].code - '0'.code
        if ((h0 or h1 or m0 or m1) < 0 || h0 > 9 || h1 > 9 || m0 > 9 || m1 > 9) return null
        val hh = h0 * 10 + h1
        val mm = m0 * 10 + m1
        if (hh > 23 || mm > 59) return null
        val mins = hh * 60 + mm
        val hhmm = if (mins in 570..900) TRADING_HHMM_BY_MIN[mins] else null
        if (hhmm == null) return null

        val dateYmd = existingDate ?: DateTokens.normalizeSlice(src, ts, ts + 10)
        val price = FastParsers.parseDoubleSlice(src, c1 + 1, c2)
        if (!price.isFinite() || price <= 0.0) return dateYmd

        // c2 is the comma terminating field 2 (close), so c2 + 1 begins field 3; advance 4 commas to reach field 7 (avg).
        var avg: Double? = null
        var col = 3
        var prevComma = c2
        while (col < 7 && prevComma < end) {
            val next = src.indexOf(',', prevComma + 1)
            if (next < 0 || next >= end) {
                prevComma = end
                break
            }
            prevComma = next
            col++
        }
        if (col == 7 && prevComma < end) {
            val f7Start = prevComma + 1
            var f7End = src.indexOf(',', f7Start)
            if (f7End < 0 || f7End > end) f7End = end
            val v = FastParsers.parseDoubleSlice(src, f7Start, f7End)
            if (v.isFinite() && v > 0.0) avg = v
        }
        out.add(IntradayPoint(hhmm, price, avg))
        return dateYmd
    }
}

class TencentIntradayDataSource(
    private val transport: HttpTransport,
    private val clock: TimeProvider = SystemTimeProvider,
    private val timeoutMillis: Int = DEFAULT_INTRADAY_TIMEOUT_MILLIS
) : IntradayDataSource {
    override fun fetch(code: String, fallbackPreClose: Double): IntradaySeries {
        val canonical = MarketSymbols.canonicalCode(code)
        val response = fetchRawResponse(canonical)
        val fetchedAt = response.fetchedAtMillis.takeIf { it > 0L } ?: clock.nowMillis()
        return IntradayPayloadParsers.parseTencentMinute(
            body = response.body,
            canonicalCode = canonical,
            fallbackPreClose = fallbackPreClose,
            fetchedAtMillis = fetchedAt
        )
    }

    internal fun fetchRawResponse(canonicalCode: String): HttpResponse {
        val symbol = MarketSymbols.toTencentSymbol(canonicalCode)
        val response = try {
            transport.get(
                HttpRequest(
                    url = "https://web.ifzq.gtimg.cn/appstock/app/minute/query?code=$symbol",
                    headers = TENCENT_HEADERS,
                    connectTimeoutMillis = timeoutMillis,
                    readTimeoutMillis = timeoutMillis
                )
            )
        } catch (error: Exception) {
            throw MarketDataException("腾讯分时请求失败", error)
        }
        if (!response.isSuccessful) {
            throw MarketDataException("腾讯分时 HTTP ${response.statusCode}")
        }
        return response
    }

    internal fun parsePrefetched(response: HttpResponse, canonicalCode: String, fallbackPreClose: Double): IntradaySeries {
        val fetchedAt = response.fetchedAtMillis.takeIf { it > 0L } ?: clock.nowMillis()
        return IntradayPayloadParsers.parseTencentMinute(
            body = response.body,
            canonicalCode = canonicalCode,
            fallbackPreClose = fallbackPreClose,
            fetchedAtMillis = fetchedAt
        )
    }

    private companion object {
        val TENCENT_HEADERS = mapOf(
            "Referer" to "https://gu.qq.com/",
            "User-Agent" to "Mozilla/5.0 (Android)"
        )
    }
}

class EastmoneyIntradayDataSource(
    private val transport: HttpTransport,
    private val clock: TimeProvider = SystemTimeProvider,
    private val timeoutMillis: Int = DEFAULT_INTRADAY_TIMEOUT_MILLIS
) : IntradayDataSource {
    override fun fetch(code: String, fallbackPreClose: Double): IntradaySeries {
        val canonical = MarketSymbols.canonicalCode(code)
        val board = MarketSymbols.board(canonical)
        val market = if (board == MarketBoard.SH) "1" else "0"
        val secid = "$market.${canonical.substringBefore('.')}"
        val url = "https://push2.eastmoney.com/api/qt/stock/trends2/get" +
            "?fields1=f1,f2,f3,f4,f5,f6,f7,f8,f9,f10,f11,f12,f13" +
            "&fields2=f51,f52,f53,f54,f55,f56,f57,f58&secid=$secid&ndays=1"
        val response = try {
            transport.get(
                HttpRequest(
                    url = url,
                    headers = EASTMONEY_HEADERS,
                    connectTimeoutMillis = timeoutMillis,
                    readTimeoutMillis = timeoutMillis
                )
            )
        } catch (error: Exception) {
            throw MarketDataException("东财分时请求失败", error)
        }
        if (!response.isSuccessful) {
            throw MarketDataException("东财分时 HTTP ${response.statusCode}")
        }
        val fetchedAt = response.fetchedAtMillis.takeIf { it > 0L } ?: clock.nowMillis()
        return IntradayPayloadParsers.parseEastmoneyTrends(
            body = response.body,
            canonicalCode = canonical,
            fallbackPreClose = fallbackPreClose,
            fetchedAtMillis = fetchedAt
        )
    }

    private companion object {
        val EASTMONEY_HEADERS = mapOf(
            "Referer" to "https://quote.eastmoney.com/",
            "User-Agent" to "Mozilla/5.0 (Android)"
        )
    }
}

class FallbackIntradayDataSource(
    private val primary: IntradayDataSource,
    private val backup: IntradayDataSource
) : IntradayDataSource {
    constructor(transport: HttpTransport) : this(
        primary = TencentIntradayDataSource(transport),
        backup = EastmoneyIntradayDataSource(transport)
    )

    override fun fetch(code: String, fallbackPreClose: Double): IntradaySeries {
        val canonical = MarketSymbols.canonicalCode(code)
        val first = try {
            primary.fetch(canonical, fallbackPreClose)
        } catch (primaryError: Exception) {
            return try {
                backup.fetch(canonical, fallbackPreClose)
            } catch (backupError: Exception) {
                throw MarketDataException(
                    "分时数据不可用: ${primaryError.message}; ${backupError.message}",
                    backupError
                )
            }
        }
        return upgradeBjIfNeeded(canonical, first, fallbackPreClose)
    }

    internal sealed class PrimaryPrefetchResult {
        data class Loaded(val response: HttpResponse) : PrimaryPrefetchResult()
        data class Failed(val error: Exception) : PrimaryPrefetchResult()
        object Unsupported : PrimaryPrefetchResult()
    }

    /** Prefetches the primary HTTP payload before `fallbackPreClose` is known so network I/O overlaps history/realtime. */
    internal fun prefetchPrimaryRaw(canonicalCode: String): PrimaryPrefetchResult {
        val tencent = primary as? TencentIntradayDataSource ?: return PrimaryPrefetchResult.Unsupported
        return try {
            PrimaryPrefetchResult.Loaded(tencent.fetchRawResponse(canonicalCode))
        } catch (error: Exception) {
            PrimaryPrefetchResult.Failed(error)
        }
    }

    internal fun finishPrefetched(
        canonicalCode: String,
        prefetched: PrimaryPrefetchResult,
        fallbackPreClose: Double
    ): IntradaySeries {
        val tencent = primary as? TencentIntradayDataSource
        val first = when {
            tencent != null && prefetched is PrimaryPrefetchResult.Loaded -> {
                try {
                    tencent.parsePrefetched(prefetched.response, canonicalCode, fallbackPreClose)
                } catch (primaryError: Exception) {
                    return fetchBackupAfterPrimaryFailure(canonicalCode, fallbackPreClose, primaryError)
                }
            }
            prefetched is PrimaryPrefetchResult.Failed -> {
                // Primary already failed during prefetch; fall back straight to backup without retrying primary.
                return fetchBackupAfterPrimaryFailure(canonicalCode, fallbackPreClose, prefetched.error)
            }
            else -> {
                return fetch(canonicalCode, fallbackPreClose)
            }
        }
        return upgradeBjIfNeeded(canonicalCode, first, fallbackPreClose)
    }

    private fun fetchBackupAfterPrimaryFailure(
        canonicalCode: String,
        fallbackPreClose: Double,
        primaryError: Exception
    ): IntradaySeries {
        return try {
            backup.fetch(canonicalCode, fallbackPreClose)
        } catch (backupError: Exception) {
            throw MarketDataException(
                "分时数据不可用: ${primaryError.message}; ${backupError.message}",
                backupError
            )
        }
    }

    private fun upgradeBjIfNeeded(
        canonical: String,
        first: IntradaySeries,
        fallbackPreClose: Double
    ): IntradaySeries {
        if (first.points.any { it.avgPrice != null } || MarketSymbols.board(canonical) != MarketBoard.BJ) {
            return first
        }
        return try {
            backup.fetch(canonical, fallbackPreClose)
        } catch (_: Exception) {
            first
        }
    }
}
