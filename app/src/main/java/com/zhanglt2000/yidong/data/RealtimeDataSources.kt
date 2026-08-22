package com.zhanglt2000.yidong.data

private const val DEFAULT_REALTIME_TIMEOUT_MILLIS = 3_500

data class ParsedRealtimePayload(
    val quotesByCode: Map<String, RealtimeQuote>,
    val warnings: List<String>
)

/** Parsers for the deliberately small, undocumented text contracts exposed by both feeds. */
object RealtimePayloadParsers {
    private val tencentRecord = Regex("""v_([A-Za-z0-9]+)\s*=\s*"([^"]*)"\s*;?""")
    private val sinaRecord = Regex("""var\s+hq_str_([A-Za-z0-9]+)\s*=\s*"([^"]*)"\s*;?""")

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
            recordRegex = tencentRecord,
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
            recordRegex = sinaRecord,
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
        recordRegex: Regex,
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
        val normalizedRequested = requestedCodes.map(MarketSymbols::canonicalCode).toSet()
        val normalizedStock = MarketSymbols.canonicalCode(stockCode)
        val quotes = LinkedHashMap<String, RealtimeQuote>()
        val warnings = ArrayList<String>()
        var recordCount = 0

        for (match in recordRegex.findAll(body)) {
            recordCount++
            val providerSymbol = match.groupValues[1]
            val canonical = try {
                MarketSymbols.canonicalFromProviderSymbol(providerSymbol)
            } catch (error: IllegalArgumentException) {
                warnings += "$name symbol $providerSymbol ignored: ${error.message}"
                continue
            }
            if (canonical !in normalizedRequested) continue
            if (quotes.containsKey(canonical)) continue

            val record = if (separator == '~') {
                match.groupValues[2].split('~')
            } else {
                decodeSinaEscapes(match.groupValues[2]).split(',')
            }
            val quote = parseQuote(
                canonical = canonical,
                record = record,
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
                warnings = warnings
            )
            if (quote != null) quotes[canonical] = quote
        }

        if (recordCount == 0) warnings += "$name returned no recognizable quote records"
        return ParsedRealtimePayload(quotes, warnings)
    }

    private fun parseQuote(
        canonical: String,
        record: List<String>,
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
        val price = positive(record, priceIndex)
        val preClose = positiveOrNull(record, preCloseIndex)
        if (price == null || (requiredPreClose && preClose == null)) {
            warnings += "$sourceName $canonical has invalid price/previous close"
            return null
        }

        val optional = HashMap<String, Double?>()
        optional["open"] = optionalNumber(record, openIndex, "open", canonical, sourceName, warnings)
        optional["high"] = optionalNumber(record, highIndex, "high", canonical, sourceName, warnings)
        optional["low"] = optionalNumber(record, lowIndex, "low", canonical, sourceName, warnings)
        optional["volume"] = optionalNumber(record, volumeIndex, "volume", canonical, sourceName, warnings)
        optional["amount"] = optionalNumber(record, amountIndex, "amount", canonical, sourceName, warnings)

        // A non-empty dirty optional field is evidence that this record is not safe.
        // Empty fields are accepted because several feeds leave volume/amount empty
        // before the first trade.
        if (warnings.any { it.startsWith("$sourceName $canonical has invalid ") }) return null
        return try {
            RealtimeQuote(
                code = canonical,
                name = record.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() },
                price = price,
                preClose = preClose,
                open = optional["open"],
                high = optional["high"],
                low = optional["low"],
                volume = optional["volume"],
                amount = optional["amount"],
                source = source,
                fetchedAtMillis = fetchedAtMillis
            )
        } catch (error: IllegalArgumentException) {
            warnings += "$sourceName $canonical rejected as dirty: ${error.message}"
            null
        }
    }

    private fun positive(record: List<String>, index: Int): Double? {
        val value = positiveOrNull(record, index)
        return value
    }

    private fun positiveOrNull(record: List<String>, index: Int): Double? {
        val raw = record.getOrNull(index)?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val value = raw.toDoubleOrNull() ?: return null
        return value.takeIf { it.isFinite() && it > 0.0 }
    }

    private fun optionalNumber(
        record: List<String>,
        index: Int,
        field: String,
        code: String,
        sourceName: String,
        warnings: MutableList<String>
    ): Double? {
        val raw = record.getOrNull(index)?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val value = raw.toDoubleOrNull()
        if (value == null || !value.isFinite() || value < 0.0) {
            warnings += "$sourceName $code has invalid $field"
            return null
        }
        return value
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
        val requestedCodes = linkedSetOf(request.canonicalStockCode, request.canonicalIndexCode)
        val symbols = requestedCodes.joinToString(",") { MarketSymbols.toTencentSymbol(it) }
        val response = try {
            transport.get(
                HttpRequest(
                    url = "https://qt.gtimg.cn/q=$symbols",
                    headers = mapOf(
                        "Referer" to "https://gu.qq.com/",
                        "User-Agent" to "Mozilla/5.0 (Android)"
                    ),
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
            stockCode = request.canonicalStockCode,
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
}

class SinaRealtimeDataSource(
    private val transport: HttpTransport,
    private val clock: TimeProvider = SystemTimeProvider,
    private val timeoutMillis: Int = DEFAULT_REALTIME_TIMEOUT_MILLIS
) : RealtimeDataSource {
    override val source: MarketDataSource = MarketDataSource.SINA

    override fun fetch(request: RealtimeRequest): ProviderRealtimeResult {
        val requestedCodes = linkedSetOf(request.canonicalStockCode, request.canonicalIndexCode)
        val symbols = requestedCodes.joinToString(",") { MarketSymbols.toSinaSymbol(it) }
        val response = try {
            transport.get(
                HttpRequest(
                    url = "https://hq.sinajs.cn/list=$symbols",
                    headers = mapOf(
                        "Referer" to "https://finance.sina.com.cn",
                        "User-Agent" to "Mozilla/5.0 (Android)"
                    ),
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
            stockCode = request.canonicalStockCode,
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
        val diagnostics = ArrayList<SourceDiagnostic>()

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
        val fetchedAt = maxOf(stock!!.fetchedAtMillis, index?.fetchedAtMillis ?: 0L)
        return RealtimeSnapshot(
            stock = stock!!,
            index = index,
            stockSource = stock!!.source,
            indexSource = index?.source,
            fetchedAtMillis = fetchedAt,
            diagnostics = diagnostics
        )
    }
}
