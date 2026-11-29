package com.yidong.calc.engine

import java.util.Locale
import kotlin.math.abs

/**
 * Real-time and pre-open evaluation of the Longhui S1 "绕异动" (dodge anomaly) window.
 *
 * Uses the 10-day S1 shape requirements in `lib/signal/yidong_sell_rule.py`:
 * - `DODGE_DEV10_MIN = 95.0` and `DODGE_CONT_DEV10_MIN = 97.0`.
 * - `DODGE_UPPER_SHADOW_MAX = 3.0` (`(high - close) / preClose * 100 <= 3.0`)
 * - `DODGE_BODY_MIN = 3.0` (`(close - open) / preClose * 100 >= 3.0`)
 * - Must not trigger severe anomaly (`triggered == false`), must be unsealed (`close < limitUp`),
 *   and must hold `MA5` (`close >= MA5`).
 */
internal object DodgeAnalyzer {
    private const val TRIGGER_EPS = 1e-9
    private const val DEV10_MIN_FIRST = 95.0
    private const val DEV10_MIN_CONTINUE = 97.0
    private const val NEAR_DEV10_MARGIN = 5.0
    private const val UPPER_SHADOW_MAX_PCT = 3.0
    private const val BODY_MIN_PCT = 3.0
    private const val FIRST_ENTRY_BLOCKED = "昨日未压10日线，不可首入"

    fun analyze(
        effectiveTd: List<String>,
        tPos: Int,
        today: String,
        baselineDate: String?,
        stockBars: List<DailyBar>,
        dailyIndexByDate: Map<String, DailyBar>,
        pNow: Double,
        pPre: Double,
        openNow: Double?,
        highNow: Double?,
        indexNow: Double,
        limitPct: Double,
        limitUp: Double,
        rules: List<CalculationRule>,
        windowResults: List<WindowResult>,
        tail: TailStrategy,
    ): DodgeAnalysis? {
        val tenDayRule = rules.firstOrNull { it.window == 10 } ?: return null
        val tenDayWindow = windowResults.firstOrNull { it.label == tenDayRule.label } ?: return null
        if (tPos < tenDayRule.window) return null

        val stockCloseOnOrBefore: (String) -> Double? = { date ->
            stockBars.lastOrNull { it.tradeDate <= date }?.close
        }
        val indexExact: (String) -> Double? = { date -> dailyIndexByDate[date]?.close }

        val isPreview = baselineDate != null
        val dev10MinFirst = DEV10_MIN_FIRST
        val dev10MinContinue = DEV10_MIN_CONTINUE
        val dev10Near = tenDayRule.threshold - NEAR_DEV10_MARGIN

        val prevDay = effectiveTd[tPos - 1]
        val prevIndex = indexExact(prevDay) ?: return null
        val prev10dTrigger = minPriceForDeviation(
            evalPos = tPos,
            window = tenDayRule.window,
            targetDeviationPct = tenDayRule.threshold,
            evalIndex = prevIndex,
            effectiveTd = effectiveTd,
            stockCloseOnOrBefore = stockCloseOnOrBefore,
            indexExact = indexExact,
        ) ?: return null
        val prevWall = prev10dTrigger <= limitUp + TRIGGER_EPS
        val todayRealtimeWall = tenDayWindow.trigger <= limitUp + TRIGGER_EPS
        val tomorrowWall = tenDayWindow.triggerTomorrow <= tail.nextLimitUp + TRIGGER_EPS

        val firstDeviationFloor = minPriceForDeviation(
            evalPos = tPos,
            window = tenDayRule.window,
            targetDeviationPct = dev10MinFirst,
            evalIndex = indexNow,
            effectiveTd = effectiveTd,
            stockCloseOnOrBefore = stockCloseOnOrBefore,
            indexExact = indexExact,
        ) ?: return null
        val continueDeviationFloor = minPriceForDeviation(
            evalPos = tPos,
            window = tenDayRule.window,
            targetDeviationPct = dev10MinContinue,
            evalIndex = indexNow,
            effectiveTd = effectiveTd,
            stockCloseOnOrBefore = stockCloseOnOrBefore,
            indexExact = indexExact,
        ) ?: return null

        val barsBeforeEval = stockBars.filter { it.tradeDate < today }
        val sum4 = if (barsBeforeEval.size >= 4) {
            barsBeforeEval.takeLast(4).sumOf { it.close }
        } else {
            null
        }
        val ma5Floor = sum4?.let { YidongConventions.triggerPrices(it / 4.0).trigger }
        val ma5Current = if (sum4 != null && !isPreview) {
            YidongConventions.round2((sum4 + pNow) / 5.0)
        } else {
            null
        }
        val aboveMa5 = if (sum4 != null && !isPreview) {
            pNow + TRIGGER_EPS >= sum4 / 4.0
        } else {
            null
        }

        val evalOpen = if (isPreview) null else openNow?.takeIf { it.isFinite() && it > 0.0 }
        val evalHigh = if (isPreview) null else highNow?.takeIf { it.isFinite() && it > 0.0 }
        val currentDev10 = tenDayWindow.deviation
        val dev10AtHigh = evalHigh?.let {
            maxDeviationAtPrice(
                evalPos = tPos,
                window = tenDayRule.window,
                price = it,
                evalIndex = indexNow,
                effectiveTd = effectiveTd,
                stockCloseOnOrBefore = stockCloseOnOrBefore,
                indexExact = indexExact,
            )
        }

        val baselineRecap = if (isPreview && baselineDate != null && tPos >= tenDayRule.window + 1) {
            evaluateBaselineRecap(
                baselinePos = tPos - 1,
                baselineDate = baselineDate,
                effectiveTd = effectiveTd,
                stockBars = stockBars,
                indexExact = indexExact,
                rules = rules,
                tenDayRule = tenDayRule,
                limitPct = limitPct,
                dev10MinFirst = dev10MinFirst,
                dev10MinContinue = dev10MinContinue,
            )
        } else {
            null
        }

        val isRelevant = prevWall ||
            todayRealtimeWall ||
            tomorrowWall ||
            currentDev10 + TRIGGER_EPS >= dev10Near ||
            (dev10AtHigh != null && dev10AtHigh + TRIGGER_EPS >= dev10MinContinue) ||
            (baselineRecap != null && (baselineRecap.qualifiesFirst || baselineRecap.qualifiesContinue))
        if (!isRelevant) return null

        val tightTrigger = tail.trigger
        val tightSafe = tail.safeHighest
        val tightHang = tail.saferBuy
        val unsealedMax = YidongConventions.round2(limitUp - 0.01)
        val dodgeCeil = minOf(tightSafe, unsealedMax)

        val maxShadowYuan = pPre * (UPPER_SHADOW_MAX_PCT / 100.0)
        val minBodyYuan = pPre * (BODY_MIN_PCT / 100.0)

        val currentShadowYuan = evalHigh?.let { (it - pNow).coerceAtLeast(0.0) }
        val currentShadowPct = currentShadowYuan?.let { it / pPre * 100.0 }
        val currentBodyYuan = evalOpen?.let { pNow - it }
        val currentBodyPct = currentBodyYuan?.let { it / pPre * 100.0 }

        val bodyMinClose = evalOpen?.let { YidongConventions.triggerPrices(it + minBodyYuan).trigger }
        val shadowMinClose = evalHigh?.let { YidongConventions.triggerPrices(it - maxShadowYuan).trigger }

        val requiredFloor = listOfNotNull(firstDeviationFloor, ma5Floor, bodyMinClose, shadowMinClose).max()
        val hasValidFirstBand = prevWall && firstDeviationFloor <= dodgeCeil + TRIGGER_EPS
        val hasReachableFirstBand = hasValidFirstBand && requiredFloor <= dodgeCeil + TRIGGER_EPS

        val isTriggeredNow = !isPreview && windowResults.any { it.deviation + TRIGGER_EPS >= it.threshold }
        val isSealedNow = !isPreview && pNow + TRIGGER_EPS >= limitUp

        val blockerReason = when {
            !prevWall -> FIRST_ENTRY_BLOCKED
            hasReachableFirstBand -> null
            else -> resolveBlockerReason(
                firstDeviationFloor = firstDeviationFloor,
                tightTrigger = tightTrigger,
                tightSafe = tightSafe,
                tightRuleLabel = tail.binding.label,
                unsealedMax = unsealedMax,
                dodgeCeil = dodgeCeil,
                dev10MinFirst = dev10MinFirst,
                evalHigh = evalHigh,
                shadowMinClose = shadowMinClose,
                bodyMinClose = bodyMinClose,
                ma5Floor = ma5Floor,
            )
        }

        val qualifiesFirstNow = !isPreview &&
            prevWall &&
            !isTriggeredNow &&
            !isSealedNow &&
            aboveMa5 == true &&
            currentDev10 + TRIGGER_EPS >= dev10MinFirst &&
            currentShadowPct != null && currentShadowPct <= UPPER_SHADOW_MAX_PCT + TRIGGER_EPS &&
            currentBodyPct != null && currentBodyPct + TRIGGER_EPS >= BODY_MIN_PCT

        val qualifiesContinueNow = !isPreview &&
            !isTriggeredNow &&
            !isSealedNow &&
            aboveMa5 == true &&
            currentDev10 + TRIGGER_EPS >= dev10MinContinue &&
            (prevWall || (currentBodyPct != null && currentBodyPct > TRIGGER_EPS))

        val needNewHigh = !isPreview &&
            evalHigh != null &&
            hasReachableFirstBand &&
            requiredFloor > evalHigh + TRIGGER_EPS

        val outcome = when {
            isPreview && !prevWall && tomorrowWall && currentDev10 + TRIGGER_EPS < dev10Near ->
                DodgeOutcome.TOMORROW_PREVIEW
            isPreview -> DodgeOutcome.PRE_OPEN_WATCH
            isTriggeredNow -> DodgeOutcome.TRIGGERED_ANOMALY
            isSealedNow -> DodgeOutcome.SEALED_LIMIT_UP
            prevWall && !hasReachableFirstBand -> DodgeOutcome.FIRST_IMPOSSIBLE
            prevWall && qualifiesFirstNow -> DodgeOutcome.FIRST_QUALIFIED
            prevWall -> DodgeOutcome.FIRST_NEED_RALLY
            !prevWall && qualifiesContinueNow -> DodgeOutcome.CONTINUE_QUALIFIED
            tomorrowWall && currentDev10 + TRIGGER_EPS < dev10MinContinue -> DodgeOutcome.TOMORROW_PREVIEW
            else -> DodgeOutcome.CONTINUE_WATCH
        }

        val md = shortMd(today)
        val badgeText = when (outcome) {
            DodgeOutcome.TRIGGERED_ANOMALY -> "已触严重异动"
            DodgeOutcome.SEALED_LIMIT_UP -> "当前已封板"
            DodgeOutcome.FIRST_QUALIFIED -> "已入绕异动带"
            DodgeOutcome.FIRST_NEED_RALLY -> when {
                pNow + TRIGGER_EPS < requiredFloor -> "需拉 +${f2(requiredFloor - pNow)} 元"
                evalOpen == null || evalHigh == null -> "待确认形态"
                else -> "今日压10日线"
            }
            DodgeOutcome.FIRST_IMPOSSIBLE -> "今日窗口关闭"
            DodgeOutcome.CONTINUE_QUALIFIED -> "仅续持 · 已达标"
            DodgeOutcome.CONTINUE_WATCH -> "仅续持 · 未达标"
            DodgeOutcome.PRE_OPEN_WATCH -> if (prevWall) "$md 压10日线" else "仅看续持"
            DodgeOutcome.TOMORROW_PREVIEW -> if (isPreview) "下日进压顶窗" else "明日进压顶窗"
        }

        val verdictText = buildVerdictText(
            outcome = outcome,
            isPreview = isPreview,
            prevWall = prevWall,
            todayRealtimeWall = todayRealtimeWall,
            pNow = pNow,
            limitUp = limitUp,
            nextLimitUp = tail.nextLimitUp,
            tenDayWindow = tenDayWindow,
            tightTrigger = tightTrigger,
            tightHang = tightHang,
            tightRuleLabel = tail.binding.label,
            continueDeviationFloor = continueDeviationFloor,
            requiredFloor = requiredFloor,
            dodgeCeil = dodgeCeil,
            maxShadowYuan = maxShadowYuan,
            needNewHigh = needNewHigh,
            blockerReason = blockerReason,
            today = today,
            dev10MinContinue = dev10MinContinue,
            currentDev10 = currentDev10,
            aboveMa5 = aboveMa5,
            ma5Floor = ma5Floor,
        )

        val conditions = buildConditions(
            isPreview = isPreview,
            prevWall = prevWall,
            isTriggeredNow = isTriggeredNow,
            isSealedNow = isSealedNow,
            pNow = pNow,
            pPre = pPre,
            limitUp = limitUp,
            dev10MinFirst = dev10MinFirst,
            currentDev10 = currentDev10,
            firstDeviationFloor = firstDeviationFloor,
            requiredFloor = requiredFloor,
            dodgeCeil = dodgeCeil,
            hasValidFirstBand = hasValidFirstBand,
            hasReachableFirstBand = hasReachableFirstBand,
            tightRuleLabel = tail.binding.label,
            maxShadowYuan = maxShadowYuan,
            minBodyYuan = minBodyYuan,
            evalOpen = evalOpen,
            evalHigh = evalHigh,
            currentShadowYuan = currentShadowYuan,
            currentShadowPct = currentShadowPct,
            currentBodyYuan = currentBodyYuan,
            currentBodyPct = currentBodyPct,
            bodyMinClose = bodyMinClose,
            shadowMinClose = shadowMinClose,
            ma5Current = ma5Current,
            ma5Floor = ma5Floor,
            aboveMa5 = aboveMa5,
        )

        return DodgeAnalysis(
            evalDate = today,
            isPreviewSession = isPreview,
            prevWall = prevWall,
            todayRealtimeWall = todayRealtimeWall,
            tomorrowWall = tomorrowWall,
            outcome = outcome,
            badgeText = badgeText,
            verdictText = verdictText,
            dev10MinFirst = dev10MinFirst,
            dev10MinContinue = dev10MinContinue,
            currentDev10 = currentDev10,
            dev10AtHigh = dev10AtHigh,
            firstDeviationFloor = firstDeviationFloor,
            continueDeviationFloor = continueDeviationFloor,
            tightTrigger = tightTrigger,
            tightSafe = tightSafe,
            tightHang = tightHang,
            tightRuleLabel = tail.binding.label,
            tenDayTrigger = tenDayWindow.trigger,
            tenDaySafe = tenDayWindow.safe,
            tenDayTriggerTomorrow = tenDayWindow.triggerTomorrow,
            tenDaySafeTomorrow = tenDayWindow.safeTomorrow,
            limitUp = limitUp,
            nextLimitUp = tail.nextLimitUp,
            dodgeCeil = dodgeCeil,
            requiredFloor = requiredFloor,
            hasValidFirstBand = hasValidFirstBand,
            hasReachableFirstBand = hasReachableFirstBand,
            blockerReason = blockerReason,
            ma5Current = ma5Current,
            ma5Floor = ma5Floor,
            aboveMa5 = aboveMa5,
            openPrice = evalOpen,
            highPrice = evalHigh,
            maxShadowYuan = maxShadowYuan,
            minBodyYuan = minBodyYuan,
            currentShadowYuan = currentShadowYuan,
            currentShadowPct = currentShadowPct,
            currentBodyYuan = currentBodyYuan,
            currentBodyPct = currentBodyPct,
            bodyMinClose = bodyMinClose,
            shadowMinClose = shadowMinClose,
            needNewHigh = needNewHigh,
            conditions = conditions,
            baselineRecap = baselineRecap,
        )
    }

    private fun evaluateBaselineRecap(
        baselinePos: Int,
        baselineDate: String,
        effectiveTd: List<String>,
        stockBars: List<DailyBar>,
        indexExact: (String) -> Double?,
        rules: List<CalculationRule>,
        tenDayRule: CalculationRule,
        limitPct: Double,
        dev10MinFirst: Double,
        dev10MinContinue: Double,
    ): DodgeRecap? {
        val bar = stockBars.lastOrNull { it.tradeDate == baselineDate } ?: return null
        val indexClose = indexExact(baselineDate) ?: return null
        val stockCloseOnOrBefore: (String) -> Double? = { date ->
            stockBars.lastOrNull { it.tradeDate <= date }?.close
        }
        val prevDay = effectiveTd[baselinePos - 1]
        val preClose = bar.preClose?.takeIf { it.isFinite() && it > 0.0 }
            ?: stockCloseOnOrBefore(prevDay)
            ?: return null
        val prevIndex = indexExact(prevDay) ?: return null
        val baselineLimitUp = YidongConventions.round2(preClose * (1.0 + limitPct))
        val prev10dTrig = minPriceForDeviation(
            evalPos = baselinePos,
            window = tenDayRule.window,
            targetDeviationPct = tenDayRule.threshold,
            evalIndex = prevIndex,
            effectiveTd = effectiveTd,
            stockCloseOnOrBefore = stockCloseOnOrBefore,
            indexExact = indexExact,
        ) ?: return null
        val prevWall = prev10dTrig <= baselineLimitUp + TRIGGER_EPS

        var dev10: Double? = null
        var triggered = false
        for (rule in rules) {
            if (baselinePos < rule.window) continue
            val dev = maxDeviationAtPrice(
                evalPos = baselinePos,
                window = rule.window,
                price = bar.close,
                evalIndex = indexClose,
                effectiveTd = effectiveTd,
                stockCloseOnOrBefore = stockCloseOnOrBefore,
                indexExact = indexExact,
            ) ?: continue
            if (rule.window == 10) dev10 = dev
            if (dev + TRIGGER_EPS >= rule.threshold) triggered = true
        }
        val actualDev10 = dev10 ?: return null
        val sealed = bar.close + TRIGGER_EPS >= baselineLimitUp

        val barsBefore = stockBars.filter { it.tradeDate < baselineDate }
        val aboveMa5 = if (barsBefore.size >= 4) {
            bar.close + TRIGGER_EPS >= barsBefore.takeLast(4).sumOf { it.close } / 4.0
        } else {
            null
        }
        val openPx = bar.open?.takeIf { it.isFinite() && it > 0.0 }
        val highPx = bar.high?.takeIf { it.isFinite() && it > 0.0 }
        val upperShadowPct = highPx?.let { (it - bar.close).coerceAtLeast(0.0) / preClose * 100.0 }
        val bodyPct = openPx?.let { (bar.close - it) / preClose * 100.0 }

        val qualifiesFirst = prevWall &&
            !triggered &&
            !sealed &&
            aboveMa5 == true &&
            actualDev10 + TRIGGER_EPS >= dev10MinFirst &&
            upperShadowPct != null && upperShadowPct <= UPPER_SHADOW_MAX_PCT + TRIGGER_EPS &&
            bodyPct != null && bodyPct + TRIGGER_EPS >= BODY_MIN_PCT

        val qualifiesContinue = !triggered &&
            !sealed &&
            aboveMa5 == true &&
            actualDev10 + TRIGGER_EPS >= dev10MinContinue &&
            (prevWall || (bodyPct != null && bodyPct > TRIGGER_EPS))

        if (!prevWall && !triggered && actualDev10 + TRIGGER_EPS < dev10MinContinue - 2.0) {
            return null
        }

        val md = shortMd(baselineDate)
        val summary = when {
            triggered -> "$md 收盘复核：已触严重异动（收 ${f2(bar.close)} · 偏离 ${f1(actualDev10)}%），不属绕异动"
            sealed -> "$md 收盘复核：已封涨停（${f2(bar.close)}），原绕异动则退出恢复断板卖"
            qualifiesFirst -> "$md 收盘复核：已达首次绕异动（偏离 ${f1(actualDev10)}% · 实体 ${signed2(bodyPct!!)}% · 上影 ${f2(upperShadowPct!!)}%）"
            qualifiesContinue -> "$md 收盘复核：偏离 ${f1(actualDev10)}% 且守 MA5，符合绕异动续持"
            prevWall -> {
                val reasons = buildList {
                    if (aboveMa5 == false) add("破MA5")
                    if (actualDev10 + TRIGGER_EPS < dev10MinFirst) add("偏离 ${f1(actualDev10)}% < ${f0(dev10MinFirst)}%")
                    if (upperShadowPct != null && upperShadowPct > UPPER_SHADOW_MAX_PCT + TRIGGER_EPS) {
                        add("上影 ${f2(upperShadowPct)}% > ${f0(UPPER_SHADOW_MAX_PCT)}%")
                    }
                    if (bodyPct != null && bodyPct + TRIGGER_EPS < BODY_MIN_PCT) add("实体 ${signed2(bodyPct)}% < +3%")
                }
                val tailText = if (reasons.isEmpty()) "形态未达标" else reasons.joinToString("、")
                "$md 收盘复核：未成绕异动（$tailText），走原纪律"
            }
            actualDev10 + TRIGGER_EPS < dev10MinContinue ->
                "$md 收盘复核：偏离 ${f1(actualDev10)}% < ${f0(dev10MinContinue)}%，未达续持线"
            else -> "$md 收盘复核：未同时守 MA5 并收阳，不按开窗续持"
        }

        return DodgeRecap(
            date = baselineDate,
            close = bar.close,
            dev10 = actualDev10,
            triggered = triggered,
            sealed = sealed,
            prevWall = prevWall,
            aboveMa5 = aboveMa5,
            upperShadowPct = upperShadowPct,
            bodyPct = bodyPct,
            qualifiesFirst = qualifiesFirst,
            qualifiesContinue = qualifiesContinue,
            summary = summary,
        )
    }

    private fun minPriceForDeviation(
        evalPos: Int,
        window: Int,
        targetDeviationPct: Double,
        evalIndex: Double,
        effectiveTd: List<String>,
        stockCloseOnOrBefore: (String) -> Double?,
        indexExact: (String) -> Double?,
    ): Double? {
        var minRaw: Double? = null
        for (n in 1..window) {
            val baseDate = effectiveTd.getOrNull(evalPos - n) ?: continue
            val basePrice = stockCloseOnOrBefore(baseDate) ?: continue
            val baseIndex = indexExact(baseDate) ?: continue
            if (basePrice <= 0.0 || baseIndex <= 0.0) continue
            val indexChange = (evalIndex - baseIndex) / baseIndex
            val raw = basePrice * (1.0 + targetDeviationPct / 100.0 + indexChange)
            if (minRaw == null || raw < minRaw) minRaw = raw
        }
        return minRaw?.let { YidongConventions.triggerPrices(it).trigger }
    }

    private fun maxDeviationAtPrice(
        evalPos: Int,
        window: Int,
        price: Double,
        evalIndex: Double,
        effectiveTd: List<String>,
        stockCloseOnOrBefore: (String) -> Double?,
        indexExact: (String) -> Double?,
    ): Double? {
        var maxDev: Double? = null
        for (n in 1..window) {
            val baseDate = effectiveTd.getOrNull(evalPos - n) ?: continue
            val basePrice = stockCloseOnOrBefore(baseDate) ?: continue
            val baseIndex = indexExact(baseDate) ?: continue
            if (basePrice <= 0.0 || baseIndex <= 0.0) continue
            val dev = ((price - basePrice) / basePrice - (evalIndex - baseIndex) / baseIndex) * 100.0
            if (maxDev == null || dev > maxDev) maxDev = dev
        }
        return maxDev
    }

    private fun resolveBlockerReason(
        firstDeviationFloor: Double,
        tightTrigger: Double,
        tightSafe: Double,
        tightRuleLabel: String,
        unsealedMax: Double,
        dodgeCeil: Double,
        dev10MinFirst: Double,
        evalHigh: Double?,
        shadowMinClose: Double?,
        bodyMinClose: Double?,
        ma5Floor: Double?,
    ): String = when {
        tightSafe + TRIGGER_EPS < firstDeviationFloor ->
            "最严触线($tightRuleLabel ${f2(tightTrigger)})低于10日${f0(dev10MinFirst)}%线(${f2(firstDeviationFloor)})，无安全带"
        unsealedMax + TRIGGER_EPS < firstDeviationFloor ->
            "即使未封板最高(${f2(unsealedMax)})也达不到10日${f0(dev10MinFirst)}%(需${f2(firstDeviationFloor)})"
        shadowMinClose != null && shadowMinClose > dodgeCeil + TRIGGER_EPS ->
            "冲高 ${f2(evalHigh!!)} 后上影额度已耗尽（需收≥${f2(shadowMinClose)} > 上限${f2(dodgeCeil)}）"
        bodyMinClose != null && bodyMinClose > dodgeCeil + TRIGGER_EPS ->
            "高开后实体≥+3%需收≥${f2(bodyMinClose)} > 安全上限${f2(dodgeCeil)}"
        ma5Floor != null && ma5Floor > dodgeCeil + TRIGGER_EPS ->
            "MA5底线(${f2(ma5Floor)}) > 安全上限(${f2(dodgeCeil)})"
        else -> "条件冲突，无有效收盘带"
    }

    private fun buildVerdictText(
        outcome: DodgeOutcome,
        isPreview: Boolean,
        prevWall: Boolean,
        todayRealtimeWall: Boolean,
        pNow: Double,
        limitUp: Double,
        nextLimitUp: Double,
        tenDayWindow: WindowResult,
        tightTrigger: Double,
        tightHang: Double,
        tightRuleLabel: String,
        continueDeviationFloor: Double,
        requiredFloor: Double,
        dodgeCeil: Double,
        maxShadowYuan: Double,
        needNewHigh: Boolean,
        blockerReason: String?,
        today: String,
        dev10MinContinue: Double,
        currentDev10: Double,
        aboveMa5: Boolean?,
        ma5Floor: Double?,
    ): String {
        val md = shortMd(today)
        val bandStr = if (abs(requiredFloor - dodgeCeil) < 0.005) f2(dodgeCeil) else "${f2(requiredFloor)} ~ ${f2(dodgeCeil)}"
        return when (outcome) {
            DodgeOutcome.TRIGGERED_ANOMALY ->
                "已触 $tightRuleLabel(${f2(tightTrigger)})，不属绕异动 · 若收盘 ≥ ${f2(tightTrigger)}，尾盘挂 ${f2(tightHang)} 卖"
            DodgeOutcome.SEALED_LIMIT_UP ->
                "已封涨停(${f2(limitUp)})且未触线 · 若收盘封板则退出绕异动，恢复断板卖"
            DodgeOutcome.FIRST_QUALIFIED ->
                "形态已达标 · 尾盘守住 $bandStr（不封板、上影 ≤${f3Trim(maxShadowYuan)} 元）即可转绕异动留仓"
            DodgeOutcome.FIRST_NEED_RALLY -> {
                val gapMin = (requiredFloor - pNow).coerceAtLeast(0.0)
                if (pNow + TRIGGER_EPS < requiredFloor) {
                    val newHighNote = if (needNewHigh) "并创日内新高、" else ""
                    "差 +${f2(gapMin)} 元进带（$bandStr）· 尾盘${newHighNote}守住该区间且上影 ≤${f3Trim(maxShadowYuan)} 元可转绕异动"
                } else {
                    "现价已在偏离带（$bandStr）· 缺日内开/高价，需确认实体 ≥+3%、上影 ≤${f3Trim(maxShadowYuan)} 元"
                }
            }
            DodgeOutcome.FIRST_IMPOSSIBLE ->
                "今日窗口关闭：${blockerReason ?: "条件不兼容"}，按原纪律处理"
            DodgeOutcome.CONTINUE_QUALIFIED ->
                if (todayRealtimeWall && !prevWall) {
                    "昨日未压线不可首入 · 今日指数回落压顶，偏离 ${f1(currentDev10)}%、守 MA5 且收阳，已持绕异动可续持 1 天"
                } else {
                    "10日开窗（不可首入）· 封板恢复断板卖；未封板若仍偏离 ≥${f0(dev10MinContinue)}%(${f1(currentDev10)}%)且守 MA5、收阳，可续持 1 天"
                }
            DodgeOutcome.CONTINUE_WATCH -> {
                val reason = when {
                    aboveMa5 == false -> "已破 MA5(${ma5Floor?.let(::f2) ?: "—"})"
                    aboveMa5 == null -> "MA5 数据不足"
                    currentDev10 + TRIGGER_EPS < dev10MinContinue ->
                        "偏离 ${f1(currentDev10)}% < ${f0(dev10MinContinue)}%(需 ${f2(continueDeviationFloor)})"
                    else -> "当前未收阳"
                }
                "昨日未压线不可首入 · 已持绕异动$reason，暂不满足续持（封板恢复断板卖，未封板尾盘卖）"
            }
            DodgeOutcome.PRE_OPEN_WATCH -> {
                val range = if (hasRange(requiredFloor, dodgeCeil)) bandStr else "无有效区间"
                if (prevWall) {
                    "$md 涨停(${f2(limitUp)})触10日线 · 首次带 $range（指数平盘估算，盘中随指数漂移）"
                } else {
                    "$md 不压10日线，不可首入 · 已持绕异动需偏离 ≥${f0(dev10MinContinue)}%(${f2(continueDeviationFloor)}) 且守 MA5、收阳"
                }
            }
            DodgeOutcome.TOMORROW_PREVIEW ->
                if (isPreview) {
                    "$md 未压10日线 · 下一交易日涨停(${f2(nextLimitUp)})将触10日线(${f2(tenDayWindow.triggerTomorrow)})"
                } else {
                    "今日未压10日线 · 明日涨停(${f2(nextLimitUp)})将触10日线(${f2(tenDayWindow.triggerTomorrow)})，明日开盘起进绕异动窗"
                }
        }
    }

    private fun buildConditions(
        isPreview: Boolean,
        prevWall: Boolean,
        isTriggeredNow: Boolean,
        isSealedNow: Boolean,
        pNow: Double,
        pPre: Double,
        limitUp: Double,
        dev10MinFirst: Double,
        currentDev10: Double,
        firstDeviationFloor: Double,
        requiredFloor: Double,
        dodgeCeil: Double,
        hasValidFirstBand: Boolean,
        hasReachableFirstBand: Boolean,
        tightRuleLabel: String,
        maxShadowYuan: Double,
        minBodyYuan: Double,
        evalOpen: Double?,
        evalHigh: Double?,
        currentShadowYuan: Double?,
        currentShadowPct: Double?,
        currentBodyYuan: Double?,
        currentBodyPct: Double?,
        bodyMinClose: Double?,
        shadowMinClose: Double?,
        ma5Current: Double?,
        ma5Floor: Double?,
        aboveMa5: Boolean?,
    ): List<DodgeConditionItem> {
        val cond1Req = when {
            !prevWall -> "昨日预计触线 ≤ 涨停"
            hasValidFirstBand ->
                "${f2(firstDeviationFloor)}~${f2(dodgeCeil)} (${PriceDisplay.percent(firstDeviationFloor, pPre)}~${PriceDisplay.percent(dodgeCeil, pPre)})"
            else -> "10日偏离 ≥ ${f0(dev10MinFirst)}% 且未触线"
        }
        val cond1Actual = when {
            !prevWall -> FIRST_ENTRY_BLOCKED
            isPreview -> "基准 ${f1(currentDev10)}%"
            isTriggeredNow -> "${f1(currentDev10)}% (已触 $tightRuleLabel)"
            hasValidFirstBand && pNow + TRIGGER_EPS >= firstDeviationFloor && pNow <= dodgeCeil + TRIGGER_EPS ->
                "${f1(currentDev10)}% (${f2(pNow)} · 已入带)"
            pNow < firstDeviationFloor ->
                "${f1(currentDev10)}% (差 +${f2(firstDeviationFloor - pNow)} 元)"
            else -> "${f1(currentDev10)}% (${f2(pNow)} · 带外)"
        }
        val cond1Pass: Boolean? = when {
            !prevWall -> false
            isPreview -> null
            else -> !isTriggeredNow && hasValidFirstBand &&
                pNow + TRIGGER_EPS >= firstDeviationFloor && pNow <= dodgeCeil + TRIGGER_EPS
        }

        val cond2Req = "回落 ≤ ${f3Trim(maxShadowYuan)} 元"
        val cond2Actual = when {
            evalHigh == null || currentShadowYuan == null || currentShadowPct == null -> "待开盘监测"
            shadowMinClose != null && shadowMinClose > dodgeCeil + TRIGGER_EPS ->
                "高 ${f2(evalHigh)} 回落 ${f3Trim(currentShadowYuan)} 元 (${f2(currentShadowPct)}% · 超额)"
            else -> "高 ${f2(evalHigh)} 回落 ${f3Trim(currentShadowYuan)} 元 (${f2(currentShadowPct)}%)"
        }
        val cond2Pass: Boolean? = if (isPreview || currentShadowPct == null) null else {
            currentShadowPct <= UPPER_SHADOW_MAX_PCT + TRIGGER_EPS &&
                (shadowMinClose == null || shadowMinClose <= dodgeCeil + TRIGGER_EPS)
        }

        val cond3Req = if (bodyMinClose != null && evalOpen != null) {
            "实体 ≥ +${f3Trim(minBodyYuan)} 元 (需 ≥ ${f2(bodyMinClose)})"
        } else {
            "实体 ≥ +${f3Trim(minBodyYuan)} 元"
        }
        val cond3Actual = if (currentBodyYuan == null || currentBodyPct == null) {
            "待开盘监测"
        } else {
            "${signedYuan(currentBodyYuan)} (${signed2(currentBodyPct)}%)"
        }
        val cond3Pass: Boolean? = if (isPreview || currentBodyPct == null) null else {
            currentBodyPct + TRIGGER_EPS >= BODY_MIN_PCT
        }

        val ma5ReqSuffix = ma5Floor?.let { " · ≥ MA5(${f2(it)})" } ?: ""
        val cond4Req = "< 涨停 ${f2(limitUp)}$ma5ReqSuffix"
        val cond4Actual = if (isPreview) {
            ma5Floor?.let { "底线 ${f2(it)}" } ?: "不足5日"
        } else {
            val sealTag = if (isSealedNow) "已封涨停" else "未封板"
            val ma5Tag = when {
                ma5Current == null || aboveMa5 == null -> "MA5 未知"
                aboveMa5 -> "守 MA5(${f2(ma5Current)})"
                else -> "破 MA5(${f2(ma5Current)})"
            }
            "$sealTag · $ma5Tag"
        }
        val cond4Pass: Boolean? = if (isSealedNow) false else aboveMa5

        val effectiveNote = if (!isPreview && hasReachableFirstBand && requiredFloor > firstDeviationFloor + 0.005) {
            "（叠加K线需 ≥ ${f2(requiredFloor)}）"
        } else {
            ""
        }

        return listOf(
            DodgeConditionItem("① 昨日压线 · 偏离 ≥ ${f0(dev10MinFirst)}%$effectiveNote", cond1Req, cond1Actual, cond1Pass),
            DodgeConditionItem("② 上影 ≤ ${f1(UPPER_SHADOW_MAX_PCT)}%", cond2Req, cond2Actual, cond2Pass),
            DodgeConditionItem("③ 实体 ≥ +3.0%", cond3Req, cond3Actual, cond3Pass),
            DodgeConditionItem("④ 未封板 · 守 MA5", cond4Req, cond4Actual, cond4Pass),
        )
    }

    private fun shortMd(date: String): String =
        if (date.length == 8) "${date.substring(4, 6)}-${date.substring(6, 8)}" else date

    private fun hasRange(floor: Double, ceil: Double): Boolean = floor <= ceil + TRIGGER_EPS

    private fun f0(value: Double): String =
        String.format(Locale.US, "%.0f", YidongConventions.pythonRound(value, 0))

    private fun f1(value: Double): String =
        String.format(Locale.US, "%.1f", YidongConventions.pythonRound(value, 1))

    private fun f2(value: Double): String =
        String.format(Locale.US, "%.2f", YidongConventions.pythonRound(value, 2))

    private fun f3Trim(value: Double): String {
        val raw = String.format(Locale.US, "%.3f", value)
        return if (raw.endsWith("0")) raw.dropLast(1) else raw
    }

    private fun signedYuan(value: Double): String =
        String.format(Locale.US, "%+.2f 元", value)

    private fun signed2(value: Double): String =
        String.format(Locale.US, "%+.2f", YidongConventions.pythonRound(value, 2))
}
