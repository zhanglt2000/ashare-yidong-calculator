package com.yidong.calc.ui

import android.content.Context
import com.yidong.calc.data.CalendarCoverageException
import com.yidong.calc.data.HistoricalDataSource
import com.yidong.calc.data.HistoricalRequest
import com.yidong.calc.data.HistoricalSeries
import com.yidong.calc.data.JavaNetHttpTransport
import com.yidong.calc.data.MarketDataException
import com.yidong.calc.data.MarketDataSource
import com.yidong.calc.data.MarketSymbols
import com.yidong.calc.data.PriceAdjustment
import com.yidong.calc.data.RealtimeQuoteRepository
import com.yidong.calc.data.RealtimeRequest
import com.yidong.calc.data.RealtimeSnapshot
import com.yidong.calc.data.TradingCalendarJson
import com.yidong.calc.data.TradingCalendarSource
import com.yidong.calc.data.FallbackIntradayDataSource
import com.yidong.calc.data.FallbackRealtimeRepository
import com.yidong.calc.data.IntradayDataSource
import com.yidong.calc.data.IntradaySeries
import com.yidong.calc.data.TencentDailyDataSource
import com.yidong.calc.engine.DailyBar as EngineDailyBar
import com.yidong.calc.engine.IndexRealtimeQuote as EngineIndexRealtimeQuote
import com.yidong.calc.engine.RealtimeQuote as EngineRealtimeQuote
import com.yidong.calc.engine.TradingCalendar as EngineTradingCalendar
import com.yidong.calc.engine.YidongConventions
import com.yidong.calc.engine.YidongEngine
import com.yidong.calc.engine.YidongInput
import com.yidong.calc.engine.YidongReportFormatter
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val CALENDAR_ASSET = "trade_calendar.json"
private const val HISTORY_LIMIT = 120
private const val MIN_INDEX_HISTORY = 31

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
        if (calendar.isOpen(date) && now.toLocalTime() < LocalTime.of(15, 0)) return date
        // The engine will skip only the path if the future calendar is exhausted.
        return calendar.openDates.firstOrNull { it > date }
            ?: now.toLocalDate().plusDays(1).format(ymd)
    }

    fun evaluationDate(
        calendar: com.yidong.calc.data.TradingCalendar,
        requestedAtEpochMillis: Long,
    ): MarketEvaluationDate {
        val now = Instant.ofEpochMilli(requestedAtEpochMillis).atZone(shanghaiZone)
        val currentDate = now.toLocalDate().format(ymd)
        calendar.requireCoveredThrough(currentDate)

        val isOpenToday = calendar.isOpen(currentDate)
        val currentTime = now.toLocalTime()
        if (isOpenToday && currentTime < realtimeStart) {
            val previous = calendar.openDates.lastOrNull { it < currentDate }
                ?: throw CalendarCoverageException("交易日历缺少 $currentDate 之前的交易日")
            return MarketEvaluationDate(
                asOfDateYmd = previous,
                isolateAsOfDateBar = false,
                allowRealtime = false,
                targetDateYmd = currentDate,
            )
        }

        val asOfDate = calendar.openDates.lastOrNull { it <= currentDate }
            ?: throw CalendarCoverageException("交易日历无法定位 $currentDate 的最近交易日")
        val isolate = isOpenToday && currentTime < dailyCloseReady
        val targetDate = if (!isOpenToday || currentTime >= nextSessionStart) {
            calendar.openDates.firstOrNull { it > currentDate } ?: asOfDate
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
}

/**
 * Full local pipeline: bundled calendar + direct market feeds + deterministic Kotlin engine.
 * No FC URL, cloud function, API token, or server-side calculation is involved.
 */
class LocalAnalysisController(
    private val calendarSource: TradingCalendarSource,
    private val realtimeRepository: RealtimeQuoteRepository,
    private val historicalDataSource: HistoricalDataSource,
    private val intradayDataSource: IntradayDataSource? = null,
) : AnalysisController {

    constructor(context: Context) : this(
        calendarSource = AndroidAssetTradingCalendarSource(context),
        realtimeRepository = FallbackRealtimeRepository(JavaNetHttpTransport()),
        historicalDataSource = TencentDailyDataSource(JavaNetHttpTransport()),
        intradayDataSource = FallbackIntradayDataSource(JavaNetHttpTransport()),
    )

    private data class CachedHistories(
        val stockCode: String,
        val indexCode: String,
        val asOfDateYmd: String,
        val isolateAsOfDateBar: Boolean,
        val stockHistory: HistoricalSeries,
        val indexHistory: HistoricalSeries,
    )

    @Volatile
    private var lastHistories: CachedHistories? = null

    private val calendar by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { calendarSource.load() }

    override fun calculate(request: AnalysisRequest): AnalysisResult {
        return runPipeline(request, reuseHistory = false)
    }

    /** Refreshes realtime quote + intraday minute chart, reusing same-session daily bars when available. */
    fun refresh(request: AnalysisRequest): AnalysisResult {
        return runPipeline(request, reuseHistory = true)
    }

    private fun runPipeline(request: AnalysisRequest, reuseHistory: Boolean): AnalysisResult {
        return try {
            calculateLocal(request, reuseHistory)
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

    private fun calculateLocal(request: AnalysisRequest, reuseHistory: Boolean): AnalysisResult {
        val stockCode = MarketSymbols.canonicalCode(request.normalizedCode)
        val indexCode = YidongConventions.inferIndexCode(stockCode)
        val evaluation = MarketSessionPolicy.evaluationDate(calendar, request.requestedAtEpochMillis)

        val cached = if (reuseHistory) lastHistories else null
        val (stockHistory, indexHistory) = if (
            cached != null &&
            cached.stockCode == stockCode &&
            cached.indexCode == indexCode &&
            cached.asOfDateYmd == evaluation.asOfDateYmd &&
            cached.isolateAsOfDateBar == evaluation.isolateAsOfDateBar
        ) {
            cached.stockHistory to cached.indexHistory
        } else {
            val sHist = historicalDataSource.fetch(
                HistoricalRequest(
                    code = stockCode,
                    adjustment = PriceAdjustment.QFQ,
                    asOfDateYmd = evaluation.asOfDateYmd,
                    limit = HISTORY_LIMIT,
                    minimumCompletedBars = 1,
                    isolateAsOfDateBar = evaluation.isolateAsOfDateBar,
                ),
            )
            val iHist = historicalDataSource.fetch(
                HistoricalRequest(
                    code = indexCode,
                    adjustment = PriceAdjustment.NONE,
                    asOfDateYmd = evaluation.asOfDateYmd,
                    limit = HISTORY_LIMIT,
                    minimumCompletedBars = MIN_INDEX_HISTORY,
                    isolateAsOfDateBar = evaluation.isolateAsOfDateBar,
                ),
            )
            lastHistories = CachedHistories(
                stockCode = stockCode,
                indexCode = indexCode,
                asOfDateYmd = evaluation.asOfDateYmd,
                isolateAsOfDateBar = evaluation.isolateAsOfDateBar,
                stockHistory = sHist,
                indexHistory = iHist,
            )
            sHist to iHist
        }

        val stockDailyLags = stockHistory.completedBars.lastOrNull()
            ?.let { it.normalizedDateYmd < evaluation.asOfDateYmd }
            ?: true
        val indexDailyLags = indexHistory.completedBars.lastOrNull()
            ?.let { it.normalizedDateYmd < evaluation.asOfDateYmd }
            ?: true
        val needsRealtime = stockDailyLags || indexDailyLags
        // Fetch a quote snapshot even after the daily bars are complete so the
        // report can display the stock name. Its prices are only allowed into
        // the engine when the market-session policy actually needs realtime.
        val quoteSnapshot = fetchRealtimeOrNull(stockCode, indexCode)
        val realtimeForCalculation = quoteSnapshot?.takeIf { needsRealtime && evaluation.allowRealtime }
        val stockQuote = realtimeForCalculation?.stock?.takeIf { stockDailyLags }
        val indexQuote = realtimeForCalculation?.index

        val engineResult = YidongEngine.calculate(
            YidongInput(
                stockCode = stockCode,
                asOfDate = evaluation.asOfDateYmd,
                calendar = EngineTradingCalendar(calendar.openDates),
                stockBars = stockHistory.toEngineBars(),
                indexBars = indexHistory.toEngineBars(),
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
                boardStartDate = MarketSessionPolicy.boardStartDate(calendar, request.requestedAtEpochMillis),
                targetDate = evaluation.targetDateYmd,
            ),
        )
        engineResult.error?.let { return AnalysisResult.Failure(it) }

        val intraday = fetchIntradayOrNull(
            stockCode = stockCode,
            fallbackPreClose = engineResult.preClose ?: quoteSnapshot?.stock?.preClose,
            expectedDateYmd = engineResult.today,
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

    private fun fetchIntradayOrNull(
        stockCode: String,
        fallbackPreClose: Double?,
        expectedDateYmd: String?,
    ): IntradaySeries? {
        val source = intradayDataSource ?: return null
        val preClose = fallbackPreClose?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        return try {
            val series = source.fetch(stockCode, preClose)
            if (expectedDateYmd == null || series.tradeDateYmd == expectedDateYmd) series else null
        } catch (_: Exception) {
            null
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
        return completedBars.mapIndexed { index, bar ->
            EngineDailyBar(
                tradeDate = bar.normalizedDateYmd,
                close = bar.close,
                preClose = completedBars.getOrNull(index - 1)?.close,
                open = bar.open,
                high = bar.high,
                low = bar.low,
                volume = bar.volume,
            )
        }
    }

    private fun dataStatus(
        stockHistory: HistoricalSeries,
        indexHistory: HistoricalSeries,
        stockQuoteSource: MarketDataSource?,
        indexQuoteSource: MarketDataSource?,
        needsRealtime: Boolean,
        targetToday: String? = null,
    ): String {
        val parts = linkedSetOf(
            "本地引擎",
            "个股${stockHistory.source.displayName}日线",
            "指数${indexHistory.source.displayName}日线",
        )
        stockQuoteSource?.let { parts += "个股${it.displayName}实时" }
        indexQuoteSource?.let { parts += "指数${it.displayName}实时" }
        if (needsRealtime && stockQuoteSource == null && indexQuoteSource == null) {
            parts += "实时不可用·已降级"
        }
        if (targetToday != null) {
            parts += "测算日$targetToday"
        }
        return parts.joinToString(" · ")
    }
}
