package com.yidong.calc.ui

import android.content.Context
import com.yidong.calc.data.CalendarCoverageException
import com.yidong.calc.data.DailyBar as DataDailyBar
import com.yidong.calc.data.FallbackIntradayDataSource
import com.yidong.calc.data.FallbackRealtimeRepository
import com.yidong.calc.data.HistoricalDataSource
import com.yidong.calc.data.HistoricalRequest
import com.yidong.calc.data.HistoricalSeries
import com.yidong.calc.data.IntradayDataSource
import com.yidong.calc.data.IntradaySeries
import com.yidong.calc.data.JavaNetHttpTransport
import com.yidong.calc.data.MarketDataException
import com.yidong.calc.data.MarketDataSource
import com.yidong.calc.data.MarketSymbols
import com.yidong.calc.data.PriceAdjustment
import com.yidong.calc.data.RealtimeQuoteRepository
import com.yidong.calc.data.RealtimeRequest
import com.yidong.calc.data.RealtimeSnapshot
import com.yidong.calc.data.TencentDailyDataSource
import com.yidong.calc.data.TradingCalendarJson
import com.yidong.calc.data.TradingCalendarSource
import com.yidong.calc.engine.DailyBar as EngineDailyBar
import com.yidong.calc.engine.IndexRealtimeQuote as EngineIndexRealtimeQuote
import com.yidong.calc.engine.RealtimeQuote as EngineRealtimeQuote
import com.yidong.calc.engine.YidongConventions
import com.yidong.calc.engine.YidongEngine
import com.yidong.calc.engine.YidongInput
import com.yidong.calc.engine.YidongReportFormatter
import java.io.File
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val CALENDAR_ASSET = "trade_calendar.json"
private const val HISTORY_LIMIT = 120
private const val MIN_INDEX_HISTORY = 31
private const val HISTORY_CACHE_MAX_ENTRIES = 64
private const val DISK_CACHE_MAX_FILES = 32

/** Loads the build-time trading calendar bundled in the APK. */
class AndroidAssetTradingCalendarSource(context: Context) : TradingCalendarSource {
    private val appContext = context.applicationContext

    override fun load(): com.yidong.calc.data.TradingCalendar {
        val json = appContext.assets.open(CALENDAR_ASSET).bufferedReader(Charsets.UTF_8).use {
            it.readText()
        }
        return TradingCalendarJson.parse(json)
    }
}

data class MarketEvaluationDate(
    val asOfDateYmd: String,
    val isolateAsOfDateBar: Boolean,
    val allowRealtime: Boolean,
    val targetDateYmd: String = asOfDateYmd,
)

/** Shanghai-market date policy; deliberately independent from the phone's configured timezone. */
object MarketSessionPolicy {
    private val shanghaiZone = ZoneId.of("Asia/Shanghai")
    private val ymd = DateTimeFormatter.BASIC_ISO_DATE
    private val realtimeStart = LocalTime.of(9, 15)
    private val boardCutoff = LocalTime.of(15, 0)
    private val dailyCloseReady = LocalTime.of(15, 30)
    private val nextSessionStart = LocalTime.of(15, 31)

    /** Forecast dates change at the market close, independently of daily-feed readiness. */
    fun boardStartDate(
        calendar: com.yidong.calc.data.TradingCalendar,
        requestedAtEpochMillis: Long,
    ): String {
        val now = Instant.ofEpochMilli(requestedAtEpochMillis).atZone(shanghaiZone)
        val date = now.toLocalDate().format(ymd)
        calendar.requireCoveredThrough(date)
        if (calendar.isOpenNormalized(date) && now.toLocalTime() < boardCutoff) return date
        return calendar.firstOpenAfter(date)
            ?: now.toLocalDate().plusDays(1).format(ymd)
    }

    fun evaluationDate(
        calendar: com.yidong.calc.data.TradingCalendar,
        requestedAtEpochMillis: Long,
    ): MarketEvaluationDate {
        val now = Instant.ofEpochMilli(requestedAtEpochMillis).atZone(shanghaiZone)
        val currentDate = now.toLocalDate().format(ymd)
        calendar.requireCoveredThrough(currentDate)

        val isOpenToday = calendar.isOpenNormalized(currentDate)
        val currentTime = now.toLocalTime()
        if (isOpenToday && currentTime < realtimeStart) {
            val previous = calendar.lastOpenBefore(currentDate)
                ?: throw CalendarCoverageException("交易日历缺少 $currentDate 之前的交易日")
            return MarketEvaluationDate(
                asOfDateYmd = previous,
                isolateAsOfDateBar = false,
                allowRealtime = false,
                targetDateYmd = currentDate,
            )
        }

        val asOfDate = calendar.lastOpenOnOrBefore(currentDate)
            ?: throw CalendarCoverageException("交易日历无法定位 $currentDate 的最近交易日")
        val isolate = isOpenToday && currentTime < dailyCloseReady
        val targetDate = if (!isOpenToday || currentTime >= nextSessionStart) {
            calendar.firstOpenAfter(currentDate) ?: asOfDate
        } else {
            asOfDate
        }
        return MarketEvaluationDate(
            asOfDateYmd = asOfDate,
            isolateAsOfDateBar = isolate,
            allowRealtime = isOpenToday,
            targetDateYmd = targetDate,
        )
    }

    /** Combined evaluation + board-start computation with a single Instant->ZonedDateTime conversion. */
    internal fun resolveSession(
        calendar: com.yidong.calc.data.TradingCalendar,
        requestedAtEpochMillis: Long,
    ): Pair<MarketEvaluationDate, String> {
        val now = Instant.ofEpochMilli(requestedAtEpochMillis).atZone(shanghaiZone)
        val localDate = now.toLocalDate()
        val currentDate = formatYmd(localDate.year, localDate.monthValue, localDate.dayOfMonth)
        calendar.requireCoveredThrough(currentDate)

        val isOpenToday = calendar.isOpenNormalized(currentDate)
        val currentTime = now.toLocalTime()
        val boardStart = if (isOpenToday && currentTime < boardCutoff) {
            currentDate
        } else {
            calendar.firstOpenAfter(currentDate)
                ?: localDate.plusDays(1).let { formatYmd(it.year, it.monthValue, it.dayOfMonth) }
        }
        val evaluation = if (isOpenToday && currentTime < realtimeStart) {
            val previous = calendar.lastOpenBefore(currentDate)
                ?: throw CalendarCoverageException("交易日历缺少 $currentDate 之前的交易日")
            MarketEvaluationDate(
                asOfDateYmd = previous,
                isolateAsOfDateBar = false,
                allowRealtime = false,
                targetDateYmd = currentDate,
            )
        } else {
            val asOfDate = calendar.lastOpenOnOrBefore(currentDate)
                ?: throw CalendarCoverageException("交易日历无法定位 $currentDate 的最近交易日")
            val isolate = isOpenToday && currentTime < dailyCloseReady
            val targetDate = if (!isOpenToday || currentTime >= nextSessionStart) {
                calendar.firstOpenAfter(currentDate) ?: asOfDate
            } else {
                asOfDate
            }
            MarketEvaluationDate(
                asOfDateYmd = asOfDate,
                isolateAsOfDateBar = isolate,
                allowRealtime = isOpenToday,
                targetDateYmd = targetDate,
            )
        }
        return evaluation to boardStart
    }

    private fun formatYmd(year: Int, month: Int, day: Int): String {
        val b = ByteArray(8)
        b[0] = ('0'.code + year / 1000).toByte()
        b[1] = ('0'.code + (year / 100) % 10).toByte()
        b[2] = ('0'.code + (year / 10) % 10).toByte()
        b[3] = ('0'.code + year % 10).toByte()
        b[4] = ('0'.code + month / 10).toByte()
        b[5] = ('0'.code + month % 10).toByte()
        b[6] = ('0'.code + day / 10).toByte()
        b[7] = ('0'.code + day % 10).toByte()
        return String(b, Charsets.ISO_8859_1)
    }
}

/** Shared bounded daemon IO pool so concurrent stock/index/realtime/intraday fetches reuse threads cleanly. */
internal object MarketIoPool {
    private val threadId = AtomicInteger(1)
    val executor: ThreadPoolExecutor = ThreadPoolExecutor(
        4,
        4,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
    ) { runnable ->
        Thread(runnable, "yidong-io-${threadId.getAndIncrement()}").apply {
            isDaemon = true
        }
    }.apply {
        allowCoreThreadTimeOut(true)
    }
}

/**
 * Lightweight fail-closed disk cache in app-private cacheDir for finalized daily bars only.
 * Keyed by `(code, adjustment, asOfDateYmd, isolateAsOfDateBar)` so stale trading days
 * never bleed across sessions, and realtime quotes are never persisted.
 */
internal class DailyHistoryDiskCache(cacheRoot: File) {
    private val dir = File(cacheRoot, "yidong_hist_v1")

    fun get(
        code: String,
        adjustment: PriceAdjustment,
        asOfDateYmd: String,
        isolateAsOfDateBar: Boolean,
        minimumCompletedBars: Int,
    ): HistoricalSeries? {
        val file = fileFor(code, adjustment, asOfDateYmd, isolateAsOfDateBar)
        if (!file.isFile) return null
        return try {
            val lines = file.readLines(Charsets.UTF_8)
            if (lines.size < 2) return null
            val header = lines[0].split('|')
            if (header.size != 6 || header[0] != "v1") return null
            if (header[1] != code || header[2] != adjustment.name || header[3] != asOfDateYmd) return null
            if (header[4] != isolateAsOfDateBar.toString()) return null
            val source = MarketDataSource.valueOf(header[5])
            val bars = ArrayList<DataDailyBar>(lines.size - 1)
            for (i in 1 until lines.size) {
                val line = lines[i]
                if (line.isEmpty()) continue
                val parts = line.split(',')
                if (parts.size < 5) return null
                val vol = parts.getOrNull(5)?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()
                val amt = parts.getOrNull(6)?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()
                bars.add(
                    DataDailyBar(
                        dateYmd = parts[0],
                        open = parts[1].toDouble(),
                        close = parts[2].toDouble(),
                        high = parts[3].toDouble(),
                        low = parts[4].toDouble(),
                        volume = vol,
                        amount = amt,
                    ),
                )
            }
            if (bars.size < minimumCompletedBars) return null
            HistoricalSeries(
                code = code,
                adjustment = adjustment,
                asOfDateYmd = asOfDateYmd,
                completedBars = bars,
                asOfDateBar = null,
                source = source,
                fetchedAtMillis = file.lastModified().coerceAtLeast(0L),
                isolateAsOfDateBar = isolateAsOfDateBar,
            )
        } catch (_: Exception) {
            runCatching { file.delete() }
            null
        }
    }

    fun put(series: HistoricalSeries) {
        try {
            if (!dir.exists()) dir.mkdirs()
            val file = fileFor(
                series.canonicalCode,
                series.adjustment,
                series.normalizedAsOfDateYmd,
                series.isolateAsOfDateBar,
            )
            val tmp = File(dir, "${file.name}.tmp")
            val sb = StringBuilder(series.completedBars.size * 48 + 64)
            sb.append("v1|").append(series.canonicalCode).append('|')
                .append(series.adjustment.name).append('|')
                .append(series.normalizedAsOfDateYmd).append('|')
                .append(series.isolateAsOfDateBar).append('|')
                .append(series.source.name).append('\n')
            for (bar in series.completedBars) {
                sb.append(bar.normalizedDateYmd).append(',')
                    .append(bar.open).append(',')
                    .append(bar.close).append(',')
                    .append(bar.high).append(',')
                    .append(bar.low).append(',')
                bar.volume?.let { sb.append(it) }
                sb.append(',')
                bar.amount?.let { sb.append(it) }
                sb.append('\n')
            }
            tmp.writeText(sb.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(sb.toString(), Charsets.UTF_8)
                tmp.delete()
            }
            pruneIfNeeded(series.normalizedAsOfDateYmd)
        } catch (_: Exception) {
            // Disk cache is strictly opportunistic.
        }
    }

    private fun pruneIfNeeded(currentAsOfYmd: String) {
        val files = dir.listFiles() ?: return
        if (files.size <= DISK_CACHE_MAX_FILES) return
        val keep = ArrayList<File>(files.size)
        for (f in files) {
            if (!f.name.contains("_${currentAsOfYmd}_")) {
                f.delete()
            } else {
                keep.add(f)
            }
        }
        if (keep.size > DISK_CACHE_MAX_FILES) {
            keep.sortBy { it.lastModified() }
            for (i in 0 until keep.size - DISK_CACHE_MAX_FILES) {
                keep[i].delete()
            }
        }
    }

    private fun fileFor(
        code: String,
        adjustment: PriceAdjustment,
        asOfDateYmd: String,
        isolate: Boolean,
    ): File {
        val safeCode = code.replace('.', '_')
        return File(dir, "${safeCode}_${adjustment.name}_${asOfDateYmd}_${if (isolate) 1 else 0}.txt")
    }
}

/**
 * Full local pipeline: bundled calendar + direct market feeds + deterministic Kotlin engine.
 * No FC URL, cloud function, API token, or server-side calculation is involved.
 */
class LocalAnalysisController private constructor(
    private val calendarSource: TradingCalendarSource,
    private val realtimeRepository: RealtimeQuoteRepository,
    private val historicalDataSource: HistoricalDataSource,
    private val intradayDataSource: IntradayDataSource?,
    private val diskCache: DailyHistoryDiskCache?,
    private val parallelIo: Boolean,
) : AnalysisController {

    constructor(
        calendarSource: TradingCalendarSource,
        realtimeRepository: RealtimeQuoteRepository,
        historicalDataSource: HistoricalDataSource,
        intradayDataSource: IntradayDataSource? = null,
    ) : this(
        calendarSource = calendarSource,
        realtimeRepository = realtimeRepository,
        historicalDataSource = historicalDataSource,
        intradayDataSource = intradayDataSource,
        diskCache = null,
        parallelIo = historicalDataSource is TencentDailyDataSource,
    )

    constructor(context: Context) : this(
        calendarSource = AndroidAssetTradingCalendarSource(context),
        realtimeRepository = FallbackRealtimeRepository(JavaNetHttpTransport.shared),
        historicalDataSource = TencentDailyDataSource(JavaNetHttpTransport.shared),
        intradayDataSource = FallbackIntradayDataSource(JavaNetHttpTransport.shared),
        diskCache = DailyHistoryDiskCache(context.applicationContext.cacheDir),
        parallelIo = true,
    )

    private data class HistoryCacheKey(
        val code: String,
        val adjustment: PriceAdjustment,
        val asOfDateYmd: String,
        val isolateAsOfDateBar: Boolean,
    )

    private data class CachedSeries(
        val series: HistoricalSeries,
        val engineBars: List<EngineDailyBar>,
    )

    private val historyCacheLock = Any()
    private val historyCache = object : LinkedHashMap<HistoryCacheKey, CachedSeries>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<HistoryCacheKey, CachedSeries>?): Boolean =
            size > HISTORY_CACHE_MAX_ENTRIES
    }

    private val calendar by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { calendarSource.load() }

    /** Pre-loads the bundled trading calendar off the UI thread so the first query has zero startup penalty. */
    fun warmupCalendar() {
        calendar
    }

    override fun calculate(request: AnalysisRequest): AnalysisResult {
        return runPipeline(request)
    }

    /** Refreshes realtime quote + intraday minute chart, reusing finalized daily bars when available. */
    fun refresh(request: AnalysisRequest): AnalysisResult {
        return runPipeline(request)
    }

    private fun runPipeline(request: AnalysisRequest): AnalysisResult {
        return try {
            calculateLocal(request)
        } catch (error: CalendarCoverageException) {
            AnalysisResult.Unavailable(
                "本地交易日历覆盖不足：${error.message}。请更新应用内 trade_calendar.json。",
            )
        } catch (error: MarketDataException) {
            AnalysisResult.Failure(error.message ?: "本地行情获取失败", error)
        } catch (error: IllegalArgumentException) {
            AnalysisResult.Failure(error.message ?: "输入或行情数据无效", error)
        }
    }

    private fun calculateLocal(request: AnalysisRequest): AnalysisResult {
        val stockCode = MarketSymbols.canonicalCode(request.normalizedCode)
        val indexCode = YidongConventions.inferIndexCode(stockCode)
        val cal = calendar
        val (evaluation, boardStartDate) = MarketSessionPolicy.resolveSession(cal, request.requestedAtEpochMillis)

        val stockKey = HistoryCacheKey(stockCode, PriceAdjustment.QFQ, evaluation.asOfDateYmd, evaluation.isolateAsOfDateBar)
        val indexKey = HistoryCacheKey(indexCode, PriceAdjustment.NONE, evaluation.asOfDateYmd, evaluation.isolateAsOfDateBar)

        val cachedStock = lookupHistoryCache(stockKey, minimumCompletedBars = 1)
        val cachedIndex = lookupHistoryCache(indexKey, minimumCompletedBars = MIN_INDEX_HISTORY)

        // Intraday minute charts only exist for the active session, never for a future preview targetDate.
        val shouldFetchIntraday = intradayDataSource != null && evaluation.targetDateYmd == evaluation.asOfDateYmd

        val stockEntry: CachedSeries
        val indexEntry: CachedSeries
        val quoteSnapshot: RealtimeSnapshot?
        var prefetchedIntradaySeries: Future<IntradaySeries?>? = null
        var prefetchedIntradayRaw: Future<FallbackIntradayDataSource.PrimaryPrefetchResult>? = null

        val totalJobs = (if (cachedStock == null) 1 else 0) +
            (if (cachedIndex == null) 1 else 0) +
            1 +
            (if (shouldFetchIntraday) 1 else 0)

        if (parallelIo && totalJobs > 1) {
            val stockFuture: Future<CachedSeries>? = if (cachedStock == null) {
                MarketIoPool.executor.submit(Callable {
                    fetchAndCacheHistory(
                        key = stockKey,
                        minimumCompletedBars = 1,
                    )
                })
            } else {
                null
            }
            val indexFuture: Future<CachedSeries>? = if (cachedIndex == null) {
                MarketIoPool.executor.submit(Callable {
                    fetchAndCacheHistory(
                        key = indexKey,
                        minimumCompletedBars = MIN_INDEX_HISTORY,
                    )
                })
            } else {
                null
            }
            if (shouldFetchIntraday) {
                val cachedPreClose = cachedStock?.series?.completedBars?.lastOrNull()?.close
                val intradaySrc = intradayDataSource
                if (cachedPreClose != null && cachedPreClose > 0.0 && intradaySrc != null) {
                    prefetchedIntradaySeries = MarketIoPool.executor.submit(Callable {
                        fetchIntradayRawOrNull(intradaySrc, stockCode, cachedPreClose)
                    })
                } else if (intradaySrc is FallbackIntradayDataSource) {
                    prefetchedIntradayRaw = MarketIoPool.executor.submit(Callable {
                        intradaySrc.prefetchPrimaryRaw(stockCode)
                    })
                }
            }
            // Execute realtime on the caller thread while worker threads fetch history/intraday in parallel.
            quoteSnapshot = fetchRealtimeOrNull(stockCode, indexCode)
            stockEntry = cachedStock ?: unwrapFuture(stockFuture!!)
            indexEntry = cachedIndex ?: unwrapFuture(indexFuture!!)
        } else {
            stockEntry = cachedStock ?: fetchAndCacheHistory(stockKey, minimumCompletedBars = 1)
            indexEntry = cachedIndex ?: fetchAndCacheHistory(indexKey, minimumCompletedBars = MIN_INDEX_HISTORY)
            quoteSnapshot = fetchRealtimeOrNull(stockCode, indexCode)
        }

        val stockHistory = stockEntry.series
        val indexHistory = indexEntry.series

        val stockDailyLags = stockHistory.completedBars.lastOrNull()
            ?.let { it.normalizedDateYmd < evaluation.asOfDateYmd }
            ?: true
        val indexDailyLags = indexHistory.completedBars.lastOrNull()
            ?.let { it.normalizedDateYmd < evaluation.asOfDateYmd }
            ?: true
        val needsRealtime = stockDailyLags || indexDailyLags
        val realtimeForCalculation = quoteSnapshot?.takeIf { needsRealtime && evaluation.allowRealtime }
        val stockQuote = realtimeForCalculation?.stock?.takeIf { stockDailyLags }
        val indexQuote = realtimeForCalculation?.index

        val engineResult = YidongEngine.calculate(
            YidongInput(
                stockCode = stockCode,
                asOfDate = evaluation.asOfDateYmd,
                calendar = cal.engineCalendar,
                stockBars = stockEntry.engineBars,
                indexBars = indexEntry.engineBars,
                indexCode = indexCode,
                stockName = quoteSnapshot?.stock?.name,
                stockRealtime = stockQuote?.let {
                    EngineRealtimeQuote(
                        tradeDate = evaluation.asOfDateYmd,
                        price = it.price,
                        preClose = requireNotNull(it.preClose) { "个股实时行情缺少昨收" },
                        source = it.source.displayName,
                        fetchedAt = it.fetchedAtMillis.toString(),
                        open = it.open,
                        high = it.high,
                        low = it.low,
                    )
                },
                indexRealtime = indexQuote?.let {
                    EngineIndexRealtimeQuote(
                        tradeDate = evaluation.asOfDateYmd,
                        price = it.price,
                        source = it.source.displayName,
                        fetchedAt = it.fetchedAtMillis.toString(),
                    )
                },
                dailySourceLabel = "${indexHistory.source.displayName}日线",
                recentCloseSourceLabel = "${indexHistory.source.displayName}最近收盘",
                boardStartDate = boardStartDate,
                targetDate = evaluation.targetDateYmd,
            ),
        )
        engineResult.error?.let {
            prefetchedIntradaySeries?.cancel(true)
            prefetchedIntradayRaw?.cancel(true)
            return AnalysisResult.Failure(it)
        }

        val intraday = resolveIntraday(
            shouldFetch = shouldFetchIntraday && engineResult.baselineDate == null,
            stockCode = stockCode,
            fallbackPreClose = engineResult.preClose ?: quoteSnapshot?.stock?.preClose,
            expectedDateYmd = engineResult.today,
            prefetchedSeries = prefetchedIntradaySeries,
            prefetchedRaw = prefetchedIntradayRaw,
        )

        return AnalysisResult.Report(
            text = YidongReportFormatter.format(
                engineResult,
                includePricePercent = true,
                includeDodgeGuidance = true,
            ),
            generatedAtEpochMillis = System.currentTimeMillis(),
            dataStatus = dataStatus(
                stockHistory = stockHistory,
                indexHistory = indexHistory,
                stockQuoteSource = stockQuote?.source,
                indexQuoteSource = indexQuote?.source,
                needsRealtime = needsRealtime,
                targetToday = engineResult.today.takeIf { engineResult.baselineDate != null },
            ),
            structured = engineResult,
            intraday = intraday,
        )
    }

    private fun lookupHistoryCache(key: HistoryCacheKey, minimumCompletedBars: Int): CachedSeries? {
        synchronized(historyCacheLock) {
            val hit = historyCache[key]
            if (hit != null && hit.series.completedBars.size >= minimumCompletedBars) {
                return hit
            }
        }
        val fromDisk = diskCache?.get(
            code = key.code,
            adjustment = key.adjustment,
            asOfDateYmd = key.asOfDateYmd,
            isolateAsOfDateBar = key.isolateAsOfDateBar,
            minimumCompletedBars = minimumCompletedBars,
        ) ?: return null
        val entry = CachedSeries(fromDisk, fromDisk.toEngineBars())
        synchronized(historyCacheLock) {
            historyCache[key] = entry
        }
        return entry
    }

    private fun fetchAndCacheHistory(
        key: HistoryCacheKey,
        minimumCompletedBars: Int,
    ): CachedSeries {
        val series = historicalDataSource.fetch(
            HistoricalRequest(
                code = key.code,
                adjustment = key.adjustment,
                asOfDateYmd = key.asOfDateYmd,
                limit = HISTORY_LIMIT,
                minimumCompletedBars = minimumCompletedBars,
                isolateAsOfDateBar = key.isolateAsOfDateBar,
            ),
        )
        val entry = CachedSeries(series, series.toEngineBars())
        // Only cache finalized series: intraday isolated bars (< today) or complete after-close bars (== asOfDate).
        val isFinalized = key.isolateAsOfDateBar ||
            series.completedBars.lastOrNull()?.normalizedDateYmd == key.asOfDateYmd
        if (isFinalized) {
            synchronized(historyCacheLock) {
                historyCache[key] = entry
            }
            if (diskCache != null) {
                MarketIoPool.executor.execute { diskCache.put(series) }
            }
        }
        return entry
    }

    private fun resolveIntraday(
        shouldFetch: Boolean,
        stockCode: String,
        fallbackPreClose: Double?,
        expectedDateYmd: String?,
        prefetchedSeries: Future<IntradaySeries?>?,
        prefetchedRaw: Future<FallbackIntradayDataSource.PrimaryPrefetchResult>?,
    ): IntradaySeries? {
        if (!shouldFetch) {
            prefetchedSeries?.cancel(true)
            prefetchedRaw?.cancel(true)
            return null
        }
        val source = intradayDataSource ?: return null
        val preClose = fallbackPreClose?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val series = try {
            when {
                prefetchedSeries != null -> prefetchedSeries.get()
                prefetchedRaw != null && source is FallbackIntradayDataSource ->
                    source.finishPrefetched(stockCode, prefetchedRaw.get(), preClose)
                else -> source.fetch(stockCode, preClose)
            }
        } catch (_: Exception) {
            null
        } ?: return null
        return if (expectedDateYmd == null || series.tradeDateYmd == expectedDateYmd) series else null
    }

    private fun fetchIntradayRawOrNull(
        source: IntradayDataSource,
        stockCode: String,
        preClose: Double,
    ): IntradaySeries? = try {
        source.fetch(stockCode, preClose)
    } catch (_: Exception) {
        null
    }

    private fun <T> unwrapFuture(future: Future<T>): T {
        return try {
            future.get()
        } catch (error: ExecutionException) {
            throw (error.cause ?: error)
        }
    }

    private fun fetchRealtimeOrNull(stockCode: String, indexCode: String): RealtimeSnapshot? {
        return try {
            realtimeRepository.fetch(RealtimeRequest(stockCode, indexCode))
        } catch (_: MarketDataException) {
            null
        }
    }

    private fun HistoricalSeries.toEngineBars(): List<EngineDailyBar> {
        val bars = completedBars
        val count = bars.size
        val out = ArrayList<EngineDailyBar>(count)
        var prevClose: Double? = null
        for (i in 0 until count) {
            val bar = bars[i]
            out.add(
                EngineDailyBar(
                    tradeDate = bar.normalizedDateYmd,
                    close = bar.close,
                    preClose = prevClose,
                    open = bar.open,
                    high = bar.high,
                    low = bar.low,
                    volume = bar.volume,
                ),
            )
            prevClose = bar.close
        }
        return out
    }

    private fun dataStatus(
        stockHistory: HistoricalSeries,
        indexHistory: HistoricalSeries,
        stockQuoteSource: MarketDataSource?,
        indexQuoteSource: MarketDataSource?,
        needsRealtime: Boolean,
        targetToday: String? = null,
    ): String {
        val sb = StringBuilder(64)
        sb.append("本地引擎 · 个股").append(stockHistory.source.displayName)
            .append("日线 · 指数").append(indexHistory.source.displayName).append("日线")
        stockQuoteSource?.let { sb.append(" · 个股").append(it.displayName).append("实时") }
        indexQuoteSource?.let { sb.append(" · 指数").append(it.displayName).append("实时") }
        if (needsRealtime && stockQuoteSource == null && indexQuoteSource == null) {
            sb.append(" · 实时不可用·已降级")
        }
        if (targetToday != null) {
            sb.append(" · 测算日").append(targetToday)
        }
        return sb.toString()
    }
}
