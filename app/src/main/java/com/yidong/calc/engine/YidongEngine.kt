package com.yidong.calc.engine

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln

/**
 * Stable conventions copied from yidong_calc_core.py.  This object contains
 * no Android or network dependency and is intentionally public so the data
 * layer and parity tests can share the same code mapping and rounding rules.
 */
object YidongConventions {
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
        "上证50" to "000016.SH",
    )

    /** Equivalent to Python _ts(code). */
    fun toTsCode(code: String): String {
        var c = code.trim().uppercase(Locale.ROOT)
        if (c.contains('.')) return c
        c = c.padStart(6, '0')
        return when {
            c.startsWith("8") || c.startsWith("92") -> "$c.BJ"
            c.startsWith("6") -> "$c.SH"
            else -> "$c.SZ"
        }
    }

    /** Equivalent to Python _idx(code). */
    fun toIndexCode(code: String): String {
        var c = code.trim()
        indexAliases[c]?.let { return it }
        c = c.uppercase(Locale.ROOT)
        if (c.contains('.')) return c
        c = c.padStart(6, '0')
        return when {
            c.startsWith("8") || c.startsWith("92") || c.startsWith("89") -> "$c.BJ"
            c.startsWith("000") || c.startsWith("0006") -> "$c.SH"
            else -> "$c.SZ"
        }
    }

    /** The same automatic board-to-index mapping as 异动计算器(). */
    fun inferIndexCode(stockTsCode: String): String {
        val code = stockTsCode.substringBefore('.')
        return when {
            code.startsWith("68") -> "000698.SH"
            code.startsWith("6") -> "000002.SH"
            code.startsWith("30") || code.startsWith("31") -> "399102.SZ"
            code.startsWith("8") || code.startsWith("92") -> "899050.BJ"
            else -> "399107.SZ"
        }
    }

    /** Equivalent to Python _limit_pct(ts_code), returned as a decimal. */
    fun limitPct(tsCode: String): Double {
        val code = tsCode.substringBefore('.')
        return when {
            code.startsWith("8") || code.startsWith("92") -> 0.30
            code.take(3) in setOf("300", "301", "688") -> 0.20
            else -> 0.10
        }
    }

    fun isBeijing(tsCode: String): Boolean {
        val code = tsCode.substringBefore('.')
        return code.startsWith("8") || code.startsWith("92")
    }

    /**
     * Python's round(x, ndigits) is half-even.  BigDecimal(value) preserves
     * the binary Double value, which also preserves the familiar Python edge
     * cases such as round(2.675, 2) == 2.67.  The signed-zero correction is
     * needed because Python retains -0.0 after rounding a small negative.
     */
    fun pythonRound(value: Double, decimals: Int): Double {
        require(decimals >= 0) { "decimals must be non-negative" }
        if (!value.isFinite()) return value
        val negative = value < 0.0 ||
            (value == 0.0 && value.toRawBits() == java.lang.Double.doubleToRawLongBits(-0.0))
        val rounded = BigDecimal(value).setScale(decimals, RoundingMode.HALF_EVEN).toDouble()
        return if (rounded == 0.0 && negative) -0.0 else rounded
    }

    fun round2(value: Double): Double = pythonRound(value, 2)

    /** Equivalent to Python _trigger(raw_price). */
    fun triggerPrices(rawPrice: Double): TriggerPrices {
        val cents = ceil(pythonRound(rawPrice * 100.0, 6) - 1e-9).toInt()
        val trigger = cents / 100.0
        val safe = round2(trigger - 0.01)
        return TriggerPrices(trigger = trigger, safe = safe)
    }
}

/** Pure, deterministic implementation of yidong_calc_core.py. */
object YidongEngine {
    private data class TodayCandidate(
        val baseDate: String,
        val basePrice: Double,
        val baseIndex: Double,
        val indexChange: Double,
        val deviation: Double,
        val rawTrigger: Double,
        val trigger: Double,
        val safe: Double,
        val offset: Int,
    )

    private data class TomorrowCandidate(
        val baseDate: String,
        val basePrice: Double,
        val rawTrigger: Double,
        val trigger: Double,
        val safe: Double,
        val offset: Int,
    )

    private data class BoardOutcome(
        val path: BoardPathResult?,
        val skipReason: String?,
    )

    private data class TriggerEventCandidate(
        val date: String,
        val position: Int,
        val deviation: Double,
        val isRealtime: Boolean,
    )

    private const val RECENT_TRIGGER_DISPLAY_DAYS = 10

    fun calculate(input: YidongInput): YidongResult {
        val tsCode: String
        val idxCode: String
        try {
            tsCode = YidongConventions.toTsCode(input.stockCode)
            idxCode = input.indexCode?.let { YidongConventions.toIndexCode(it) }
                ?: YidongConventions.inferIndexCode(tsCode)
        } catch (e: Exception) {
            return failure(
                stockCode = input.stockCode,
                indexCode = input.indexCode ?: "",
                stockName = input.stockName,
                message = "❌ 股票/指数代码无效: ${e.message ?: e.javaClass.simpleName}",
            )
        }
        val stockName = input.stockName?.takeIf { it.isNotBlank() } ?: tsCode
        val limitPct = YidongConventions.limitPct(tsCode)

        val td = input.calendar.through(input.asOfDate)
        if (td.isEmpty()) {
            return failure(tsCode, idxCode, stockName, "❌ 交易日历获取失败")
        }
        if (td.size < 31) {
            return failure(tsCode, idxCode, stockName, "❌ 交易日不足31天")
        }
        val latestTd = td.last()

        val stockBars = input.stockBars
            .filter { it.tradeDate <= latestTd }
            .sortedBy { it.tradeDate }
        if (stockBars.isEmpty()) {
            return failure(tsCode, idxCode, stockName, "❌ 无法获取 $tsCode 数据")
        }
        if (stockBars.any { !it.close.isFinite() || it.close <= 0.0 }) {
            return failure(tsCode, idxCode, stockName, "❌ $tsCode 日线含无效价格")
        }

        val indexBars = input.indexBars
            .filter { it.tradeDate <= latestTd }
            .sortedBy { it.tradeDate }
        if (indexBars.isEmpty()) {
            return failure(tsCode, idxCode, stockName, "❌ 无法获取 $idxCode 指数数据")
        }
        if (indexBars.any { !it.close.isFinite() || it.close <= 0.0 }) {
            return failure(tsCode, idxCode, stockName, "❌ $idxCode 指数日线含无效价格")
        }

        val latestStockBar = stockBars.last()
        val latestDaily = latestStockBar.tradeDate
        val previousStockBar = stockBars.asReversed()
            .drop(1)
            .firstOrNull()
        val dailyPreClose = latestStockBar.preClose
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?: previousStockBar?.close
            ?: latestStockBar.close

        var today = latestDaily
        var mode = "收盘"
        var pNow = latestStockBar.close
        var pPre = dailyPreClose
        var indexNowSource = input.dailySourceLabel
        val warningsBeforeHeader = mutableListOf<String>()

        // Python only attempts realtime when the latest completed daily bar
        // is behind the most recent open date in the supplied calendar.
        val realtimeExpected = latestDaily < latestTd
        val realtimeStock = input.stockRealtime
            ?.takeIf { isUsableStockQuote(it, latestTd) }
        val useRealtime = realtimeExpected && realtimeStock != null

        if (useRealtime) {
            pNow = realtimeStock!!.price
            pPre = realtimeStock!!.preClose
            today = latestTd
            mode = "实时(${realtimeStock!!.source})"
        } else if (realtimeExpected) {
            // Keep the Python fallback: the report is based on the last
            // completed stock day, and the warning is visible to the user.
            warningsBeforeHeader +=
                "  ⚠️ 日线截至$latestDaily，腾讯/新浪实时均不可用，用最近收盘价"
        }

        var effectiveTd = td
        var effectiveStockBars = stockBars
        var effectiveIndexBars = indexBars
        var dailyIndexByDate = indexBars.groupBy { it.tradeDate }
            .mapValues { (_, bars) -> bars.first() }
        val dailyIndex = dailyIndexByDate[today]?.close
        val indexQuote = input.indexRealtime
            ?.takeIf { today == latestTd && (useRealtime || dailyIndex == null) && isUsableIndexQuote(it, today) }
        val indexNow: Double
        if (indexQuote != null) {
            indexNow = indexQuote.price
            indexNowSource = "${indexQuote.source}实时"
        } else if (dailyIndex != null) {
            indexNow = dailyIndex
        } else {
            val lastIndex = indexBars.lastOrNull { it.tradeDate <= today }
                ?: return failure(tsCode, idxCode, stockName, "❌ 无法获取 $today 或更早的指数基准")
            indexNow = lastIndex.close
            indexNowSource = input.recentCloseSourceLabel
            if (useRealtime) {
                mode = "实时(${realtimeStock!!.source},指数用前收)"
            }
            warningsBeforeHeader += "  ⚠️ 指数实时不可用且缺少${today}日线，沿用${lastIndex.tradeDate}收盘估算"
        }

        var baselineDate: String? = null
        var baselinePreClose: Double? = null
        val requestedTarget = input.targetDate?.takeIf { it > today && today == latestTd }
        if (requestedTarget != null) {
            val targetTd = input.calendar.through(requestedTarget)
            if (targetTd.lastOrNull() == requestedTarget) {
                if (effectiveStockBars.last().tradeDate < today) {
                    effectiveStockBars = effectiveStockBars + DailyBar(
                        tradeDate = today,
                        close = pNow,
                        preClose = pPre,
                        open = realtimeStock?.open,
                        high = realtimeStock?.high,
                        low = realtimeStock?.low,
                    )
                }
                // Only a same-session quote can fill a missing closing bar.
                if (dailyIndex == null && indexQuote != null) {
                    val closingIndexBar = DailyBar(tradeDate = today, close = indexQuote.price)
                    effectiveIndexBars = effectiveIndexBars + closingIndexBar
                    dailyIndexByDate = dailyIndexByDate + (today to closingIndexBar)
                }
                val closedDate = today
                baselineDate = closedDate
                baselinePreClose = pPre
                today = requestedTarget
                effectiveTd = targetTd
                pPre = pNow
                mode = if (useRealtime) {
                    "待开盘(${shortMd(closedDate)}${realtimeStock!!.source}收)"
                } else {
                    "待开盘(${shortMd(closedDate)}收)"
                }
            }
        }

        val limitUp = YidongConventions.round2(pPre * (1.0 + limitPct))
        val tPos = effectiveTd.indexOfLast { it <= today }
        if (tPos < 0) {
            return failure(tsCode, idxCode, stockName, "❌ 无法定位交易日 $today")
        }

        val isBse = YidongConventions.isBeijing(tsCode)
        val rules = if (isBse) {
            listOf(
                CalculationRule(30, 300.0, "30日300%"),
                CalculationRule(10, 150.0, "10日150%"),
            )
        } else {
            listOf(
                CalculationRule(30, 200.0, "30日200%"),
                CalculationRule(10, 100.0, "10日100%"),
            )
        }

        val stockCloseOnOrBefore = { date: String ->
            effectiveStockBars.lastOrNull { it.tradeDate <= date }?.close
        }
        val indexExact = { date: String -> dailyIndexByDate[date]?.close }
        val windowResults = mutableListOf<WindowResult>()
        val insufficientRuleWarnings = mutableListOf<String>()

        for (rule in rules) {
            if (tPos < rule.window) {
                insufficientRuleWarnings +=
                    "  ⚠️ 交易日不足${rule.window}天，跳过${rule.label}"
                continue
            }

            var bestToday: TodayCandidate? = null
            for (n in 1..rule.window) {
                val baseDate = effectiveTd[tPos - n]
                val basePrice = stockCloseOnOrBefore(baseDate) ?: continue
                val baseIndex = indexExact(baseDate) ?: continue
                if (basePrice <= 0.0 || baseIndex <= 0.0) continue
                val stockChange = (pNow - basePrice) / basePrice
                val indexChange = (indexNow - baseIndex) / baseIndex
                val deviation = (stockChange - indexChange) * 100.0
                val raw = basePrice * (1.0 + rule.threshold / 100.0 + indexChange)
                val trigger = YidongConventions.triggerPrices(raw)
                val candidate = TodayCandidate(
                    baseDate = baseDate,
                    basePrice = basePrice,
                    baseIndex = baseIndex,
                    indexChange = indexChange,
                    deviation = deviation,
                    rawTrigger = raw,
                    trigger = trigger.trigger,
                    safe = trigger.safe,
                    offset = n,
                )
                if (bestToday == null || candidate.trigger < bestToday!!.trigger) {
                    bestToday = candidate
                }
            }

            var bestTomorrow: TomorrowCandidate? = null
            for (n in 1..rule.window) {
                val baseDate = effectiveTd[tPos - n + 1]
                val basePrice = stockCloseOnOrBefore(baseDate) ?: continue
                val baseIndex = indexExact(baseDate) ?: continue
                if (basePrice <= 0.0 || baseIndex <= 0.0) continue
                // Tomorrow assumes the index remains at today's current point.
                val indexChange = (indexNow - baseIndex) / baseIndex
                val raw = basePrice * (1.0 + rule.threshold / 100.0 + indexChange)
                val trigger = YidongConventions.triggerPrices(raw)
                val candidate = TomorrowCandidate(
                    baseDate = baseDate,
                    basePrice = basePrice,
                    rawTrigger = raw,
                    trigger = trigger.trigger,
                    safe = trigger.safe,
                    offset = n,
                )
                if (bestTomorrow == null || candidate.trigger < bestTomorrow!!.trigger) {
                    bestTomorrow = candidate
                }
            }

            val todayCandidate = bestToday
            val tomorrowCandidate = bestTomorrow
            if (todayCandidate != null && tomorrowCandidate != null) {
                windowResults += WindowResult(
                    label = rule.label,
                    threshold = rule.threshold,
                    baseDate = todayCandidate.baseDate,
                    basePrice = todayCandidate.basePrice,
                    baseIndex = todayCandidate.baseIndex,
                    currentIndex = indexNow,
                    indexChange = todayCandidate.indexChange,
                    deviation = todayCandidate.deviation,
                    rawTrigger = todayCandidate.rawTrigger,
                    trigger = todayCandidate.trigger,
                    safe = todayCandidate.safe,
                    baseDateTomorrow = tomorrowCandidate.baseDate,
                    basePriceTomorrow = tomorrowCandidate.basePrice,
                    rawTriggerTomorrow = tomorrowCandidate.rawTrigger,
                    triggerTomorrow = tomorrowCandidate.trigger,
                    safeTomorrow = tomorrowCandidate.safe,
                    baseOffset = todayCandidate.offset,
                    baseOffsetTomorrow = tomorrowCandidate.offset,
                )
            }
        }

        val recentTriggers = calculateRecentTriggers(
            calendar = input.calendar,
            stockBars = effectiveStockBars,
            indexBars = effectiveIndexBars,
            today = today,
            currentPrice = pNow,
            currentIndex = indexNow,
            currentIsRealtime = useRealtime && baselineDate == null,
            evaluateCurrentAsBar = baselineDate == null && (dailyIndex != null || indexQuote != null),
            rules = rules,
        )

        val baseResult = YidongResult(
            stockCode = tsCode,
            stockName = stockName,
            indexCode = idxCode,
            limitPct = limitPct,
            today = today,
            mode = mode,
            priceNow = pNow,
            preClose = pPre,
            limitUp = limitUp,
            indexNow = indexNow,
            indexNowSource = indexNowSource,
            rules = rules,
            windowResults = windowResults,
            recentTriggers = recentTriggers,
            warningsBeforeHeader = warningsBeforeHeader,
            insufficientRuleWarnings = insufficientRuleWarnings,
            baselineDate = baselineDate,
            baselinePreClose = baselinePreClose,
        )

        if (windowResults.isEmpty()) {
            return baseResult.copy(error = "❌ 无有效结果")
        }

        val binding = windowResults.minByOrNull { it.trigger }!!
        val tomorrowBinding = windowResults.minByOrNull { it.triggerTomorrow }!!
        val tail = TailStrategy(
            binding = binding,
            tomorrowBinding = tomorrowBinding,
            trigger = binding.trigger,
            safeHighest = binding.safe,
            saferBuy = YidongConventions.round2(binding.safe - 0.01),
            triggerTomorrow = tomorrowBinding.triggerTomorrow,
            safeTomorrow = tomorrowBinding.safeTomorrow,
            nextLimitUp = YidongConventions.round2(pNow * (1.0 + limitPct)),
        )

        val board = calculateBoardPath(
            calendar = input.calendar,
            stockBars = effectiveStockBars,
            indexBars = effectiveIndexBars,
            today = today,
            currentIndex = indexNow,
            currentPrice = pNow,
            limitPct = limitPct,
            rules = rules,
            horizon = input.boardHorizon,
            startDate = input.boardStartDate,
            previousClose = pPre,
        )

        val openNow = when {
            baselineDate != null -> null
            useRealtime -> realtimeStock?.open?.takeIf { it.isFinite() && it > 0.0 }
            else -> latestStockBar.open?.takeIf { it.isFinite() && it > 0.0 }
        }
        val highNow = when {
            baselineDate != null -> null
            useRealtime -> realtimeStock?.high?.takeIf { it.isFinite() && it > 0.0 }
            else -> latestStockBar.high?.takeIf { it.isFinite() && it > 0.0 }
        }

        val dodge = DodgeAnalyzer.analyze(
            effectiveTd = effectiveTd,
            tPos = tPos,
            today = today,
            baselineDate = baselineDate,
            stockBars = effectiveStockBars,
            dailyIndexByDate = dailyIndexByDate,
            pNow = pNow,
            pPre = pPre,
            openNow = openNow,
            highNow = highNow,
            indexNow = indexNow,
            limitPct = limitPct,
            limitUp = limitUp,
            rules = rules,
            windowResults = windowResults,
            tail = tail,
        )

        return baseResult.copy(
            tailStrategy = tail,
            boardPath = board.path,
            boardPathSkipReason = board.skipReason,
            dodgeAnalysis = dodge,
        )
    }

    private fun isUsableStockQuote(quote: RealtimeQuote, date: String): Boolean =
        quote.tradeDate == date &&
            quote.price.isFinite() && quote.price > 0.0 &&
            quote.preClose.isFinite() && quote.preClose > 0.0

    private fun isUsableIndexQuote(quote: IndexRealtimeQuote, date: String): Boolean =
        quote.tradeDate == date && quote.price.isFinite() && quote.price > 0.0

    /**
     * Finds threshold crossings rather than merely days that remain above a
     * threshold.  Otherwise a stock that stayed above the line would acquire a
     * new "trigger date" every day and the historical warning would never age
     * out.
     */
    private fun shortMd(ymd: String): String =
        if (ymd.length == 8) "${ymd.substring(4, 6)}-${ymd.substring(6, 8)}" else ymd

    private fun calculateRecentTriggers(
        calendar: TradingCalendar,
        stockBars: List<DailyBar>,
        indexBars: List<DailyBar>,
        today: String,
        currentPrice: Double,
        currentIndex: Double,
        currentIsRealtime: Boolean,
        evaluateCurrentAsBar: Boolean,
        rules: List<CalculationRule>,
    ): List<RecentTrigger> {
        val dates = calendar.openTradeDates
        val todayPosition = dates.indexOf(today)
        if (todayPosition < 0) return emptyList()
        val scanEnd = if (evaluateCurrentAsBar) todayPosition else todayPosition - 1
        if (scanEnd < 0) return emptyList()

        val stockExact = stockBars.associateBy { it.tradeDate }
        val stockOnOrBefore = { date: String ->
            stockBars.lastOrNull { it.tradeDate <= date }?.close
        }
        val indexExact = indexBars.associateBy { it.tradeDate }
        val result = mutableListOf<RecentTrigger>()

        for (rule in rules) {
            // One extra observation before the retention boundary lets us tell
            // whether the boundary day is a genuine false -> true crossing.
            val scanStart = maxOf(rule.window, todayPosition - rule.window - 1)
            var previousTriggered: Boolean? = null
            var lastEvent: TriggerEventCandidate? = null

            for (position in scanStart..scanEnd) {
                val date = dates[position]
                val isCurrent = evaluateCurrentAsBar && position == todayPosition
                val stockPrice = when {
                    isCurrent -> currentPrice
                    else -> stockExact[date]?.close ?: continue
                }
                val indexPrice = when {
                    isCurrent -> currentIndex
                    else -> indexExact[date]?.close ?: continue
                }
                if (stockPrice <= 0.0 || indexPrice <= 0.0) continue

                var maxDeviation: Double? = null
                for (offset in 1..rule.window) {
                    val baseDate = dates[position - offset]
                    val baseStock = stockOnOrBefore(baseDate) ?: continue
                    val baseIndex = indexExact[baseDate]?.close ?: continue
                    if (baseStock <= 0.0 || baseIndex <= 0.0) continue
                    val deviation = (
                        (stockPrice - baseStock) / baseStock -
                            (indexPrice - baseIndex) / baseIndex
                        ) * 100.0
                    if (maxDeviation == null || deviation > maxDeviation) {
                        maxDeviation = deviation
                    }
                }

                val deviation = maxDeviation ?: continue
                val triggered = deviation >= rule.threshold
                if (previousTriggered == false && triggered) {
                    lastEvent = TriggerEventCandidate(
                        date = date,
                        position = position,
                        deviation = deviation,
                        isRealtime = isCurrent && currentIsRealtime,
                    )
                }
                previousTriggered = triggered
            }

            val event = lastEvent ?: continue
            val tradingDaysAgo = todayPosition - event.position
            if (tradingDaysAgo > RECENT_TRIGGER_DISPLAY_DAYS) continue
            result += RecentTrigger(
                ruleLabel = rule.label,
                triggerDate = event.date,
                threshold = rule.threshold,
                deviation = event.deviation,
                tradingDaysAgo = tradingDaysAgo,
                displayTradingDays = RECENT_TRIGGER_DISPLAY_DAYS,
                displayThroughDate = dates.getOrNull(event.position + RECENT_TRIGGER_DISPLAY_DAYS),
                isRealtime = event.isRealtime,
            )
        }

        return result.sortedWith(
            compareBy<RecentTrigger> { it.tradingDaysAgo }
                .thenBy { it.displayTradingDays },
        )
    }

    private fun failure(
        stockCode: String,
        indexCode: String,
        stockName: String?,
        message: String,
    ): YidongResult = YidongResult(
        stockCode = stockCode,
        stockName = stockName?.takeIf { it.isNotBlank() } ?: stockCode,
        indexCode = indexCode,
        limitPct = 0.0,
        error = message,
    )

    private fun calculateBoardPath(
        calendar: TradingCalendar,
        stockBars: List<DailyBar>,
        indexBars: List<DailyBar>,
        today: String,
        currentIndex: Double,
        currentPrice: Double,
        limitPct: Double,
        rules: List<CalculationRule>,
        horizon: Int,
        startDate: String?,
        previousClose: Double,
    ): BoardOutcome {
        val td = calendar.openTradeDates
        if (horizon <= 0) {
            return BoardOutcome(null, "连板测算 horizon 无效")
        }
        val boardToday = if (startDate == null) {
            calendar.lastOnOrBefore(today)
                ?: return BoardOutcome(null, "交易日历无法定位当前交易日")
        } else {
            val firstPosition = td.indexOfFirst { it >= startDate }
            if (firstPosition < 1) return BoardOutcome(null, "交易日历无法定位连板起算日及其上一交易日")
            td[firstPosition - 1]
        }
        if (boardToday > today) {
            return BoardOutcome(null, "行情仅截至$today，缺少$boardToday 的收盘基准，已跳过连板路径")
        }
        // Intraday paths include today, so their first limit must use yesterday's close.
        // The live stock price must not be treated as yesterday's close.
        val anchorPrice = if (boardToday < today) previousClose else currentPrice
        val anchorIndex = if (boardToday < today) {
            indexBars.lastOrNull { it.tradeDate <= boardToday }?.close
                ?: return BoardOutcome(null, "缺少连板起算日前的指数收盘基准")
        } else currentIndex
        val tPos = td.indexOf(boardToday)
        if (tPos < 0) {
            return BoardOutcome(null, "交易日历无法定位当前交易日")
        }
        val maxWindow = rules.maxOf { it.window }
        if (tPos < maxWindow) {
            return BoardOutcome(null, "历史交易日不足${maxWindow}天")
        }
        if (td.size - tPos - 1 < horizon) {
            return BoardOutcome(null, "未来交易日不足${horizon}个，已跳过连板路径")
        }

        val stockClose = stockBars.associate { it.tradeDate to it.close }
        val indexClose = indexBars.associate { it.tradeDate to it.close }
        val price = mutableMapOf<String, Double>()
        val index = mutableMapOf<String, Double>()
        var lastStock: Double? = null
        var lastIndex: Double? = null

        for (date in td) {
            stockClose[date]?.let { lastStock = it }
            indexClose[date]?.let { lastIndex = it }
            when {
                date < boardToday -> {
                    if (lastStock != null) price[date] = lastStock!!
                    if (lastIndex != null) index[date] = lastIndex!!
                }
                date == boardToday -> {
                    price[date] = anchorPrice
                    index[date] = anchorIndex
                }
                else -> index[date] = currentIndex
            }
        }

        val rows = mutableListOf<BoardPathRow>()
        for (j in 1..horizon) {
            val futurePos = tPos + j
            if (futurePos >= td.size) break
            val futureDate = td[futurePos]
            var ceilingRaw: Double? = null
            var bindLabel: String? = null
            var bindBase: String? = null

            for (rule in rules) {
                for (n in 1..rule.window) {
                    val baseDate = td[futurePos - n]
                    val basePrice = price[baseDate]
                    val baseIndex = index[baseDate]
                    if (basePrice == null || baseIndex == null || baseIndex <= 0.0) continue
                    val cap = basePrice *
                        (1.0 + rule.threshold / 100.0 + (currentIndex - baseIndex) / baseIndex)
                    if (ceilingRaw == null || cap < ceilingRaw!!) {
                        ceilingRaw = cap
                        bindLabel = rule.label
                        bindBase = baseDate
                    }
                }
            }
            if (ceilingRaw == null || bindLabel == null || bindBase == null) break
            val safe = YidongConventions.triggerPrices(ceilingRaw!!).safe
            val previousClose = price[td[futurePos - 1]] ?: break
            val limitUp = YidongConventions.round2(previousClose * (1.0 + limitPct))
            val close = minOf(limitUp, safe)
            price[futureDate] = close
            val isBoard = close >= limitUp - 1e-9
            rows += BoardPathRow(
                date = futureDate,
                safe = safe,
                limitUp = limitUp,
                close = close,
                isBoard = isBoard,
                bindLabel = bindLabel,
                bindBase = bindBase,
                cumulativeChange = (close / anchorPrice - 1.0) * 100.0,
            )
        }
        if (rows.isEmpty()) {
            return BoardOutcome(null, "历史个股/指数日线不足，已跳过连板路径")
        }

        var leadCount = 0
        for (row in rows) {
            if (row.isBoard) leadCount++ else break
        }

        var longestCount = 0
        var longestStart = 0
        var currentCount = 0
        var currentStart = 0
        for ((indexInRows, row) in rows.withIndex()) {
            if (row.isBoard) {
                if (currentCount == 0) currentStart = indexInRows
                currentCount++
                if (currentCount > longestCount) {
                    longestCount = currentCount
                    longestStart = currentStart
                }
            } else {
                currentCount = 0
            }
        }

        var firstJump: BoardPathJump? = null
        for (indexInRows in 1 until rows.size) {
            val previous = rows[indexInRows - 1]
            val current = rows[indexInRows]
            if (current.safe > previous.safe * 1.03) {
                firstJump = BoardPathJump(
                    previousBindBase = previous.bindBase,
                    dayOffset = indexInRows + 1,
                    date = current.date,
                    previousSafe = previous.safe,
                    newSafe = current.safe,
                )
                break
            }
        }

        val tenDayThreshold = rules.firstOrNull { it.window == 10 }?.threshold ?: 100.0
        val coldStartCeiling = if (limitPct > 0.0) {
            floor(ln(1.0 + tenDayThreshold / 100.0) / ln(1.0 + limitPct)).toInt()
        } else {
            0
        }
        return BoardOutcome(
            BoardPathResult(
                rows = rows,
                leadCount = leadCount,
                longestCount = longestCount,
                longestStartIndex = longestStart,
                firstJump = firstJump,
                tenDayThreshold = tenDayThreshold,
                coldStartCeiling = coldStartCeiling,
                referenceDate = if (startDate != null) boardToday else null,
                referencePrice = if (startDate != null) anchorPrice else null,
            ),
            null,
        )
    }
}
