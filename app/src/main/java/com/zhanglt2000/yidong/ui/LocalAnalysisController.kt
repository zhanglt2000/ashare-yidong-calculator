package com.zhanglt2000.yidong.ui

import android.content.Context
import com.zhanglt2000.yidong.data.CalendarCoverageException
import com.zhanglt2000.yidong.data.HistoricalDataSource
import com.zhanglt2000.yidong.data.HistoricalRequest
import com.zhanglt2000.yidong.data.HistoricalSeries
import com.zhanglt2000.yidong.data.JavaNetHttpTransport
import com.zhanglt2000.yidong.data.MarketDataException
import com.zhanglt2000.yidong.data.MarketSymbols
import com.zhanglt2000.yidong.data.PriceAdjustment
import com.zhanglt2000.yidong.data.RealtimeQuoteRepository
import com.zhanglt2000.yidong.data.RealtimeRequest
import com.zhanglt2000.yidong.data.RealtimeSnapshot
import com.zhanglt2000.yidong.data.TradingCalendarJson
import com.zhanglt2000.yidong.data.TradingCalendarSource
import com.zhanglt2000.yidong.data.FallbackRealtimeRepository
import com.zhanglt2000.yidong.data.TencentDailyDataSource
import com.zhanglt2000.yidong.engine.DailyBar as EngineDailyBar
import com.zhanglt2000.yidong.engine.IndexRealtimeQuote as EngineIndexRealtimeQuote
import com.zhanglt2000.yidong.engine.RealtimeQuote as EngineRealtimeQuote
import com.zhanglt2000.yidong.engine.TradingCalendar as EngineTradingCalendar
import com.zhanglt2000.yidong.engine.YidongConventions
import com.zhanglt2000.yidong.engine.YidongEngine
import com.zhanglt2000.yidong.engine.YidongInput
import com.zhanglt2000.yidong.engine.YidongReportFormatter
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

    override fun load(): com.zhanglt2000.yidong.data.TradingCalendar {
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
)

/** Shanghai-market date policy; deliberately independent from the phone's configured timezone. */
object MarketSessionPolicy {
    private val shanghaiZone = ZoneId.of("Asia/Shanghai")
    private val ymd = DateTimeFormatter.BASIC_ISO_DATE
    private val realtimeStart = LocalTime.of(9, 15)
    private val dailyCloseReady = LocalTime.of(15, 30)

    /** Forecast dates change at the market close, independently of daily-feed readiness. */
    fun boardStartDate(
        calendar: com.zhanglt2000.yidong.data.TradingCalendar,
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
        calendar: com.zhanglt2000.yidong.data.TradingCalendar,
        requestedAtEpochMillis: Long,
    ): MarketEvaluationDate {
        val now = Instant.ofEpochMilli(requestedAtEpochMillis).atZone(shanghaiZone)
        val currentDate = now.toLocalDate().format(ymd)
        calendar.requireCoveredThrough(currentDate)

        val isOpenToday = calendar.isOpen(currentDate)
        if (isOpenToday && now.toLocalTime() < realtimeStart) {
            val previous = calendar.openDates.lastOrNull { it < currentDate }
                ?: throw CalendarCoverageException("交易日历缺少 $currentDate 之前的交易日")
            return MarketEvaluationDate(
                asOfDateYmd = previous,
                isolateAsOfDateBar = false,
                allowRealtime = false,
            )
        }

        val asOfDate = calendar.openDates.lastOrNull { it <= currentDate }
            ?: throw CalendarCoverageException("交易日历无法定位 $currentDate 的最近交易日")
        val isolate = isOpenToday && now.toLocalTime() < dailyCloseReady
        return MarketEvaluationDate(
            asOfDateYmd = asOfDate,
            isolateAsOfDateBar = isolate,
            allowRealtime = isOpenToday,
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
) : AnalysisController {

    constructor(context: Context) : this(
        calendarSource = AndroidAssetTradingCalendarSource(context),
        realtimeRepository = FallbackRealtimeRepository(JavaNetHttpTransport()),
        historicalDataSource = TencentDailyDataSource(JavaNetHttpTransport()),
    )

    private val calendar by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { calendarSource.load() }

    override fun calculate(request: AnalysisRequest): AnalysisResult {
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
        val evaluation = MarketSessionPolicy.evaluationDate(calendar, request.requestedAtEpochMillis)

        val stockHistory = historicalDataSource.fetch(
            HistoricalRequest(
                code = stockCode,
                adjustment = PriceAdjustment.QFQ,
                asOfDateYmd = evaluation.asOfDateYmd,
                limit = HISTORY_LIMIT,
                minimumCompletedBars = 1,
                isolateAsOfDateBar = evaluation.isolateAsOfDateBar,
            ),
        )
        val indexHistory = historicalDataSource.fetch(
            HistoricalRequest(
                code = indexCode,
                adjustment = PriceAdjustment.NONE,
                asOfDateYmd = evaluation.asOfDateYmd,
                limit = HISTORY_LIMIT,
                minimumCompletedBars = MIN_INDEX_HISTORY,
                isolateAsOfDateBar = evaluation.isolateAsOfDateBar,
            ),
        )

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
        val realtimeForCalculation = if (needsRealtime && evaluation.allowRealtime) {
            quoteSnapshot
        } else {
            null
        }

        val engineResult = YidongEngine.calculate(
            YidongInput(
                stockCode = stockCode,
                asOfDate = evaluation.asOfDateYmd,
                calendar = EngineTradingCalendar(calendar.openDates),
                stockBars = stockHistory.toEngineBars(),
                indexBars = indexHistory.toEngineBars(),
                indexCode = indexCode,
                stockName = quoteSnapshot?.stock?.name,
                stockRealtime = realtimeForCalculation?.stock?.let {
                    EngineRealtimeQuote(
                        tradeDate = evaluation.asOfDateYmd,
                        price = it.price,
                        preClose = requireNotNull(it.preClose) { "个股实时行情缺少昨收" },
                        source = it.source.displayName,
                        fetchedAt = it.fetchedAtMillis.toString(),
                    )
                },
                indexRealtime = realtimeForCalculation?.index?.let {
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
            ),
        )
        engineResult.error?.let { return AnalysisResult.Failure(it) }

        return AnalysisResult.Report(
            text = YidongReportFormatter.format(engineResult, includePricePercent = true),
            generatedAtEpochMillis = System.currentTimeMillis(),
            dataStatus = dataStatus(stockHistory, indexHistory, realtimeForCalculation, needsRealtime),
            structured = engineResult,
        )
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
        realtime: RealtimeSnapshot?,
        needsRealtime: Boolean,
    ): String {
        val parts = linkedSetOf(
            "本地引擎",
            "个股${stockHistory.source.displayName}日线",
            "指数${indexHistory.source.displayName}日线",
        )
        if (realtime != null) {
            parts += "个股${realtime.stockSource.displayName}实时"
            realtime.indexSource?.let { parts += "指数${it.displayName}实时" }
        } else if (needsRealtime) {
            parts += "实时不可用·已降级"
        }
        return parts.joinToString(" · ")
    }
}
