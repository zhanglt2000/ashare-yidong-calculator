package com.yidong.calc.data

private const val DEFAULT_REALTIME_TIMEOUT_MILLIS = 3_500

data class ParsedRealtimePayload(
    val quotesByCode: Map<String, RealtimeQuote>,
    val warnings: List<String>
)

/** Parsers for the deliberately small, undocumented text contracts exposed by both feeds. */
object RealtimePayloadParsers {

    fun parseTencent(
        body: String,
        requestedCodes: Set<String>,
        stockCode: String,
        source: MarketDataSource = MarketDataSource.TENCENT,
        fetchedAtMillis: Long
    ): ParsedRealtimePayload {
        require(source == MarketDataSource.TENCENT) { "Tencent parser must use Tencent source" }
        return parseDelimitedRecords(
            body = body,
            requestedCodes = requestedCodes,
            stockCode = stockCode,
            source = source,
            fetchedAtMillis = fetchedAtMillis,
            isTencent = true,
            separator = '~',
            name = "腾讯",
            priceIndex = 3,
            preCloseIndex = 4,
            openIndex = 5,
            highIndex = 6,
            lowIndex = 7,
            volumeIndex = 36,
            amountIndex = 37
        )
    }

    fun parseSina(
        body: String,
        requestedCodes: Set<String>,
        stockCode: String,
        source: MarketDataSource = MarketDataSource.SINA,
        fetchedAtMillis: Long
    ): ParsedRealtimePayload {
        require(source == MarketDataSource.SINA) { "Sina parser must use Sina source" }
        return parseDelimitedRecords(
            body = body,
            requestedCodes = requestedCodes,
            stockCode = stockCode,
            source = source,
            fetchedAtMillis = fetchedAtMillis,
            isTencent = false,
            separator = ',',
            name = "新浪",
            priceIndex = 3,
            preCloseIndex = 2,
            openIndex = 1,
            highIndex = 4,
            lowIndex = 5,
            volumeIndex = 8,
            amountIndex = 9
        )
    }

    private fun parseDelimitedRecords(
        body: String,
        requestedCodes: Set<String>,
        stockCode: String,
        source: MarketDataSource,
        fetchedAtMillis: Long,
        isTencent: Boolean,
        separator: Char,
        name: String,
        priceIndex: Int,
        preCloseIndex: Int,
        openIndex: Int,
        highIndex: Int,
        lowIndex: Int,
        volumeIndex: Int,
        amountIndex: Int
    ): ParsedRealtimePayload {
        var req0: String? = null
        var req1: String? = null
        var normalizedRequestedSet: HashSet<String>? = null
        if (requestedCodes.size <= 2) {
            val iter = requestedCodes.iterator()
            if (iter.hasNext()) req0 = MarketSymbols.canonicalCode(iter.next())
            if (iter.hasNext()) req1 = MarketSymbols.canonicalCode(iter.next())
        } else {
            val set = HashSet<String>(requestedCodes.size * 2)
            for (c in requestedCodes) set.add(MarketSymbols.canonicalCode(c))
            normalizedRequestedSet = set
        }
        val normalizedStock = MarketSymbols.canonicalCode(stockCode)
        val quotes = LinkedHashMap<String, RealtimeQuote>(requestedCodes.size * 2)
        var warnings: ArrayList<String>? = null
        var recordCount = 0

        val len = body.length
        var pos = 0
        while (pos < len) {
            val symStart: Int
            if (isTencent) {
                val idx = body.indexOf("v_", pos)
                if (idx < 0) break
                symStart = idx + 2
            } else {
                val idx = body.indexOf("var", pos)
                if (idx < 0) break
                var p = idx + 3
                if (p >= len || !body[p].isWhitespace()) {
                    pos = idx + 3
                    continue
                }
                while (p < len && body[p].isWhitespace()) p++
                if (!body.regionMatches(p, "hq_str_", 0, 7)) {
                    pos = idx + 3
                    continue
                }
                symStart = p + 7
            }

            var symEnd = symStart
            while (symEnd < len && isAsciiAlnum(body[symEnd])) symEnd++
            if (symEnd == symStart) {
                pos = symStart
                continue
            }

            var p = symEnd
            while (p < len && body[p].isWhitespace()) p++
            if (p >= len || body[p] != '=') {
                pos = symEnd
                continue
            }
            p++
            while (p < len && body[p].isWhitespace()) p++
            if (p >= len || body[p] != '"') {
                pos = p
                continue
            }
            val valStart = p + 1
            val valEnd = body.indexOf('"', valStart)
            if (valEnd < 0) break
            pos = valEnd + 1

            recordCount++
            val providerSymbol = body.substring(symStart, symEnd)
            val canonical = try {
                MarketSymbols.canonicalFromProviderSymbol(providerSymbol)
            } catch (error: IllegalArgumentException) {
                if (warnings == null) warnings = ArrayList(2)
                warnings.add("$name symbol $providerSymbol ignored: ${error.message}")
                continue
            }
            val isRequested = if (normalizedRequestedSet != null) {
                canonical in normalizedRequestedSet
            } else {
                canonical == req0 || canonical == req1
            }
            if (!isRequested) continue
            if (quotes.containsKey(canonical)) continue

            val payloadSrc: String
            val pStart: Int
            val pEnd: Int
            if (!isTencent && hasBackslash(body, valStart, valEnd)) {
                payloadSrc = decodeSinaEscapes(body.substring(valStart, valEnd))
                pStart = 0
                pEnd = payloadSrc.length
            } else {
                payloadSrc = body
                pStart = valStart
                pEnd = valEnd
            }

            val quoteWarnings = warnings ?: ArrayList(2)
            val warnCountBefore = quoteWarnings.size
            val quote = parseQuoteDirect(
                src = payloadSrc,
                start = pStart,
                end = pEnd,
                separator = separator,
                canonical = canonical,
                requiredPreClose = canonical == normalizedStock,
                source = source,
                fetchedAtMillis = fetchedAtMillis,
                priceIndex = priceIndex,
                preCloseIndex = preCloseIndex,
                openIndex = openIndex,
                highIndex = highIndex,
                lowIndex = lowIndex,
                volumeIndex = volumeIndex,
                amountIndex = amountIndex,
                sourceName = name,
                warnings = quoteWarnings
            )
            if (quoteWarnings.size > warnCountBefore && warnings == null) warnings = quoteWarnings
            if (quote != null) quotes[canonical] = quote
        }

        if (recordCount == 0) {
            if (warnings == null) warnings = ArrayList(1)
            warnings.add("$name returned no recognizable quote records")
        }
        return ParsedRealtimePayload(quotes, warnings ?: emptyList())
    }

    /**
     * Scans delimited fields up to `maxIndex` (37 for Tencent, 9 for Sina) directly in-place
     * without allocating a `split()` list of 50–80 field strings.
     */
    private fun parseQuoteDirect(
        src: String,
        start: Int,
        end: Int,
        separator: Char,
        canonical: String,
        requiredPreClose: Boolean,
        source: MarketDataSource,
        fetchedAtMillis: Long,
        priceIndex: Int,
        preCloseIndex: Int,
        openIndex: Int,
        highIndex: Int,
        lowIndex: Int,
        volumeIndex: Int,
        amountIndex: Int,
        sourceName: String,
        warnings: MutableList<String>
    ): RealtimeQuote? {
        val maxNeeded = maxOf(1, priceIndex, preCloseIndex, openIndex, highIndex, lowIndex, volumeIndex, amountIndex)
        var nameStr: String? = null
        var price = Double.NaN
        var preClose: Double? = null
        var open: Double? = null
        var high: Double? = null
        var low: Double? = null
        var volume: Double? = null
        var amount: Double? = null
        var dirtyOptional = false

        var fieldIdx = 0
        var fStart = start
        var i = start
        while (i <= end) {
            if (i == end || src[i] == separator) {
                val fEnd = i
                if (fieldIdx == 1) {
                    nameStr = trimmedOrNull(src, fStart, fEnd)
                }
                if (fieldIdx == priceIndex) {
                    price = parsePositive(src, fStart, fEnd)
                }
                if (fieldIdx == preCloseIndex) {
                    val v = parsePositive(src, fStart, fEnd)
                    preClose = if (v.isFinite()) v else null
                }
                if (fieldIdx == openIndex) {
                    val r = parseOptionalNonNegative(src, fStart, fEnd, "open", canonical, sourceName, warnings)
                    if (r.isNaN()) dirtyOptional = true else if (r >= 0.0) open = r
                }
                if (fieldIdx == highIndex) {
                    val r = parseOptionalNonNegative(src, fStart, fEnd, "high", canonical, sourceName, warnings)
                    if (r.isNaN()) dirtyOptional = true else if (r >= 0.0) high = r
                }
                if (fieldIdx == lowIndex) {
                    val r = parseOptionalNonNegative(src, fStart, fEnd, "low", canonical, sourceName, warnings)
                    if (r.isNaN()) dirtyOptional = true else if (r >= 0.0) low = r
                }
                if (fieldIdx == volumeIndex) {
                    val r = parseOptionalNonNegative(src, fStart, fEnd, "volume", canonical, sourceName, warnings)
                    if (r.isNaN()) dirtyOptional = true else if (r >= 0.0) volume = r
                }
                if (fieldIdx == amountIndex) {
                    val r = parseOptionalNonNegative(src, fStart, fEnd, "amount", canonical, sourceName, warnings)
                    if (r.isNaN()) dirtyOptional = true else if (r >= 0.0) amount = r
                }
                if (fieldIdx >= maxNeeded) break
                fieldIdx++
                fStart = i + 1
            }
            i++
        }

        if (!price.isFinite() || (requiredPreClose && preClose == null)) {
            warnings += "$sourceName $canonical has invalid price/previous close"
            return null
        }
        if (dirtyOptional) return null

        return try {
            RealtimeQuote(
                code = canonical,
                name = nameStr,
                price = price,
                preClose = preClose,
                open = open,
                high = high,
                low = low,
                volume = volume,
                amount = amount,
                source = source,
                fetchedAtMillis = fetchedAtMillis
            )
        } catch (error: IllegalArgumentException) {
            warnings += "$sourceName $canonical rejected as dirty: ${error.message}"
            null
        }
    }

    private fun parsePositive(src: String, start: Int, end: Int): Double {
        val v = FastParsers.parseDoubleSlice(src, start, end)
        return if (v.isFinite() && v > 0.0) v else Double.NaN
    }

    /** Returns -1.0 when field is blank, >= 0.0 when valid, or Double.NaN when dirty (and records warning). */
    private fun parseOptionalNonNegative(
        src: String,
        start: Int,
        end: Int,
        field: String,
        code: String,
        sourceName: String,
        warnings: MutableList<String>
    ): Double {
        var s = start
        var e = end
        while (s < e && src[s] <= ' ') s++
        while (e > s && src[e - 1] <= ' ') e--
        if (s >= e) return -1.0
        val v = FastParsers.parseDoubleSlice(src, s, e)
        if (!v.isFinite() || v < 0.0) {
            warnings += "$sourceName $code has invalid $field"
            return Double.NaN
        }
        return v
    }

    private fun trimmedOrNull(src: String, start: Int, end: Int): String? {
        var s = start
        var e = end
        while (s < e && src[s] <= ' ') s++
        while (e > s && src[e - 1] <= ' ') e--
        return if (s >= e) null else src.substring(s, e)
    }

    private fun isAsciiAlnum(c: Char): Boolean =
        (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9')

    private fun hasBackslash(s: String, start: Int, end: Int): Boolean {
        for (i in start until end) if (s[i] == '\\') return true
        return false
    }

    private fun decodeSinaEscapes(value: String): String = value
        .replace("\\\"", "\"")
        .replace("\\\\", "\\")
}

class TencentRealtimeDataSource(
    private val transport: HttpTransport,
    private val clock: TimeProvider = SystemTimeProvider,
    private val timeoutMillis: Int = DEFAULT_REALTIME_TIMEOUT_MILLIS
) : RealtimeDataSource {
    override val source: MarketDataSource = MarketDataSource.TENCENT

    override fun fetch(request: RealtimeRequest): ProviderRealtimeResult {
        val stock = request.canonicalStockCode
        val index = request.canonicalIndexCode
        val requestedCodes = linkedSetOf(stock, index)
        val symbols = if (stock == index) {
            MarketSymbols.toTencentSymbol(stock)
        } else {
            MarketSymbols.toTencentSymbol(stock) + "," + MarketSymbols.toTencentSymbol(index)
        }
        val response = try {
            transport.get(
                HttpRequest(
                    url = "https://qt.gtimg.cn/q=$symbols",
                    headers = TENCENT_HEADERS,
                    connectTimeoutMillis = timeoutMillis,
                    readTimeoutMillis = timeoutMillis
                )
            )
        } catch (error: Exception) {
            throw MarketDataException("腾讯实时请求失败", error)
        }
        if (!response.isSuccessful) {
            throw MarketDataException("腾讯实时 HTTP ${response.statusCode}")
        }
        val fetchedAt = response.fetchedAtMillis.takeIf { it > 0L } ?: clock.nowMillis()
        val parsed = RealtimePayloadParsers.parseTencent(
            body = response.body,
            requestedCodes = requestedCodes,
            stockCode = stock,
            fetchedAtMillis = fetchedAt
        )
        if (parsed.quotesByCode.isEmpty()) {
            throw MarketDataException("腾讯实时返回空或脏数据")
        }
        return ProviderRealtimeResult(
            source = source,
            quotesByCode = parsed.quotesByCode,
            fetchedAtMillis = fetchedAt,
            warnings = parsed.warnings
        )
    }

    private companion object {
        val TENCENT_HEADERS = mapOf(
            "Referer" to "https://gu.qq.com/",
            "User-Agent" to "Mozilla/5.0 (Android)"
        )
    }
}

class SinaRealtimeDataSource(
    private val transport: HttpTransport,
    private val clock: TimeProvider = SystemTimeProvider,
    private val timeoutMillis: Int = DEFAULT_REALTIME_TIMEOUT_MILLIS
) : RealtimeDataSource {
    override val source: MarketDataSource = MarketDataSource.SINA

    override fun fetch(request: RealtimeRequest): ProviderRealtimeResult {
        val stock = request.canonicalStockCode
        val index = request.canonicalIndexCode
        val requestedCodes = linkedSetOf(stock, index)
        val symbols = if (stock == index) {
            MarketSymbols.toSinaSymbol(stock)
        } else {
            MarketSymbols.toSinaSymbol(stock) + "," + MarketSymbols.toSinaSymbol(index)
        }
        val response = try {
            transport.get(
                HttpRequest(
                    url = "https://hq.sinajs.cn/list=$symbols",
                    headers = SINA_HEADERS,
                    connectTimeoutMillis = timeoutMillis,
                    readTimeoutMillis = timeoutMillis
                )
            )
        } catch (error: Exception) {
            throw MarketDataException("新浪实时请求失败", error)
        }
        if (!response.isSuccessful) {
            throw MarketDataException("新浪实时 HTTP ${response.statusCode}")
        }
        val fetchedAt = response.fetchedAtMillis.takeIf { it > 0L } ?: clock.nowMillis()
        val parsed = RealtimePayloadParsers.parseSina(
            body = response.body,
            requestedCodes = requestedCodes,
            stockCode = stock,
            fetchedAtMillis = fetchedAt
        )
        if (parsed.quotesByCode.isEmpty()) {
            throw MarketDataException("新浪实时返回空或脏数据")
        }
        return ProviderRealtimeResult(
            source = source,
            quotesByCode = parsed.quotesByCode,
            fetchedAtMillis = fetchedAt,
            warnings = parsed.warnings
        )
    }

    private companion object {
        val SINA_HEADERS = mapOf(
            "Referer" to "https://finance.sina.com.cn",
            "User-Agent" to "Mozilla/5.0 (Android)"
        )
    }
}

/** Tencent first, Sina second; stock and index may be completed by different sources. */
class FallbackRealtimeRepository(
    private val providers: List<RealtimeDataSource>,
    private val clock: TimeProvider = SystemTimeProvider
) : RealtimeQuoteRepository {
    init {
        require(providers.isNotEmpty()) { "at least one realtime provider is required" }
        require(providers.none { it.source == MarketDataSource.CACHE }) {
            "cache is not a realtime network provider"
        }
    }

    constructor(
        transport: HttpTransport,
        clock: TimeProvider = SystemTimeProvider,
        timeoutMillis: Int = DEFAULT_REALTIME_TIMEOUT_MILLIS
    ) : this(
        providers = listOf(
            TencentRealtimeDataSource(transport, clock, timeoutMillis),
            SinaRealtimeDataSource(transport, clock, timeoutMillis)
        ),
        clock = clock
    )

    override fun fetch(request: RealtimeRequest): RealtimeSnapshot {
        val stockCode = request.canonicalStockCode
        val indexCode = request.canonicalIndexCode
        var stock: RealtimeQuote? = null
        var index: RealtimeQuote? = null
        val diagnostics = ArrayList<SourceDiagnostic>(providers.size)

        for (provider in providers) {
            if (stock != null && index != null) break
            val startedAt = clock.nowMillis()
            try {
                val result = provider.fetch(request)
                require(result.source == provider.source) { "provider source mismatch" }
                val quotes = result.canonicalQuotesByCode
                if (stock == null) stock = quotes[stockCode]
                if (index == null) index = quotes[indexCode]
                val found = (if (stock?.source == provider.source) 1 else 0) +
                    (if (index?.source == provider.source) 1 else 0)
                val status = when {
                    found >= 2 -> SourceAttemptStatus.SUCCESS
                    found == 1 -> SourceAttemptStatus.PARTIAL
                    else -> SourceAttemptStatus.EMPTY
                }
                diagnostics += SourceDiagnostic(
                    source = provider.source,
                    status = status,
                    message = result.warnings.joinToString("; ").ifBlank { "响应已解析" },
                    attemptedAtMillis = startedAt,
                    elapsedMillis = (clock.nowMillis() - startedAt).coerceAtLeast(0L)
                )
            } catch (error: Exception) {
                diagnostics += SourceDiagnostic(
                    source = provider.source,
                    status = SourceAttemptStatus.FAILED,
                    message = error.message ?: error::class.java.simpleName,
                    attemptedAtMillis = startedAt,
                    elapsedMillis = (clock.nowMillis() - startedAt).coerceAtLeast(0L)
                )
            }
        }

        if (stock == null) {
            throw RealtimeUnavailableException(
                message = "个股实时行情不可用: $stockCode",
                diagnostics = diagnostics
            )
        }
        val fetchedAt = maxOf(stock.fetchedAtMillis, index?.fetchedAtMillis ?: 0L)
        return RealtimeSnapshot(
            stock = stock,
            index = index,
            stockSource = stock.source,
            indexSource = index?.source,
            fetchedAtMillis = fetchedAt,
            diagnostics = diagnostics
        )
    }
}
