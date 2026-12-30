package com.yidong.calc.engine

/**
 * One completed daily bar.  The engine only needs [tradeDate] and [close],
 * but the other fields are kept in the input contract so a data layer can
 * pass through the complete Tencent/Tushare-compatible bar without losing
 * information.
 */
data class DailyBar(
    val tradeDate: String,
    val close: Double,
    val preClose: Double? = null,
    val open: Double? = null,
    val high: Double? = null,
    val low: Double? = null,
    val volume: Double? = null,
)

/** A same-day stock quote. */
data class RealtimeQuote(
    val tradeDate: String,
    val price: Double,
    val preClose: Double,
    val source: String = "实时",
    val fetchedAt: String? = null,
    val open: Double? = null,
    val high: Double? = null,
    val low: Double? = null,
)

/** A same-day index quote.  Indices do not need a previous close here. */
data class IndexRealtimeQuote(
    val tradeDate: String,
    val price: Double,
    val source: String = "实时",
    val fetchedAt: String? = null,
)

/**
 * The runtime supplies this list in ascending order.  No weekend/holiday
 * inference is performed anywhere in the engine.
 */
data class TradingCalendar(
    val openTradeDates: List<String>,
) {
    private val ymdInts: IntArray?
    private val ymdCount: Int

    init {
        val pendingInts = pendingYmdInts.get()
        if (pendingInts != null) {
            ymdInts = pendingInts
            ymdCount = pendingYmdCount.get() ?: openTradeDates.size
        } else if (skipValidation.get() == true) {
            ymdInts = null
            ymdCount = openTradeDates.size
        } else {
            val n = openTradeDates.size
            for (i in 1 until n) {
                if (openTradeDates[i - 1] >= openTradeDates[i]) {
                    throw IllegalArgumentException("openTradeDates must be strictly ascending")
                }
            }
            ymdInts = null
            ymdCount = n
        }
    }

    /** O(log N) zero-copy view of open trade dates on or before [inclusiveDate]. */
    fun through(inclusiveDate: String): List<String> {
        val endIdx = indexOfLastOnOrBefore(inclusiveDate) + 1
        return if (endIdx <= 0) emptyList() else openTradeDates.subList(0, endIdx)
    }

    /** O(log N) binary search for the last open date <= [date]. */
    fun lastOnOrBefore(date: String): String? {
        val pos = indexOfLastOnOrBefore(date)
        return if (pos >= 0) openTradeDates[pos] else null
    }

    private fun binarySearchDate(date: String): Int {
        val ints = ymdInts
        if (ints != null && date.length == 8) {
            val ymd = parse8Digits(date)
            if (ymd >= 0) return java.util.Arrays.binarySearch(ints, 0, ymdCount, ymd)
        }
        return openTradeDates.binarySearch(date)
    }

    internal fun indexOfDate(date: String): Int = binarySearchDate(date)

    internal fun indexOfLastOnOrBefore(date: String): Int {
        val idx = binarySearchDate(date)
        return if (idx >= 0) idx else (-idx - 1) - 1
    }

    internal fun indexOfFirstOnOrAfter(date: String): Int {
        val idx = binarySearchDate(date)
        val pos = if (idx >= 0) idx else (-idx - 1)
        return if (pos < openTradeDates.size) pos else -1
    }

    private fun parse8Digits(s: String): Int {
        var v = 0
        for (i in 0 until 8) {
            val d = s[i].code - '0'.code
            if (d !in 0..9) return -1
            v = v * 10 + d
        }
        return v
    }

    companion object {
        private val skipValidation = ThreadLocal.withInitial { false }
        private val pendingYmdInts = ThreadLocal<IntArray?>()
        private val pendingYmdCount = ThreadLocal<Int?>()

        internal fun fromValidated(dates: List<String>): TradingCalendar {
            skipValidation.set(true)
            return try {
                TradingCalendar(dates)
            } finally {
                skipValidation.set(false)
            }
        }

        internal fun fromValidatedInts(dates: List<String>, ints: IntArray, count: Int): TradingCalendar {
            pendingYmdInts.set(ints)
            pendingYmdCount.set(count)
            return try {
                TradingCalendar(dates)
            } finally {
                pendingYmdInts.remove()
                pendingYmdCount.remove()
            }
        }
    }
}

/**
 * All values needed by the deterministic calculation.  [asOfDate] is
 * supplied by the data layer; it deliberately replaces datetime.now() so a
 * calculation is reproducible in tests and on the phone.
 *
 * [calendar] may contain future dates.  The base calculation uses dates up
 * to [asOfDate], while the 20-day path uses the future tail when it contains
 * a complete horizon.
 */
data class YidongInput(
    val stockCode: String,
    val asOfDate: String,
    val calendar: TradingCalendar,
    val stockBars: List<DailyBar>,
    val indexBars: List<DailyBar>,
    val indexCode: String? = null,
    val stockName: String? = null,
    val stockRealtime: RealtimeQuote? = null,
    val indexRealtime: IndexRealtimeQuote? = null,
    val dailySourceLabel: String = "日线",
    val recentCloseSourceLabel: String = "最近收盘",
    val boardHorizon: Int = 20,
    /** First simulated session; null retains the reference engine's next-session convention. */
    val boardStartDate: String? = null,
    /** Optional target trading session to evaluate (e.g. next session after 15:31); null evaluates [asOfDate]. */
    val targetDate: String? = null,
)

data class CalculationRule(
    val window: Int,
    val threshold: Double,
    val label: String,
)

data class TriggerPrices(
    val trigger: Double,
    val safe: Double,
)

data class WindowResult(
    val label: String,
    val threshold: Double,
    val baseDate: String,
    val basePrice: Double,
    val baseIndex: Double,
    val currentIndex: Double,
    val indexChange: Double,
    val deviation: Double,
    val rawTrigger: Double,
    val trigger: Double,
    val safe: Double,
    val baseDateTomorrow: String,
    val basePriceTomorrow: Double,
    val rawTriggerTomorrow: Double,
    val triggerTomorrow: Double,
    val safeTomorrow: Double,
    val baseOffset: Int,
    val baseOffsetTomorrow: Int,
)

/**
 * A confirmed (or same-day realtime) transition from below a rule threshold to
 * at/above it.  This is a recent-event marker, not a claim that the exchange
 * indicator remains active; every trigger is shown for 10 subsequent trading
 * days so a 30-day calculation window is not mistaken for 30 days of validity.
 */
data class RecentTrigger(
    val ruleLabel: String,
    val triggerDate: String,
    val threshold: Double,
    val deviation: Double,
    val tradingDaysAgo: Int,
    val displayTradingDays: Int,
    val displayThroughDate: String?,
    val isRealtime: Boolean,
)

data class TailStrategy(
    val binding: WindowResult,
    val tomorrowBinding: WindowResult,
    val trigger: Double,
    val safeHighest: Double,
    val saferBuy: Double,
    val triggerTomorrow: Double,
    val safeTomorrow: Double,
    val nextLimitUp: Double,
)

data class BoardPathRow(
    val date: String,
    val safe: Double,
    val limitUp: Double,
    val close: Double,
    val isBoard: Boolean,
    val bindLabel: String,
    val bindBase: String,
    val cumulativeChange: Double,
)

data class BoardPathJump(
    val previousBindBase: String,
    val dayOffset: Int,
    val date: String,
    val previousSafe: Double,
    val newSafe: Double,
)

data class BoardPathResult(
    val rows: List<BoardPathRow>,
    val leadCount: Int,
    val longestCount: Int,
    val longestStartIndex: Int,
    val firstJump: BoardPathJump?,
    val tenDayThreshold: Double,
    val coldStartCeiling: Int,
    val referenceDate: String? = null,
    val referencePrice: Double? = null,
)

enum class DodgeOutcome {
    TRIGGERED_ANOMALY,
    SEALED_LIMIT_UP,
    FIRST_QUALIFIED,
    FIRST_NEED_RALLY,
    FIRST_IMPOSSIBLE,
    CONTINUE_QUALIFIED,
    CONTINUE_WATCH,
    PRE_OPEN_WATCH,
    TOMORROW_PREVIEW,
}

data class DodgeConditionItem(
    val title: String,
    val requirement: String,
    val actual: String,
    val passed: Boolean?,
)

data class DodgeRecap(
    val date: String,
    val close: Double,
    val dev10: Double,
    val triggered: Boolean,
    val sealed: Boolean,
    val prevWall: Boolean,
    val aboveMa5: Boolean?,
    val upperShadowPct: Double?,
    val bodyPct: Double?,
    val qualifiesFirst: Boolean,
    val qualifiesContinue: Boolean,
    val summary: String,
)

data class DodgeAnalysis(
    val evalDate: String,
    val isPreviewSession: Boolean,
    val prevWall: Boolean,
    val todayRealtimeWall: Boolean,
    val tomorrowWall: Boolean,
    val outcome: DodgeOutcome,
    val badgeText: String,
    val verdictText: String,
    val dev10MinFirst: Double,
    val dev10MinContinue: Double,
    val currentDev10: Double,
    val dev10AtHigh: Double?,
    val firstDeviationFloor: Double,
    val continueDeviationFloor: Double,
    val tightTrigger: Double,
    val tightSafe: Double,
    val tightHang: Double,
    val tightRuleLabel: String,
    val tenDayTrigger: Double,
    val tenDaySafe: Double,
    val tenDayTriggerTomorrow: Double,
    val tenDaySafeTomorrow: Double,
    val limitUp: Double,
    val nextLimitUp: Double,
    val dodgeCeil: Double,
    val requiredFloor: Double,
    val hasValidFirstBand: Boolean,
    val hasReachableFirstBand: Boolean,
    val blockerReason: String?,
    val ma5Current: Double?,
    val ma5Floor: Double?,
    val aboveMa5: Boolean?,
    val openPrice: Double?,
    val highPrice: Double?,
    val maxShadowYuan: Double,
    val minBodyYuan: Double,
    val currentShadowYuan: Double?,
    val currentShadowPct: Double?,
    val currentBodyYuan: Double?,
    val currentBodyPct: Double?,
    val bodyMinClose: Double?,
    val shadowMinClose: Double?,
    val needNewHigh: Boolean,
    val conditions: List<DodgeConditionItem>,
    val baselineRecap: DodgeRecap? = null,
)

/**
 * A complete calculation result.  An error is represented as data so a UI
 * can show a friendly report without catching a network/data-layer exception.
 */
data class YidongResult(
    val stockCode: String,
    val stockName: String,
    val indexCode: String,
    val limitPct: Double,
    val today: String? = null,
    val mode: String? = null,
    val priceNow: Double? = null,
    val preClose: Double? = null,
    val limitUp: Double? = null,
    val indexNow: Double? = null,
    val indexNowSource: String? = null,
    val rules: List<CalculationRule> = emptyList(),
    val windowResults: List<WindowResult> = emptyList(),
    val recentTriggers: List<RecentTrigger> = emptyList(),
    val tailStrategy: TailStrategy? = null,
    val boardPath: BoardPathResult? = null,
    val warningsBeforeHeader: List<String> = emptyList(),
    val insufficientRuleWarnings: List<String> = emptyList(),
    val boardPathSkipReason: String? = null,
    val error: String? = null,
    val baselineDate: String? = null,
    val baselinePreClose: Double? = null,
    val dodgeAnalysis: DodgeAnalysis? = null,
)
