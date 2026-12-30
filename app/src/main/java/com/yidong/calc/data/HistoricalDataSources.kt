package com.yidong.calc.data

private const val DEFAULT_HISTORY_TIMEOUT_MILLIS = 5_000

data class ValidatedHistoryPartition(
    val completedBars: List<DailyBar>,
    val asOfDateBar: DailyBar?
)

/** Fail-closed checks shared by any future historical provider. */
object HistoricalDataValidation {
    fun validateAndPartition(
        rawBars: List<DailyBar>,
        request: HistoricalRequest
    ): ValidatedHistoryPartition {
        val n = rawBars.size
        if (n == 0) throw HistoricalDataException("历史日线为空")
        val normalizedAsOf = request.normalizedAsOfDateYmd

        var ascending = true
        var descending = true
        for (i in 1 until n) {
            val cmp = rawBars[i - 1].normalizedDateYmd.compareTo(rawBars[i].normalizedDateYmd)
            if (cmp >= 0) ascending = false
            if (cmp <= 0) descending = false
            if (!ascending && !descending) {
                throw HistoricalDataException("历史日线日期不单调或存在重复")
            }
        }

        val ordered = if (!ascending && descending) rawBars.asReversed() else rawBars
        if (ordered[n - 1].normalizedDateYmd > normalizedAsOf) {
            throw HistoricalDataException("历史日线包含未来日期")
        }

        var sameDate: DailyBar? = null
        val completed: List<DailyBar>
        if (request.isolateAsOfDateBar) {
            val last = ordered[n - 1]
            if (last.normalizedDateYmd == normalizedAsOf) {
                sameDate = last
                completed = if (n == 1) emptyList() else ArrayList(ordered.subList(0, n - 1))
            } else {
                completed = if (ordered === rawBars) rawBars else ArrayList(ordered)
            }
        } else {
            completed = if (ordered === rawBars) rawBars else ArrayList(ordered)
        }

        if (completed.size < request.minimumCompletedBars) {
            throw HistoricalDataException(
                "历史日线不足: ${completed.size} < ${request.minimumCompletedBars} 个已完成交易日"
            )
        }
        return ValidatedHistoryPartition(
            completedBars = completed,
            asOfDateBar = sameDate
        )
    }
}

/**
 * Tencent newfqkline is preferred. fqkline is retained as a narrow protocol
 * fallback because Tencent has changed the endpoint name in the past.
 */
class TencentDailyDataSource(
    private val transport: HttpTransport,
    private val clock: TimeProvider = SystemTimeProvider,
    private val timeoutMillis: Int = DEFAULT_HISTORY_TIMEOUT_MILLIS,
    private val endpointPaths: List<String> = listOf(
        "https://web.ifzq.gtimg.cn/appstock/app/newfqkline/get",
        "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get"
    )
) : HistoricalDataSource {
    override val source: MarketDataSource = MarketDataSource.TENCENT
    private val endpointSuccessLabels: Array<String>
    private val endpointErrorLabels: Array<String>

    init {
        require(endpointPaths.isNotEmpty()) { "at least one Tencent history endpoint is required" }
        endpointSuccessLabels = Array(endpointPaths.size) { i ->
            endpointPaths[i].substringAfter("/appstock/app/").substringBefore("/get")
        }
        endpointErrorLabels = Array(endpointPaths.size) { i ->
            endpointPaths[i].substringAfter("/appstock/app/")
        }
    }

    override fun fetch(request: HistoricalRequest): HistoricalSeries {
        val symbol = MarketSymbols.toTencentSymbol(request.canonicalCode)
        val diagnostics = ArrayList<SourceDiagnostic>(endpointPaths.size)
        val errors = ArrayList<String>(endpointPaths.size)

        for (epIndex in 0 until endpointPaths.size) {
            val endpoint = endpointPaths[epIndex]
            val startedAt = clock.nowMillis()
            try {
                val url = buildUrl(endpoint, symbol, request)
                val response = transport.get(
                    HttpRequest(
                        url = url,
                        headers = TENCENT_HEADERS,
                        connectTimeoutMillis = timeoutMillis,
                        readTimeoutMillis = timeoutMillis
                    )
                )
                if (!response.isSuccessful) {
                    throw HistoricalDataException("HTTP ${response.statusCode}")
                }
                val rawBars = parseRowsStreaming(response.body, symbol, request.adjustment)
                val partition = HistoricalDataValidation.validateAndPartition(rawBars, request)
                diagnostics += SourceDiagnostic(
                    source = source,
                    status = SourceAttemptStatus.SUCCESS,
                    message = endpointSuccessLabels[epIndex],
                    attemptedAtMillis = startedAt,
                    elapsedMillis = (clock.nowMillis() - startedAt).coerceAtLeast(0L)
                )
                return HistoricalSeries(
                    code = request.canonicalCode,
                    adjustment = request.adjustment,
                    asOfDateYmd = request.normalizedAsOfDateYmd,
                    completedBars = partition.completedBars,
                    asOfDateBar = partition.asOfDateBar,
                    source = source,
                    fetchedAtMillis = response.fetchedAtMillis,
                    isolateAsOfDateBar = request.isolateAsOfDateBar,
                    diagnostics = diagnostics
                )
            } catch (error: Exception) {
                val message = error.message ?: error::class.java.simpleName
                errors += "${endpointErrorLabels[epIndex]}:$message"
                diagnostics += SourceDiagnostic(
                    source = source,
                    status = SourceAttemptStatus.FAILED,
                    message = message,
                    attemptedAtMillis = startedAt,
                    elapsedMillis = (clock.nowMillis() - startedAt).coerceAtLeast(0L)
                )
            }
        }
        throw HistoricalDataException("腾讯历史日线不可用: ${errors.joinToString(" | ")}")
    }

    private fun buildUrl(endpoint: String, symbol: String, request: HistoricalRequest): String {
        return buildString(endpoint.length + 32) {
            append(endpoint)
            append("?param=")
            append(symbol)
            append(",day,,,")
            append(request.limit)
            request.adjustment.queryArgument?.let {
                append(',')
                append(it)
            }
        }
    }

    /**
     * Streaming zero-DOM parser for Tencent's kline JSON envelope:
     * `{"code":0,"data":{"sh600664":{"qfqday":[["2026-08-13","3.60",...], ...]}}}`.
     */
    private fun parseRowsStreaming(
        body: String,
        symbol: String,
        adjustment: PriceAdjustment
    ): List<DailyBar> {
        val c = FastParsers.JsonCursor(body)
        val responseKey = adjustment.responseKey
        var seenCode: String? = null
        var seenData = false
        var matchedRows: ArrayList<DailyBar>? = null
        var matchedInstrument = false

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
                            seenCode = c.readScalarAsStringOrNull()
                            if (seenCode != null && !FastParsers.isZeroScalar(seenCode)) {
                                throw HistoricalDataException("腾讯历史接口 code=$seenCode")
                            }
                        }
                        "data" -> {
                            if (c.peek() == '{') {
                                seenData = true
                                val parsed = parseDataObject(c, symbol, responseKey)
                                matchedInstrument = parsed.instrumentFound
                                matchedRows = parsed.rows
                            } else {
                                c.skipValue()
                            }
                        }
                        else -> c.skipValue()
                    }
                    c.skipWs()
                    val ch = c.peek()
                    if (ch == ',') {
                        c.pos++
                    } else if (ch == '}') {
                        break
                    } else {
                        throw IllegalArgumentException("expected ',' or '}' at ${c.pos}")
                    }
                }
            }
            c.expect('}')
        } catch (error: HistoricalDataException) {
            throw error
        } catch (error: Exception) {
            throw HistoricalDataException("腾讯历史响应不是 JSON", error)
        }

        if (seenCode != null && !FastParsers.isZeroScalar(seenCode)) {
            throw HistoricalDataException("腾讯历史接口 code=$seenCode")
        }
        if (!seenData) {
            throw HistoricalDataException("腾讯历史响应缺少 data")
        }
        if (!matchedInstrument) {
            throw HistoricalDataException("腾讯历史响应缺少 $symbol")
        }
        val rows = matchedRows
            ?: throw HistoricalDataException("腾讯历史响应缺少 $responseKey")
        if (rows.isEmpty()) throw HistoricalDataException("腾讯历史 $responseKey 为空")
        return rows
    }

    private class DataObjectResult(
        val instrumentFound: Boolean,
        val rows: ArrayList<DailyBar>?
    )

    private fun parseDataObject(
        c: FastParsers.JsonCursor,
        symbol: String,
        responseKey: String
    ): DataObjectResult {
        c.expect('{')
        c.skipWs()
        if (c.peek() == '}') {
            c.pos++
            return DataObjectResult(false, null)
        }

        var entryCount = 0
        var exactRows: ArrayList<DailyBar>? = null
        var exactFound = false
        var ciRows: ArrayList<DailyBar>? = null
        var ciFound = false
        var firstObjRows: ArrayList<DailyBar>? = null
        var firstIsObj = false

        while (true) {
            c.skipWs()
            val key = c.readString()
            c.skipWs()
            c.expect(':')
            c.skipWs()
            entryCount++
            if (c.peek() == '{') {
                val isExact = key == symbol
                val isCi = !isExact && key.equals(symbol, ignoreCase = true)
                if (isExact) {
                    exactFound = true
                    exactRows = parseInstrumentObject(c, responseKey)
                } else if (isCi && !exactFound) {
                    ciFound = true
                    ciRows = parseInstrumentObject(c, responseKey)
                } else if (entryCount == 1 && !exactFound && !ciFound) {
                    // Preserve single-key fallback without reparsing
                    firstIsObj = true
                    firstObjRows = parseInstrumentObject(c, responseKey)
                } else {
                    c.skipValue()
                }
            } else {
                c.skipValue()
            }
            c.skipWs()
            val ch = c.peek()
            if (ch == ',') {
                c.pos++
            } else if (ch == '}') {
                c.pos++
                break
            } else {
                throw IllegalArgumentException("expected ',' or '}' at ${c.pos}")
            }
        }

        return when {
            exactFound -> DataObjectResult(true, exactRows)
            ciFound -> DataObjectResult(true, ciRows)
            entryCount == 1 && firstIsObj -> DataObjectResult(true, firstObjRows)
            else -> DataObjectResult(false, null)
        }
    }

    private fun parseInstrumentObject(
        c: FastParsers.JsonCursor,
        responseKey: String
    ): ArrayList<DailyBar>? {
        c.expect('{')
        c.skipWs()
        if (c.peek() == '}') {
            c.pos++
            return null
        }
        var rows: ArrayList<DailyBar>? = null
        while (true) {
            c.skipWs()
            val key = c.readString()
            c.skipWs()
            c.expect(':')
            c.skipWs()
            if (key == responseKey && c.peek() == '[') {
                rows = parseBarArray(c)
            } else {
                c.skipValue()
            }
            c.skipWs()
            val ch = c.peek()
            if (ch == ',') {
                c.pos++
            } else if (ch == '}') {
                c.pos++
                return rows
            } else {
                throw IllegalArgumentException("expected ',' or '}' at ${c.pos}")
            }
        }
    }

    private fun parseBarArray(c: FastParsers.JsonCursor): ArrayList<DailyBar> {
        c.expect('[')
        val result = ArrayList<DailyBar>(128)
        val bounds = IntArray(2)
        val src = c.src
        val len = c.len
        c.skipWs()
        if (c.peek() == ']') {
            c.pos++
            return result
        }
        var rowIndex = 0
        while (true) {
            val p = c.pos
            if (p < len && src[p] == '[') {
                val fastBar = tryParseCompactBarRow(c, src, p, len, bounds)
                if (fastBar != null) {
                    result.add(fastBar)
                    rowIndex++
                    val after = c.pos
                    if (after < len) {
                        val next = src[after]
                        if (next == ',') {
                            c.pos = after + 1
                            if (c.pos < len && src[c.pos] == '[') continue
                            c.skipWs()
                            continue
                        } else if (next == ']') {
                            c.pos = after + 1
                            return result
                        }
                    }
                } else {
                    result.add(parseBarRow(c, rowIndex, bounds))
                    rowIndex++
                }
            } else {
                c.skipWs()
                if (c.peek() != '[') {
                    throw HistoricalDataException("腾讯历史第 $rowIndex 行不是数组")
                }
                result.add(parseBarRow(c, rowIndex, bounds))
                rowIndex++
            }
            c.skipWs()
            val ch = c.peek()
            if (ch == ',') {
                c.pos++
                c.skipWs()
            } else if (ch == ']') {
                c.pos++
                return result
            } else {
                throw IllegalArgumentException("expected ',' or ']' at ${c.pos}")
            }
        }
    }

    /**
     * Single-pass fast parser for standard compact Tencent kline rows like
     * `["2026-08-13","3.60","3.70","3.75","3.55","100",{},"1.10","1000.25",""]`.
     * Returns null (leaving `c.pos` untouched) on any non-standard spacing/escapes/errors
     * so [parseBarRow] produces exact diagnostics.
     */
    private fun tryParseCompactBarRow(
        c: FastParsers.JsonCursor,
        src: String,
        start: Int,
        len: Int,
        scanOut: IntArray
    ): DailyBar? {
        var p = start + 1 // skip '['
        if (p + 20 >= len || src[p] != '"') return null
        p++
        val dateStart = p
        val dateEnd: Int
        val date: String
        if (p + 10 < len && src[p + 4] == '-' && src[p + 7] == '-' && src[p + 10] == '"') {
            dateEnd = p + 10
            date = try {
                DateTokens.normalizeSlice(src, dateStart, dateEnd)
            } catch (_: Exception) {
                return null
            }
            p = dateEnd + 1
        } else if (p + 8 < len && src[p + 8] == '"') {
            dateEnd = p + 8
            date = try {
                DateTokens.normalizeSlice(src, dateStart, dateEnd)
            } catch (_: Exception) {
                return null
            }
            p = dateEnd + 1
        } else {
            return null
        }

        if (p >= len || src[p] != ',') return null
        p++
        val open = parseQuotedUnsigned(src, p, len, scanOut)
        if (!(open > 0.0)) return null
        p = scanOut[0]
        if (p >= len || src[p] != ',') return null
        p++

        val close = parseQuotedUnsigned(src, p, len, scanOut)
        if (!(close > 0.0)) return null
        p = scanOut[0]
        if (p >= len || src[p] != ',') return null
        p++

        val high = parseQuotedUnsigned(src, p, len, scanOut)
        if (!(high > 0.0)) return null
        p = scanOut[0]
        if (p >= len || src[p] != ',') return null
        p++

        val low = parseQuotedUnsigned(src, p, len, scanOut)
        if (!(low > 0.0)) return null
        p = scanOut[0]

        if (high < low || open < low || open > high || close < low || close > high) return null

        var volume: Double? = null
        var amount: Double? = null
        var col = 5
        while (p < len && src[p] == ',') {
            p++
            if (col == 5) {
                if (p < len && src[p] == '"') {
                    val v = parseQuotedUnsigned(src, p, len, scanOut)
                    if (v.isNaN()) return null
                    if (v >= 0.0) volume = v
                    p = scanOut[0]
                } else {
                    return null
                }
            } else if (col == 8) {
                if (p < len && src[p] == '"') {
                    val v = parseQuotedUnsigned(src, p, len, scanOut)
                    if (v.isNaN()) return null
                    if (v >= 0.0) amount = v
                    p = scanOut[0]
                } else {
                    return null
                }
            } else {
                // Skip simple quoted string or empty object `{}` inline
                if (p + 1 < len && src[p] == '{' && src[p + 1] == '}') {
                    p += 2
                } else if (p < len && src[p] == '"') {
                    p++
                    while (p < len && src[p] != '"') {
                        if (src[p] == '\\') return null
                        p++
                    }
                    if (p >= len) return null
                    p++
                } else {
                    return null
                }
            }
            col++
        }
        if (p >= len || src[p] != ']') return null
        c.pos = p + 1
        return DailyBar(date, open, close, high, low, volume, amount)
    }

    /** Parses a compact quoted non-negative decimal `"12.34"` in one pass; returns -1.0 on `""`, NaN on failure. */
    private fun parseQuotedUnsigned(src: String, start: Int, len: Int, scanOut: IntArray): Double {
        if (start >= len || src[start] != '"') return Double.NaN
        var i = start + 1
        if (i < len && src[i] == '"') {
            scanOut[0] = i + 1
            return -1.0
        }
        var mant = 0L
        var frac = 0
        var dot = false
        var digits = 0
        while (i < len) {
            val ch = src[i]
            if (ch in '0'..'9') {
                mant = mant * 10L + (ch.code - '0'.code)
                digits++
                if (dot) frac++
                i++
            } else if (ch == '.' && !dot) {
                dot = true
                i++
            } else if (ch == '"') {
                if (digits == 0 || digits > 15 || frac > 15) return Double.NaN
                scanOut[0] = i + 1
                return if (frac == 0) mant.toDouble() else mant.toDouble() / POW10[frac]
            } else {
                return Double.NaN
            }
        }
        return Double.NaN
    }

    private val POW10 = doubleArrayOf(
        1.0,
        1e1, 1e2, 1e3, 1e4, 1e5, 1e6, 1e7, 1e8,
        1e9, 1e10, 1e11, 1e12, 1e13, 1e14, 1e15
    )

    private fun parseBarRow(
        c: FastParsers.JsonCursor,
        rowIndex: Int,
        bounds: IntArray
    ): DailyBar {
        c.expect('[')
        c.skipWs()
        if (c.peek() == ']') {
            c.pos++
            throw HistoricalDataException("腾讯历史第 $rowIndex 行字段不足")
        }

        var date: String? = null
        var open = Double.NaN
        var close = Double.NaN
        var high = Double.NaN
        var low = Double.NaN
        var volume: Double? = null
        var amount: Double? = null
        var col = 0

        while (true) {
            c.skipWs()
            when (col) {
                0 -> {
                    val ch = c.peek()
                    if (ch == 'n') {
                        c.readNull()
                        throw HistoricalDataException("腾讯历史字段 0 为空")
                    }
                    date = if (ch == '"') {
                        val escaped = c.readStringSlice(bounds)
                        try {
                            if (escaped != null) DateTokens.normalize(escaped)
                            else DateTokens.normalizeSlice(c.src, bounds[0], bounds[1])
                        } catch (error: IllegalArgumentException) {
                            throw HistoricalDataException("腾讯历史第 $rowIndex 行日期脏数据", error)
                        }
                    } else {
                        val raw = c.readScalarAsStringOrNull()?.trim().orEmpty()
                        if (raw.isEmpty()) throw HistoricalDataException("腾讯历史字段 0 为空")
                        try {
                            DateTokens.normalize(raw)
                        } catch (error: IllegalArgumentException) {
                            throw HistoricalDataException("腾讯历史第 $rowIndex 行日期脏数据", error)
                        }
                    }
                }
                1 -> open = readPositiveField(c, "open", rowIndex, 1)
                2 -> close = readPositiveField(c, "close", rowIndex, 2)
                3 -> high = readPositiveField(c, "high", rowIndex, 3)
                4 -> low = readPositiveField(c, "low", rowIndex, 4)
                5 -> volume = readOptionalNonNegative(c, "volume", rowIndex)
                8 -> amount = readOptionalNonNegative(c, "amount", rowIndex)
                else -> c.skipValue()
            }
            col++
            c.skipWs()
            val sep = c.peek()
            if (sep == ',') {
                c.pos++
            } else if (sep == ']') {
                c.pos++
                break
            } else {
                throw IllegalArgumentException("expected ',' or ']' at ${c.pos}")
            }
        }

        if (col < 5 || date == null) {
            throw HistoricalDataException("腾讯历史第 $rowIndex 行字段不足")
        }
        return try {
            DailyBar(date, open, close, high, low, volume, amount)
        } catch (error: IllegalArgumentException) {
            throw HistoricalDataException("腾讯历史第 $rowIndex 行价格关系脏数据", error)
        }
    }

    private fun readPositiveField(
        c: FastParsers.JsonCursor,
        field: String,
        rowIndex: Int,
        colIndex: Int
    ): Double {
        val ch = c.peek()
        if (ch == 'n') {
            c.readNull()
            throw HistoricalDataException("腾讯历史字段 $colIndex 为空")
        }
        if (ch == '"') {
            // Distinguish empty string from invalid number cleanly
            val save = c.pos
            val value = c.readDoubleOrNaN()
            if (value.isFinite() && value > 0.0) return value
            if (c.pos - save <= 2) throw HistoricalDataException("腾讯历史字段 $colIndex 为空")
            throw HistoricalDataException("腾讯历史第 $rowIndex 行 $field 非正数")
        }
        val value = c.readDoubleOrNaN()
        if (!value.isFinite() || value <= 0.0) {
            throw HistoricalDataException("腾讯历史第 $rowIndex 行 $field 非正数")
        }
        return value
    }

    private fun readOptionalNonNegative(
        c: FastParsers.JsonCursor,
        field: String,
        rowIndex: Int
    ): Double? {
        val ch = c.peek()
        if (ch == 'n') {
            c.readNull()
            return null
        }
        if (ch == '"') {
            c.pos++
            val s = c.pos
            while (c.pos < c.len && c.src[c.pos] != '"') {
                if (c.src[c.pos] == '\\') c.pos++
                c.pos++
            }
            if (c.pos >= c.len) throw IllegalArgumentException("unterminated string")
            val e = c.pos
            c.pos++
            var ts = s
            var te = e
            while (ts < te && c.src[ts] <= ' ') ts++
            while (te > ts && c.src[te - 1] <= ' ') te--
            if (ts >= te) return null
            val v = FastParsers.parseDoubleSlice(c.src, ts, te)
            if (!v.isFinite() || v < 0.0) {
                throw HistoricalDataException("腾讯历史第 $rowIndex 行 $field 脏数据")
            }
            return v
        }
        if (ch == '{' || ch == '[') {
            // Non-scalar corporate-action metadata; org.json optString would turn it into "{...}" which fails double parse.
            c.skipValue()
            throw HistoricalDataException("腾讯历史第 $rowIndex 行 $field 脏数据")
        }
        val v = c.readDoubleOrNaN()
        if (!v.isFinite() || v < 0.0) {
            throw HistoricalDataException("腾讯历史第 $rowIndex 行 $field 脏数据")
        }
        return v
    }

    private companion object {
        val TENCENT_HEADERS = mapOf(
            "Referer" to "https://gu.qq.com/",
            "User-Agent" to "Mozilla/5.0 (Android)"
        )
    }
}
