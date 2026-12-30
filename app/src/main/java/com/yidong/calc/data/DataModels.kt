package com.yidong.calc.data

/**
 * Public data contract for the local market-data layer.
 *
 * The calculation engine should consume [HistoricalSeries.completedBars] only.
 * [HistoricalSeries.asOfDateBar] is deliberately kept separate so an
 * intraday Tencent candle can never silently become a completed daily bar.
 */
enum class MarketDataSource(val displayName: String) {
    TENCENT("腾讯"),
    SINA("新浪"),
    CACHE("缓存")
}

enum class PriceAdjustment(
    val responseKey: String,
    val queryArgument: String?
) {
    /** Stock history used by the Python core: forward-adjusted prices. */
    QFQ(responseKey = "qfqday", queryArgument = "qfq"),

    /**
     * Index history used by the Python core: ordinary, unadjusted daily bars.
     * Tencent still requires an explicit sixth parameter; omitting it returns
     * code=1 / bad params for index symbols such as sh000001.
     */
    NONE(responseKey = "day", queryArgument = "none")
}

enum class SourceAttemptStatus {
    SUCCESS,
    PARTIAL,
    EMPTY,
    FAILED
}

data class SourceDiagnostic(
    val source: MarketDataSource,
    val status: SourceAttemptStatus,
    val message: String,
    val attemptedAtMillis: Long,
    val elapsedMillis: Long = 0L
)

data class RealtimeRequest(
    val stockCode: String,
    val indexCode: String
) {
    val canonicalStockCode: String
    val canonicalIndexCode: String

    init {
        require(stockCode.isNotBlank()) { "stockCode must not be blank" }
        require(indexCode.isNotBlank()) { "indexCode must not be blank" }
        canonicalStockCode = MarketSymbols.canonicalCode(stockCode)
        canonicalIndexCode = MarketSymbols.canonicalIndexCode(indexCode)
    }
}

data class HistoricalRequest(
    val code: String,
    val adjustment: PriceAdjustment,
    val asOfDateYmd: String,
    val limit: Int = 120,
    /**
     * The default protects the engine from an accidentally short history.
     * A caller handling a newly listed stock may explicitly lower this value.
     */
    val minimumCompletedBars: Int = 31,
    /**
     * Keep the row whose date equals [asOfDateYmd] out of completed bars.
     * This should remain true while the market is open.
     */
    val isolateAsOfDateBar: Boolean = true
) {
    val canonicalCode: String
    val normalizedAsOfDateYmd: String

    init {
        require(code.isNotBlank()) { "code must not be blank" }
        require(limit > 0) { "limit must be positive" }
        require(minimumCompletedBars >= 0) { "minimumCompletedBars must not be negative" }
        canonicalCode = MarketSymbols.canonicalCode(code)
        normalizedAsOfDateYmd = DateTokens.normalize(asOfDateYmd)
    }
}

data class RealtimeQuote(
    val code: String,
    val name: String?,
    val price: Double,
    val preClose: Double?,
    val open: Double?,
    val high: Double?,
    val low: Double?,
    val volume: Double?,
    val amount: Double?,
    val source: MarketDataSource,
    val fetchedAtMillis: Long
) {
    val canonicalCode: String

    init {
        canonicalCode = MarketSymbols.canonicalCode(code)
        require(price.isFinite() && price > 0.0) { "price must be finite and positive" }
        require(preClose == null || (preClose.isFinite() && preClose > 0.0)) {
            "preClose must be finite and positive when present"
        }
        require(open == null || (open.isFinite() && open >= 0.0)) { "open is dirty" }
        require(high == null || (high.isFinite() && high >= 0.0)) { "high is dirty" }
        require(low == null || (low.isFinite() && low >= 0.0)) { "low is dirty" }
        require(volume == null || (volume.isFinite() && volume >= 0.0)) { "volume is dirty" }
        require(amount == null || (amount.isFinite() && amount >= 0.0)) { "amount is dirty" }
        require(fetchedAtMillis >= 0L) { "fetchedAtMillis must not be negative" }
        if (high != null && low != null) {
            require(high >= low) { "high must not be below low" }
        }
    }
}

data class DailyBar(
    val dateYmd: String,
    val open: Double,
    val close: Double,
    val high: Double,
    val low: Double,
    val volume: Double? = null,
    val amount: Double? = null
) {
    val normalizedDateYmd: String

    init {
        normalizedDateYmd = DateTokens.normalize(dateYmd)
        require(open.isFinite() && open > 0.0) { "open must be finite and positive" }
        require(close.isFinite() && close > 0.0) { "close must be finite and positive" }
        require(high.isFinite() && high > 0.0) { "high must be finite and positive" }
        require(low.isFinite() && low > 0.0) { "low must be finite and positive" }
        require(high >= low) { "high must not be below low" }
        require(open in low..high) { "open must be within low/high" }
        require(close in low..high) { "close must be within low/high" }
        require(volume == null || (volume.isFinite() && volume >= 0.0)) { "volume is dirty" }
        require(amount == null || (amount.isFinite() && amount >= 0.0)) { "amount is dirty" }
    }
}

data class HistoricalSeries(
    val code: String,
    val adjustment: PriceAdjustment,
    val asOfDateYmd: String,
    val completedBars: List<DailyBar>,
    /** The same-date row removed by the isolation policy, if the source returned one. */
    val asOfDateBar: DailyBar?,
    val source: MarketDataSource,
    val fetchedAtMillis: Long,
    val isolateAsOfDateBar: Boolean = true,
    val diagnostics: List<SourceDiagnostic> = emptyList()
) {
    val canonicalCode: String
    val normalizedAsOfDateYmd: String

    init {
        canonicalCode = MarketSymbols.canonicalCode(code)
        normalizedAsOfDateYmd = DateTokens.normalize(asOfDateYmd)
        require(fetchedAtMillis >= 0L) { "fetchedAtMillis must not be negative" }
        val count = completedBars.size
        var prevDate: String? = null
        for (i in 0 until count) {
            val date = completedBars[i].normalizedDateYmd
            if (prevDate != null && prevDate >= date) {
                throw IllegalArgumentException("completedBars must be strictly ascending")
            }
            if (isolateAsOfDateBar && date == normalizedAsOfDateYmd) {
                throw IllegalArgumentException("as-of-date bar must not be mixed into completedBars")
            }
            prevDate = date
        }
    }
}

data class ProviderRealtimeResult(
    val source: MarketDataSource,
    val quotesByCode: Map<String, RealtimeQuote>,
    val fetchedAtMillis: Long,
    val warnings: List<String> = emptyList()
) {
    init {
        require(source != MarketDataSource.CACHE) { "provider result must identify a network source" }
        require(fetchedAtMillis >= 0L) { "fetchedAtMillis must not be negative" }
    }

    val canonicalQuotesByCode: Map<String, RealtimeQuote>
        get() = quotesByCode.entries.associate { (key, value) ->
            MarketSymbols.canonicalCode(key) to value
        }
}

data class RealtimeSnapshot(
    val stock: RealtimeQuote,
    val index: RealtimeQuote?,
    val stockSource: MarketDataSource,
    val indexSource: MarketDataSource?,
    val fetchedAtMillis: Long,
    val diagnostics: List<SourceDiagnostic>
) {
    init {
        require(stockSource == stock.source) { "stockSource must match stock.source" }
        require(index == null || indexSource == index.source) { "indexSource must match index.source" }
        require(fetchedAtMillis >= 0L) { "fetchedAtMillis must not be negative" }
    }
}

interface RealtimeDataSource {
    val source: MarketDataSource

    /** May return a partial map; the repository will use the backup source for missing symbols. */
    fun fetch(request: RealtimeRequest): ProviderRealtimeResult
}

interface RealtimeQuoteRepository {
    fun fetch(request: RealtimeRequest): RealtimeSnapshot
}

interface HistoricalDataSource {
    val source: MarketDataSource

    fun fetch(request: HistoricalRequest): HistoricalSeries
}

data class IntradayPoint(
    val timeHhmm: String,
    val price: Double,
    val avgPrice: Double? = null
) {
    init {
        require(price.isFinite() && price > 0.0) { "intraday price must be finite and positive" }
        require(avgPrice == null || (avgPrice.isFinite() && avgPrice > 0.0)) { "intraday avgPrice is dirty" }
    }
}

data class IntradaySeries(
    val code: String,
    val tradeDateYmd: String,
    val preClose: Double,
    val sourceName: String,
    val points: List<IntradayPoint>,
    val fetchedAtMillis: Long
) {
    init {
        MarketSymbols.canonicalCode(code)
        DateTokens.normalize(tradeDateYmd)
        require(preClose.isFinite() && preClose > 0.0) { "preClose must be finite and positive" }
        require(points.isNotEmpty()) { "intraday points must not be empty" }
        require(fetchedAtMillis >= 0L) { "fetchedAtMillis must not be negative" }
    }
}

interface IntradayDataSource {
    fun fetch(code: String, fallbackPreClose: Double): IntradaySeries
}

open class MarketDataException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class RealtimeUnavailableException(
    message: String,
    val diagnostics: List<SourceDiagnostic>,
    cause: Throwable? = null
) : MarketDataException(message, cause)

class HistoricalDataException(message: String, cause: Throwable? = null) : MarketDataException(message, cause)
