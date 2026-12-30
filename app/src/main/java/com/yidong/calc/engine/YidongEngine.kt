package com.yidong.calc.engine

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln

/**
 * Stable conventions copied from yidong_calc_core.py.  This object contains
 * no Android or network dependency and is intentionally public so the data
 * layer and parity tests can share the same code mapping and rounding rules.
 */
object YidongConventions {
    private val POW10 = doubleArrayOf(1.0, 10.0, 100.0, 1_000.0, 10_000.0, 100_000.0, 1_000_000.0)
    private val POW5_LONG = longArrayOf(1L, 5L, 25L, 125L, 625L)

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
        val len = code.length
        if (len == 9 && code[6] == '.' && code[0] in '0'..'9' && code[7] in 'A'..'Z' && code[8] in 'A'..'Z') {
            return code
        }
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
        val len = code.length
        if (len == 9 && code[6] == '.' && code[0] in '0'..'9' && code[7] in 'A'..'Z' && code[8] in 'A'..'Z') {
            return code
        }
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
        if (tsCode.length >= 3) {
            val c0 = tsCode[0]
            val c1 = tsCode[1]
            val c2 = tsCode[2]
            if (c0 == '8' || (c0 == '9' && c1 == '2')) return 0.30
            if ((c0 == '3' && c1 == '0' && (c2 == '0' || c2 == '1')) || (c0 == '6' && c1 == '8' && c2 == '8')) {
                return 0.20
            }
            return 0.10
        }
        val code = tsCode.substringBefore('.')
        return when {
            code.startsWith("8") || code.startsWith("92") -> 0.30
            code == "300" || code == "301" || code == "688" -> 0.20
            else -> 0.10
        }
    }

    fun isBeijing(tsCode: String): Boolean {
        if (tsCode.isEmpty()) return false
        return tsCode[0] == '8' || (tsCode.length >= 2 && tsCode[0] == '9' && tsCode[1] == '2')
    }

    /**
     * Python's round(x, ndigits) is half-even on the exact binary value of [value].
     *
     * For decimals 0..4 and normal stock/index magnitudes (< 1e9), uses exact 64-bit IEEE-754
     * mantissa*5^d bit-shift arithmetic (zero BigDecimal, zero allocation, handles exact binary
     * ties such as round(2.675, 2) == 2.67 bit-for-bit).
     */
    /**
     * Exact 64-bit integer scaled half-even rounding for `absVal >= 0.0` and `decimals in 0..4`.
     * Returns `-1L` if outside fast range (caller falls back to `pythonRound`).
     */
    internal fun pythonRoundScaledLong(absVal: Double, decimals: Int): Long {
        if (decimals !in 0..4 || !(absVal < 1e9)) return -1L
        if (absVal == 0.0) return 0L
        val bits = java.lang.Double.doubleToRawLongBits(absVal)
        val biasedExp = ((bits ushr 52) and 0x7FFL).toInt()
        if (biasedExp == 0) return 0L
        val e = biasedExp - 1075
        val s = -(e + decimals)
        if (s <= 0) {
            // Exact integer at this scale: absVal * 10^decimals fits in Long since absVal < 1e9 and 10^4 = 1e4 -> < 1e13
            return (absVal * POW10[decimals]).toLong()
        }
        if (s >= 64) return 0L
        val m = (bits and 0x000F_FFFF_FFFF_FFFFL) or 0x0010_0000_0000_0000L
        val prod = m * POW5_LONG[decimals]
        val quot = prod ushr s
        val rem = prod and ((1L shl s) - 1L)
        val half = 1L shl (s - 1)
        return when {
            rem > half -> quot + 1L
            rem < half -> quot
            else -> if ((quot and 1L) != 0L) quot + 1L else quot
        }
    }

    fun pythonRound(value: Double, decimals: Int): Double {
        require(decimals >= 0) { "decimals must be non-negative" }
        if (!value.isFinite() || value == 0.0) return value
        val negative = value < 0.0
        val absVal = if (negative) -value else value
        if (decimals <= 4 && absVal < 1e9) {
            val roundedInt = pythonRoundScaledLong(absVal, decimals)
            val res = roundedInt.toDouble() / POW10[decimals]
            return if (negative) -res else res
        }
        if (decimals <= 6 && absVal < 1e9) {
            val scale = POW10[decimals]
            val scaled = absVal * scale
            val r = Math.rint(scaled)
            if (abs(scaled - r) < 0.5 - 4.0 * Math.ulp(scaled) - 1e-12) {
                val res = r / scale
                return if (negative) -res else res
            }
        }
        val rounded = BigDecimal(value).setScale(decimals, RoundingMode.HALF_EVEN).toDouble()
        return if (rounded == 0.0 && negative) -0.0 else rounded
    }

    fun round2(value: Double): Double = pythonRound(value, 2)

    /** Equivalent to Python _trigger(raw_price). */
    fun triggerPrices(rawPrice: Double): TriggerPrices {
        val cents = triggerCents(rawPrice)
        val trigger = cents / 100.0
        val safe = if (cents > Int.MIN_VALUE) (cents - 1) / 100.0 else round2(trigger - 0.01)
        return TriggerPrices(trigger = trigger, safe = safe)
    }

    internal fun triggerCents(rawPrice: Double): Int {
        val raw100 = rawPrice * 100.0
        if (raw100.isFinite() && raw100 > -1e9 && raw100 < 1e9) {
            val f = floor(raw100)
            val frac = raw100 - f
            if (frac > 1e-5 && frac < 1.0 - 1e-5) {
                return f.toInt() + 1
            }
            if (frac < 4e-7) {
                return f.toInt()
            }
            if (frac > 1.0 - 4e-7) {
                return f.toInt() + 1
            }
        }
        return ceil(pythonRound(raw100, 6) - 1e-9).toInt()
    }
}

/**
 * Compact primitive-array projection of stock/index daily closes over the active
 * calendar slice `[minPos, maxPos]`. Eliminates HashMaps and O(N) bar scans inside
 * window, recent-trigger, board-path, and dodge loops.
 */
internal class AlignedPriceSeries(
    val minPos: Int,
    val maxPos: Int,
    val stockFloor: DoubleArray,
    val stockExact: DoubleArray,
    val indexFloor: DoubleArray,
    val indexExactFirst: DoubleArray,
    val indexExactLast: DoubleArray,
) {
    fun stockFloorAt(pos: Int): Double {
        val i = pos - minPos
        return if (i in stockFloor.indices) stockFloor[i] else Double.NaN
    }

    fun stockExactAt(pos: Int): Double {
        val i = pos - minPos
        return if (i in stockExact.indices) stockExact[i] else Double.NaN
    }

    fun indexFloorAt(pos: Int): Double {
        val i = pos - minPos
        return if (i in indexFloor.indices) indexFloor[i] else Double.NaN
    }

    fun indexExactFirstAt(pos: Int): Double {
        val i = pos - minPos
        return if (i in indexExactFirst.indices) indexExactFirst[i] else Double.NaN
    }

    fun indexExactLastAt(pos: Int): Double {
        val i = pos - minPos
        return if (i in indexExactLast.indices) indexExactLast[i] else Double.NaN
    }

    companion object {
        fun build(
            dates: List<String>,
            minPos: Int,
            maxPos: Int,
            stockBars: List<DailyBar>,
            indexBars: List<DailyBar>,
        ): AlignedPriceSeries {
            val span = (maxPos - minPos + 1).coerceAtLeast(0)
            val stockFloor = DoubleArray(span) { Double.NaN }
            val stockExact = DoubleArray(span) { Double.NaN }
            val indexFloor = DoubleArray(span) { Double.NaN }
            val indexExactFirst = DoubleArray(span) { Double.NaN }
            val indexExactLast = DoubleArray(span) { Double.NaN }
            if (span == 0) {
                return AlignedPriceSeries(minPos, maxPos, stockFloor, stockExact, indexFloor, indexExactFirst, indexExactLast)
            }

            // Binary-search starting bar index rather than scanning all earlier bars
            val firstDate = dates[minPos]
            val sCount = stockBars.size
            var sIdx = findFirstBarAtOrAfter(stockBars, firstDate)
            var lastStock = if (sIdx > 0) stockBars[sIdx - 1].close else Double.NaN
            for (i in 0 until span) {
                val date = dates[minPos + i]
                while (sIdx < sCount) {
                    val bar = stockBars[sIdx]
                    val cmp = bar.tradeDate.compareTo(date)
                    if (cmp > 0) break
                    lastStock = bar.close
                    if (cmp == 0) stockExact[i] = bar.close
                    sIdx++
                }
                stockFloor[i] = lastStock
            }

            val iCount = indexBars.size
            var idxPtr = findFirstBarAtOrAfter(indexBars, firstDate)
            var lastIndex = if (idxPtr > 0) indexBars[idxPtr - 1].close else Double.NaN
            for (i in 0 until span) {
                val date = dates[minPos + i]
                while (idxPtr < iCount) {
                    val bar = indexBars[idxPtr]
                    val cmp = bar.tradeDate.compareTo(date)
                    if (cmp > 0) break
                    lastIndex = bar.close
                    if (cmp == 0) {
                        if (indexExactFirst[i].isNaN()) indexExactFirst[i] = bar.close
                        indexExactLast[i] = bar.close
                    }
                    idxPtr++
                }
                indexFloor[i] = lastIndex
            }

            return AlignedPriceSeries(minPos, maxPos, stockFloor, stockExact, indexFloor, indexExactFirst, indexExactLast)
        }

        private fun findFirstBarAtOrAfter(bars: List<DailyBar>, targetDate: String): Int {
            var lo = 0
            var hi = bars.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (bars[mid].tradeDate < targetDate) lo = mid + 1 else hi = mid
            }
            return lo
        }
    }
}

/** Pure, deterministic implementation of yidong_calc_core.py. */
object YidongEngine {
    private val BSE_RULES = listOf(
        CalculationRule(30, 300.0, "30日300%"),
        CalculationRule(10, 150.0, "10日150%"),
    )
    private val MAIN_RULES = listOf(
        CalculationRule(30, 200.0, "30日200%"),
        CalculationRule(10, 100.0, "10日100%"),
    )

    private data class BoardOutcome(
        val path: BoardPathResult?,
        val skipReason: String?,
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

        val allDates = input.calendar.openTradeDates
        val latestTdPos = input.calendar.indexOfLastOnOrBefore(input.asOfDate)
        if (latestTdPos < 0) {
            return failure(tsCode, idxCode, stockName, "❌ 交易日历获取失败")
        }
        if (latestTdPos + 1 < 31) {
            return failure(tsCode, idxCode, stockName, "❌ 交易日不足31天")
        }
        val latestTd = allDates[latestTdPos]

        val stockBars = prepareBars(input.stockBars, latestTd)
            ?: return failure(tsCode, idxCode, stockName, "❌ $tsCode 日线含无效价格")
        if (stockBars.isEmpty()) {
            return failure(tsCode, idxCode, stockName, "❌ 无法获取 $tsCode 数据")
        }

        val indexBars = prepareBars(input.indexBars, latestTd)
            ?: return failure(tsCode, idxCode, stockName, "❌ $idxCode 指数日线含无效价格")
        if (indexBars.isEmpty()) {
            return failure(tsCode, idxCode, stockName, "❌ 无法获取 $idxCode 指数数据")
        }

        val latestStockBar = stockBars.last()
        val latestDaily = latestStockBar.tradeDate
        val previousStockBar = if (stockBars.size >= 2) stockBars[stockBars.size - 2] else null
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
            pPre = realtimeStock.preClose
            today = latestTd
            mode = "实时(${realtimeStock.source})"
        } else if (realtimeExpected) {
            warningsBeforeHeader +=
                "  ⚠️ 日线截至$latestDaily，腾讯/新浪实时均不可用，用最近收盘价"
        }

        var effectiveTdEnd = latestTdPos + 1
        var effectiveStockBars = stockBars
        var effectiveIndexBars = indexBars
        val dailyIndex = findFirstIndexClose(indexBars, today)
        val indexQuote = input.indexRealtime
            ?.takeIf { today == latestTd && (useRealtime || dailyIndex == null) && isUsableIndexQuote(it, today) }
        val indexNow: Double
        if (indexQuote != null) {
            indexNow = indexQuote.price
            indexNowSource = "${indexQuote.source}实时"
        } else if (dailyIndex != null) {
            indexNow = dailyIndex
        } else {
            val lastIndex = findLastBarOnOrBefore(indexBars, today)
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
            val targetPos = input.calendar.indexOfDate(requestedTarget)
            if (targetPos >= 0) {
                if (effectiveStockBars.last().tradeDate < today) {
                    val extended = ArrayList<DailyBar>(effectiveStockBars.size + 1)
                    extended.addAll(effectiveStockBars)
                    extended.add(
                        DailyBar(
                            tradeDate = today,
                            close = pNow,
                            preClose = pPre,
                            open = realtimeStock?.open,
                            high = realtimeStock?.high,
                            low = realtimeStock?.low,
                        ),
                    )
                    effectiveStockBars = extended
                }
                if (dailyIndex == null && indexQuote != null) {
                    val extendedIdx = ArrayList<DailyBar>(effectiveIndexBars.size + 1)
                    extendedIdx.addAll(effectiveIndexBars)
                    extendedIdx.add(DailyBar(tradeDate = today, close = indexQuote.price))
                    effectiveIndexBars = extendedIdx
                }
                val closedDate = today
                baselineDate = closedDate
                baselinePreClose = pPre
                today = requestedTarget
                effectiveTdEnd = targetPos + 1
                pPre = pNow
                mode = if (useRealtime) {
                    "待开盘(${shortMd(closedDate)}${realtimeStock!!.source}收)"
                } else {
                    "待开盘(${shortMd(closedDate)}收)"
                }
            }
        }

        val limitUp = YidongConventions.round2(pPre * (1.0 + limitPct))
        val effectiveTd = allDates.subList(0, effectiveTdEnd)
        val tPos = binarySearchLastOnOrBefore(effectiveTd, today)
        if (tPos < 0) {
            return failure(tsCode, idxCode, stockName, "❌ 无法定位交易日 $today")
        }

        val rules = if (YidongConventions.isBeijing(tsCode)) BSE_RULES else MAIN_RULES
        val maxWindow = 30
        // Cover all lookbacks needed by windows, recent triggers (up to 2*maxWindow + 1), and dodge recap.
        val seriesMinPos = maxOf(0, tPos - maxWindow * 2 - 2)
        val series = AlignedPriceSeries.build(
            dates = allDates,
            minPos = seriesMinPos,
            maxPos = tPos,
            stockBars = effectiveStockBars,
            indexBars = effectiveIndexBars,
        )

        val windowResults = ArrayList<WindowResult>(rules.size)
        val insufficientRuleWarnings = mutableListOf<String>()

        for (rule in rules) {
            if (tPos < rule.window) {
                insufficientRuleWarnings +=
                    "  ⚠️ 交易日不足${rule.window}天，跳过${rule.label}"
                continue
            }

            val thresholdFrac = rule.threshold / 100.0

            var hasToday = false
            var bestTodayPos = 0
            var bestTodayBasePrice = 0.0
            var bestTodayBaseIndex = 0.0
            var bestTodayIndexChange = 0.0
            var bestTodayDeviation = 0.0
            var bestTodayRaw = 0.0
            var bestTodayTrigger = Double.POSITIVE_INFINITY
            var bestTodaySafe = 0.0
            var bestTodayOffset = 0

            for (n in 1..rule.window) {
                val basePos = tPos - n
                val basePrice = series.stockFloorAt(basePos)
                val baseIndex = series.indexExactFirstAt(basePos)
                if (!(basePrice > 0.0) || !(baseIndex > 0.0)) continue
                val indexChange = (indexNow - baseIndex) / baseIndex
                val raw = basePrice * (1.0 + thresholdFrac + indexChange)
                val cents = YidongConventions.triggerCents(raw)
                val trigger = cents / 100.0
                if (!hasToday || trigger < bestTodayTrigger) {
                    hasToday = true
                    bestTodayPos = basePos
                    bestTodayBasePrice = basePrice
                    bestTodayBaseIndex = baseIndex
                    bestTodayIndexChange = indexChange
                    bestTodayDeviation = ((pNow - basePrice) / basePrice - indexChange) * 100.0
                    bestTodayRaw = raw
                    bestTodayTrigger = trigger
                    bestTodaySafe = (cents - 1) / 100.0
                    bestTodayOffset = n
                }
            }

            var hasTomorrow = false
            var bestTomPos = 0
            var bestTomBasePrice = 0.0
            var bestTomRaw = 0.0
            var bestTomTrigger = Double.POSITIVE_INFINITY
            var bestTomSafe = 0.0
            var bestTomOffset = 0

            for (n in 1..rule.window) {
                val basePos = tPos - n + 1
                val basePrice = series.stockFloorAt(basePos)
                val baseIndex = series.indexExactFirstAt(basePos)
                if (!(basePrice > 0.0) || !(baseIndex > 0.0)) continue
                val indexChange = (indexNow - baseIndex) / baseIndex
                val raw = basePrice * (1.0 + thresholdFrac + indexChange)
                val cents = YidongConventions.triggerCents(raw)
                val trigger = cents / 100.0
                if (!hasTomorrow || trigger < bestTomTrigger) {
                    hasTomorrow = true
                    bestTomPos = basePos
                    bestTomBasePrice = basePrice
                    bestTomRaw = raw
                    bestTomTrigger = trigger
                    bestTomSafe = (cents - 1) / 100.0
                    bestTomOffset = n
                }
            }

            if (hasToday && hasTomorrow) {
                windowResults += WindowResult(
                    label = rule.label,
                    threshold = rule.threshold,
                    baseDate = effectiveTd[bestTodayPos],
                    basePrice = bestTodayBasePrice,
                    baseIndex = bestTodayBaseIndex,
                    currentIndex = indexNow,
                    indexChange = bestTodayIndexChange,
                    deviation = bestTodayDeviation,
                    rawTrigger = bestTodayRaw,
                    trigger = bestTodayTrigger,
                    safe = bestTodaySafe,
                    baseDateTomorrow = effectiveTd[bestTomPos],
                    basePriceTomorrow = bestTomBasePrice,
                    rawTriggerTomorrow = bestTomRaw,
                    triggerTomorrow = bestTomTrigger,
                    safeTomorrow = bestTomSafe,
                    baseOffset = bestTodayOffset,
                    baseOffsetTomorrow = bestTomOffset,
                )
            }
        }

        val recentTriggers = calculateRecentTriggers(
            calendar = input.calendar,
            series = series,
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
            series = series,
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
            tPos = tPos,
            today = today,
            baselineDate = baselineDate,
            stockBars = effectiveStockBars,
            series = series,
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

    /**
     * Single-pass filter + sort + positivity check. Returns [bars] directly (zero copy)
     * when bars are already sorted ascending and all <= [latestTd], or `null` if any
     * qualifying bar has an invalid close price.
     */
    private fun prepareBars(bars: List<DailyBar>, latestTd: String): List<DailyBar>? {
        val n = bars.size
        if (n == 0) return emptyList()
        var allInRange = true
        var alreadySorted = true
        var prevDate: String? = null
        for (i in 0 until n) {
            val bar = bars[i]
            val d = bar.tradeDate
            if (d <= latestTd) {
                if (!bar.close.isFinite() || bar.close <= 0.0) return null
                if (prevDate != null && prevDate > d) alreadySorted = false
                prevDate = d
            } else {
                allInRange = false
            }
        }
        if (allInRange && alreadySorted) return bars
        val filtered = ArrayList<DailyBar>(n)
        for (i in 0 until n) {
            val bar = bars[i]
            if (bar.tradeDate <= latestTd) filtered.add(bar)
        }
        if (!alreadySorted) filtered.sortBy { it.tradeDate }
        return filtered
    }

    private fun findFirstIndexClose(bars: List<DailyBar>, date: String): Double? {
        var lo = 0
        var hi = bars.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val cmp = bars[mid].tradeDate.compareTo(date)
            if (cmp < 0) {
                lo = mid + 1
            } else if (cmp > 0) {
                hi = mid - 1
            } else {
                found = mid
                hi = mid - 1 // keep searching left for first occurrence
            }
        }
        return if (found >= 0) bars[found].close else null
    }

    private fun findLastBarOnOrBefore(bars: List<DailyBar>, date: String): DailyBar? {
        var lo = 0
        var hi = bars.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (bars[mid].tradeDate <= date) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return if (found >= 0) bars[found] else null
    }

    private fun binarySearchLastOnOrBefore(dates: List<String>, target: String): Int {
        val idx = dates.binarySearch(target)
        return if (idx >= 0) idx else (-idx - 1) - 1
    }

    private fun isUsableStockQuote(quote: RealtimeQuote, date: String): Boolean =
        quote.tradeDate == date &&
            quote.price.isFinite() && quote.price > 0.0 &&
            quote.preClose.isFinite() && quote.preClose > 0.0

    private fun isUsableIndexQuote(quote: IndexRealtimeQuote, date: String): Boolean =
        quote.tradeDate == date && quote.price.isFinite() && quote.price > 0.0

    private fun shortMd(ymd: String): String =
        if (ymd.length == 8) "${ymd.substring(4, 6)}-${ymd.substring(6, 8)}" else ymd

    private fun calculateRecentTriggers(
        calendar: TradingCalendar,
        series: AlignedPriceSeries,
        today: String,
        currentPrice: Double,
        currentIndex: Double,
        currentIsRealtime: Boolean,
        evaluateCurrentAsBar: Boolean,
        rules: List<CalculationRule>,
    ): List<RecentTrigger> {
        val dates = calendar.openTradeDates
        val todayPosition = calendar.indexOfDate(today)
        if (todayPosition < 0) return emptyList()
        val scanEnd = if (evaluateCurrentAsBar) todayPosition else todayPosition - 1
        if (scanEnd < 0) return emptyList()

        val result = ArrayList<RecentTrigger>(rules.size)
        val sf = series.stockFloor
        val se = series.stockExact
        val ie = series.indexExactLast
        val minPos = series.minPos
        val span = sf.size

        for (rIdx in 0 until rules.size) {
            val rule = rules[rIdx]
            val fullScanStart = maxOf(rule.window, todayPosition - rule.window - 1)
            // Only events with `todayPosition - position <= RECENT_TRIGGER_DISPLAY_DAYS` survive.
            // We only need one valid observation immediately before `todayPosition - RECENT_TRIGGER_DISPLAY_DAYS`
            // to detect whether the retention boundary day itself is a false -> true crossing.
            val earliestReported = maxOf(fullScanStart, todayPosition - RECENT_TRIGGER_DISPLAY_DAYS)
            var scanStart = earliestReported
            var probe = earliestReported - 1
            while (probe >= fullScanStart) {
                val pi = probe - minPos
                if (pi in 0 until span && se[pi] > 0.0 && ie[pi] > 0.0) {
                    scanStart = probe
                    break
                }
                probe--
            }

            var previousTriggered = -1 // -1 = null, 0 = false, 1 = true
            var hasEvent = false
            var eventPos = 0
            var eventDev = 0.0
            var eventRealtime = false
            val win = rule.window
            val threshold = rule.threshold

            for (position in scanStart..scanEnd) {
                val isCurrent = evaluateCurrentAsBar && position == todayPosition
                val posIdx = position - minPos
                val stockPrice = if (isCurrent) currentPrice else if (posIdx in 0 until span) se[posIdx] else Double.NaN
                if (!(stockPrice > 0.0)) continue
                val indexPrice = if (isCurrent) currentIndex else if (posIdx in 0 until span) ie[posIdx] else Double.NaN
                if (!(indexPrice > 0.0)) continue

                var maxDeviation = Double.NEGATIVE_INFINITY
                for (offset in 1..win) {
                    val bi = posIdx - offset
                    if (bi < 0 || bi >= span) continue
                    val baseStock = sf[bi]
                    val baseIndex = ie[bi]
                    if (!(baseStock > 0.0) || !(baseIndex > 0.0)) continue
                    val deviation = (
                        (stockPrice - baseStock) / baseStock -
                            (indexPrice - baseIndex) / baseIndex
                        ) * 100.0
                    if (deviation > maxDeviation) {
                        maxDeviation = deviation
                    }
                }

                if (maxDeviation == Double.NEGATIVE_INFINITY) continue
                val triggered = maxDeviation >= threshold
                if (previousTriggered == 0 && triggered) {
                    hasEvent = true
                    eventPos = position
                    eventDev = maxDeviation
                    eventRealtime = isCurrent && currentIsRealtime
                }
                previousTriggered = if (triggered) 1 else 0
            }

            if (!hasEvent) continue
            val tradingDaysAgo = todayPosition - eventPos
            if (tradingDaysAgo > RECENT_TRIGGER_DISPLAY_DAYS) continue
            result += RecentTrigger(
                ruleLabel = rule.label,
                triggerDate = dates[eventPos],
                threshold = threshold,
                deviation = eventDev,
                tradingDaysAgo = tradingDaysAgo,
                displayTradingDays = RECENT_TRIGGER_DISPLAY_DAYS,
                displayThroughDate = dates.getOrNull(eventPos + RECENT_TRIGGER_DISPLAY_DAYS),
                isRealtime = eventRealtime,
            )
        }

        if (result.size > 1) {
            result.sortWith(
                compareBy<RecentTrigger> { it.tradingDaysAgo }
                    .thenBy { it.displayTradingDays },
            )
        }
        return result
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
        series: AlignedPriceSeries,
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
        val tPos: Int
        val boardToday: String
        if (startDate == null) {
            tPos = calendar.indexOfLastOnOrBefore(today)
            if (tPos < 0) return BoardOutcome(null, "交易日历无法定位当前交易日")
            boardToday = td[tPos]
        } else {
            val firstPosition = calendar.indexOfFirstOnOrAfter(startDate)
            if (firstPosition < 1) return BoardOutcome(null, "交易日历无法定位连板起算日及其上一交易日")
            tPos = firstPosition - 1
            boardToday = td[tPos]
        }
        if (boardToday > today) {
            return BoardOutcome(null, "行情仅截至$today，缺少$boardToday 的收盘基准，已跳过连板路径")
        }
        val anchorPrice = if (boardToday < today) previousClose else currentPrice
        val anchorIndex = if (boardToday < today) {
            val cached = series.indexFloorAt(tPos)
            if (!cached.isNaN()) cached
            else findLastBarOnOrBefore(indexBars, boardToday)?.close
                ?: return BoardOutcome(null, "缺少连板起算日前的指数收盘基准")
        } else {
            currentIndex
        }

        val maxWindow = rules.maxOf { it.window }
        if (tPos < maxWindow) {
            return BoardOutcome(null, "历史交易日不足${maxWindow}天")
        }
        if (td.size - tPos - 1 < horizon) {
            return BoardOutcome(null, "未来交易日不足${horizon}个，已跳过连板路径")
        }

        val minPos = tPos - maxWindow
        val span = maxWindow + horizon + 1
        val price = DoubleArray(span) { Double.NaN }
        val index = DoubleArray(span) { Double.NaN }

        if (minPos >= series.minPos && tPos - 1 <= series.maxPos) {
            // Zero-walk fast path: reuse already-aligned series directly!
            val off = minPos - series.minPos
            System.arraycopy(series.stockFloor, off, price, 0, maxWindow)
            System.arraycopy(series.indexFloor, off, index, 0, maxWindow)
        } else {
            val sCount = stockBars.size
            var sPtr = 0
            var lastStock = Double.NaN
            val minDate = td[minPos]
            while (sPtr < sCount && stockBars[sPtr].tradeDate < minDate) {
                lastStock = stockBars[sPtr].close
                sPtr++
            }
            for (i in 0 until maxWindow) {
                val d = td[minPos + i]
                while (sPtr < sCount) {
                    val cmp = stockBars[sPtr].tradeDate.compareTo(d)
                    if (cmp > 0) break
                    if (cmp == 0) lastStock = stockBars[sPtr].close
                    sPtr++
                }
                price[i] = lastStock
            }

            val iCount = indexBars.size
            var iPtr = 0
            var lastIndex = Double.NaN
            while (iPtr < iCount && indexBars[iPtr].tradeDate < minDate) {
                lastIndex = indexBars[iPtr].close
                iPtr++
            }
            for (i in 0 until maxWindow) {
                val d = td[minPos + i]
                while (iPtr < iCount) {
                    val cmp = indexBars[iPtr].tradeDate.compareTo(d)
                    if (cmp > 0) break
                    if (cmp == 0) lastIndex = indexBars[iPtr].close
                    iPtr++
                }
                index[i] = lastIndex
            }
        }
        price[maxWindow] = anchorPrice
        index[maxWindow] = anchorIndex
        for (j in 1..horizon) {
            index[maxWindow + j] = currentIndex
        }

        // Precompute per-rule cap values for each base slot; each base slot's cap never changes across j.
        val ruleCount = rules.size
        val caps = Array(ruleCount) { DoubleArray(span) { Double.NaN } }
        for (r in 0 until ruleCount) {
            val thresholdFrac = rules[r].threshold / 100.0
            val ruleCaps = caps[r]
            for (k in 0..maxWindow) {
                val bp = price[k]
                val bi = index[k]
                if (!bp.isNaN() && bi > 0.0) {
                    ruleCaps[k] = bp * (1.0 + thresholdFrac + (currentIndex - bi) / bi)
                }
            }
        }

        val rows = ArrayList<BoardPathRow>(horizon)
        val limitMult = 1.0 + limitPct
        for (j in 1..horizon) {
            val futureLocal = maxWindow + j
            val futurePos = tPos + j
            if (futurePos >= td.size) break
            val futureDate = td[futurePos]
            var ceilingRaw = Double.POSITIVE_INFINITY
            var bindRuleIdx = -1
            var bindBaseLocal = -1

            for (r in 0 until ruleCount) {
                val win = rules[r].window
                val ruleCaps = caps[r]
                for (n in 1..win) {
                    val baseLocal = futureLocal - n
                    val cap = ruleCaps[baseLocal]
                    if (cap < ceilingRaw) {
                        ceilingRaw = cap
                        bindRuleIdx = r
                        bindBaseLocal = baseLocal
                    }
                }
            }
            if (bindRuleIdx < 0) break
            val safe = YidongConventions.triggerPrices(ceilingRaw).safe
            val prevClose = price[futureLocal - 1]
            if (prevClose.isNaN()) break
            val limitUp = YidongConventions.round2(prevClose * limitMult)
            val close = if (limitUp < safe) limitUp else safe
            price[futureLocal] = close
            for (r in 0 until ruleCount) {
                val thresholdFrac = rules[r].threshold / 100.0
                caps[r][futureLocal] = close * (1.0 + thresholdFrac + (currentIndex - currentIndex) / currentIndex)
            }
            val isBoard = close >= limitUp - 1e-9
            rows += BoardPathRow(
                date = futureDate,
                safe = safe,
                limitUp = limitUp,
                close = close,
                isBoard = isBoard,
                bindLabel = rules[bindRuleIdx].label,
                bindBase = td[minPos + bindBaseLocal],
                cumulativeChange = (close / anchorPrice - 1.0) * 100.0,
            )
        }
        if (rows.isEmpty()) {
            return BoardOutcome(null, "历史个股/指数日线不足，已跳过连板路径")
        }

        var leadCount = 0
        for (i in 0 until rows.size) {
            if (rows[i].isBoard) leadCount++ else break
        }

        var longestCount = 0
        var longestStart = 0
        var currentCount = 0
        var currentStart = 0
        for (i in 0 until rows.size) {
            if (rows[i].isBoard) {
                if (currentCount == 0) currentStart = i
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
        for (i in 1 until rows.size) {
            val previous = rows[i - 1]
            val current = rows[i]
            if (current.safe > previous.safe * 1.03) {
                firstJump = BoardPathJump(
                    previousBindBase = previous.bindBase,
                    dayOffset = i + 1,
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
