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
    private const val FIRST_ENTRY_BLOCKED = "上一交易日按指数平盘估算未压10日线，不能首次转入绕异动"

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

        val badgeText = when (outcome) {
            DodgeOutcome.TRIGGERED_ANOMALY -> "已触严重异动"
            DodgeOutcome.SEALED_LIMIT_UP -> "当前已封板"
            DodgeOutcome.FIRST_QUALIFIED -> "已入绕异动带"
            DodgeOutcome.FIRST_NEED_RALLY -> if (prevWall) "今日压10日线" else "绕异动观察"
            DodgeOutcome.FIRST_IMPOSSIBLE -> "绕异动已封死"
            DodgeOutcome.CONTINUE_QUALIFIED -> "满足${f0(dev10MinContinue)}%续持"
            DodgeOutcome.CONTINUE_WATCH -> "偏离近10日线"
            DodgeOutcome.PRE_OPEN_WATCH -> if (prevWall) "明日压10日线" else "偏离近10日线"
            DodgeOutcome.TOMORROW_PREVIEW -> "明日进压顶窗"
        }

        val verdictText = buildVerdictText(
            outcome = outcome,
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

        val md = if (baselineDate.length == 8) "${baselineDate.substring(4, 6)}-${baselineDate.substring(6, 8)}" else baselineDate
        val summary = when {
            triggered -> "$md 收盘复核：已触发严重异动（收 ${f2(bar.close)} · 10日偏离 ${f1(actualDev10)}%），不属绕异动"
            sealed -> "$md 收盘复核：已封涨停（${f2(bar.close)}），若原在绕异动则退出并恢复断板卖"
            qualifiesFirst -> "$md 收盘复核：已达首次绕异动形态（10日偏离 ${f1(actualDev10)}% · 实体 ${signed2(bodyPct!!)}% · 上影 ${f2(upperShadowPct!!)}%）"
            qualifiesContinue -> "$md 收盘复核：偏离 ${f1(actualDev10)}% 且守住 MA5，符合绕异动续持条件"
            prevWall -> {
                val reasons = buildList {
                    if (aboveMa5 == false) add("跌破MA5")
                    if (actualDev10 + TRIGGER_EPS < dev10MinFirst) add("10日偏离 ${f1(actualDev10)}% < ${f0(dev10MinFirst)}%")
                    if (upperShadowPct != null && upperShadowPct > UPPER_SHADOW_MAX_PCT + TRIGGER_EPS) {
                        add("上影 ${f2(upperShadowPct)}% > ${f0(UPPER_SHADOW_MAX_PCT)}%")
                    }
                    if (bodyPct != null && bodyPct + TRIGGER_EPS < BODY_MIN_PCT) add("实体 ${signed2(bodyPct)}% < +3%")
                }
                val tailText = if (reasons.isEmpty()) "形态未达标" else reasons.joinToString("、")
                "$md 收盘复核：未转成绕异动（$tailText），按原纪律处理"
            }
            actualDev10 + TRIGGER_EPS < dev10MinContinue ->
                "$md 收盘复核：10日偏离 ${f1(actualDev10)}% < ${f0(dev10MinContinue)}%，未满足续持门槛"
            else -> "$md 收盘复核：未同时守住 MA5 并收阳，不能按开窗日条件续持"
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
            "最严触线（$tightRuleLabel ${f2(tightTrigger)}）低于10日${f0(dev10MinFirst)}%门槛（${f2(firstDeviationFloor)}），今日无绕异动空间"
        unsealedMax + TRIGGER_EPS < firstDeviationFloor ->
            "指数抬升后，即使未封板最高价（${f2(unsealedMax)}）也达不到10日偏离 ${f0(dev10MinFirst)}%（需 ${f2(firstDeviationFloor)}）"
        shadowMinClose != null && shadowMinClose > dodgeCeil + TRIGGER_EPS ->
            "盘中冲高 ${f2(evalHigh!!)} 后上影额度已耗尽（上影≤${f0(UPPER_SHADOW_MAX_PCT)}%需收 ≥ ${f2(shadowMinClose)}，已越过上限 ${f2(dodgeCeil)}）"
        bodyMinClose != null && bodyMinClose > dodgeCeil + TRIGGER_EPS ->
            "高开后实体 ≥ +3% 需收 ≥ ${f2(bodyMinClose)}，已越过安全上限 ${f2(dodgeCeil)}"
        ma5Floor != null && ma5Floor > dodgeCeil + TRIGGER_EPS ->
            "MA5 防守底线（${f2(ma5Floor)}）高于安全上限 ${f2(dodgeCeil)}，无法同时满足"
        else -> "当前条件无法同时满足，首次绕异动区间关闭"
    }

    private fun buildVerdictText(
        outcome: DodgeOutcome,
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
        val md = if (today.length == 8) "${today.substring(4, 6)}-${today.substring(6, 8)}" else today
        return when (outcome) {
            DodgeOutcome.TRIGGERED_ANOMALY ->
                "当前已触发严重异动（$tightRuleLabel 触线 ${f2(tightTrigger)}）· 若收盘 ≥ ${f2(tightTrigger)}（含涨停 ${f2(limitUp)}），尾盘按触线−0.02 挂 ${f2(tightHang)} 卖出，不属于绕异动"
            DodgeOutcome.SEALED_LIMIT_UP ->
                "当前已封涨停（${f2(limitUp)}）且未触发严重异动 · 若收盘封板则走正常连板 / 退出绕异动恢复断板卖"
            DodgeOutcome.FIRST_QUALIFIED -> {
                val range = if (abs(requiredFloor - dodgeCeil) < 0.005) f2(dodgeCeil) else "${f2(requiredFloor)} ~ ${f2(dodgeCeil)}"
                "当前已达首次绕异动形态 · 尾盘守住 $range（上影 ≤ ${f3Trim(maxShadowYuan)} 元、不触线、不封板）即可转绕异动续持"
            }
            DodgeOutcome.FIRST_NEED_RALLY -> {
                val gapMin = (requiredFloor - pNow).coerceAtLeast(0.0)
                val gapMax = (dodgeCeil - pNow).coerceAtLeast(gapMin)
                val gapRange = if (abs(gapMax - gapMin) < 0.01) "+${f2(gapMin)} 元" else "+${f2(gapMin)} ~ +${f2(gapMax)} 元"
                val newHighNote = if (needNewHigh) "并创日内新高、" else ""
                val bandStr = if (abs(requiredFloor - dodgeCeil) < 0.005) f2(dodgeCeil) else "${f2(requiredFloor)} ~ ${f2(dodgeCeil)}"
                "今日为绕异动窗口 · 现价距合格收盘带（$bandStr）还需拉升 $gapRange，${newHighNote}收在最高 ${f3Trim(maxShadowYuan)} 元内"
            }
            DodgeOutcome.FIRST_IMPOSSIBLE ->
                "今日绕异动窗口已关闭：${blockerReason ?: "条件不兼容"}；未触发异动前走原策略断板/MA5 纪律"
            DodgeOutcome.CONTINUE_QUALIFIED, DodgeOutcome.CONTINUE_WATCH -> {
                val baseHint = when {
                    outcome == DodgeOutcome.CONTINUE_QUALIFIED ->
                        "若已在绕异动持仓，当前偏离 ${f1(currentDev10)}% 且守住 MA5、收阳，满足开窗日续持条件"
                    aboveMa5 == false -> "当前已跌破 MA5（${ma5Floor?.let(::f2) ?: "—"}），不再满足绕异动续持"
                    aboveMa5 == null -> "MA5 数据不足，无法确认绕异动续持"
                    currentDev10 + TRIGGER_EPS < dev10MinContinue ->
                        "当前 10日偏离 ${f1(currentDev10)}% < ${f0(dev10MinContinue)}%（需 ≥ ${f2(continueDeviationFloor)} 且守 MA5）"
                    else -> "当前尚未确认收阳，不满足开窗日续持"
                }
                val wallNote = when {
                    todayRealtimeWall && !prevWall -> "；昨日收盘未压线，今日因指数回落使10日触线下移至 ${f2(tenDayWindow.trigger)}，按规则只做续持不做首次转入"
                    !prevWall -> "；今日为10日开窗日（昨日未压线），按续持规则：封板恢复断板卖，未封板尾盘卖（若因指数大跌仍卡线且≥${f0(dev10MinContinue)}%收阳可续持一天）"
                    else -> ""
                }
                baseHint + wallNote
            }
            DodgeOutcome.PRE_OPEN_WATCH -> {
                val range = if (hasRange(requiredFloor, dodgeCeil)) "${f2(requiredFloor)} ~ ${f2(dodgeCeil)}" else "无有效区间"
                if (prevWall) {
                    "$md 涨停（${f2(limitUp)}）将触 10日线（${f2(tenDayWindow.trigger)}），$md 为绕异动窗口日 · 指数平盘估算首次合格收盘带 $range，盘中随指数同步漂移"
                } else {
                    "$md 无首次绕异动资格，基准偏离 ${f1(currentDev10)}% · 若已在绕异动中，续持底线 ${f2(continueDeviationFloor)}（偏离 ≥ ${f0(dev10MinContinue)}%），且需守 MA5、收阳"
                }
            }
            DodgeOutcome.TOMORROW_PREVIEW ->
                "今日未压10日线，但明日涨停（${f2(nextLimitUp)}）将触 10日线（${f2(tenDayWindow.triggerTomorrow)}），明日开盘起进入绕异动观察窗口"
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
            !prevWall -> "上一交易日预计触线须 ≤ 涨停价"
            hasValidFirstBand ->
                "收盘 ${f2(firstDeviationFloor)} ~ ${f2(dodgeCeil)}（${PriceDisplay.percent(firstDeviationFloor, pPre)} ~ ${PriceDisplay.percent(dodgeCeil, pPre)}）"
            else -> "10日偏离 ≥ ${f0(dev10MinFirst)}% 且未触发（当前无有效带宽）"
        }
        val cond1Actual = when {
            !prevWall -> FIRST_ENTRY_BLOCKED
            isPreview -> "基准 ${f1(currentDev10)}% · 盘中随指数漂移"
            isTriggeredNow -> "当前 ${f1(currentDev10)}%（已触 $tightRuleLabel 线）"
            hasValidFirstBand && pNow + TRIGGER_EPS >= firstDeviationFloor && pNow <= dodgeCeil + TRIGGER_EPS ->
                "当前 ${f1(currentDev10)}%（${f2(pNow)} · 已入带）"
            pNow < firstDeviationFloor ->
                "当前 ${f1(currentDev10)}%（差 +${f2(firstDeviationFloor - pNow)} 元）"
            else -> "当前 ${f1(currentDev10)}%（${f2(pNow)} · 带外）"
        }
        val cond1Pass: Boolean? = when {
            !prevWall -> false
            isPreview -> null
            else -> !isTriggeredNow && hasValidFirstBand &&
                pNow + TRIGGER_EPS >= firstDeviationFloor && pNow <= dodgeCeil + TRIGGER_EPS
        }

        val cond2Req = "最高 − 收盘 ≤ ${f3Trim(maxShadowYuan)} 元（分母 ${f2(pPre)}）"
        val cond2Actual = when {
            evalHigh == null || currentShadowYuan == null || currentShadowPct == null -> "开盘后按日内最高实时监测"
            shadowMinClose != null && shadowMinClose > dodgeCeil + TRIGGER_EPS ->
                "最高 ${f2(evalHigh)} 回落 ${f3Trim(currentShadowYuan)} 元（${f2(currentShadowPct)}% · 上影额度已超）"
            else -> "最高 ${f2(evalHigh)} 回落 ${f3Trim(currentShadowYuan)} 元（${f2(currentShadowPct)}%）"
        }
        val cond2Pass: Boolean? = if (isPreview || currentShadowPct == null) null else {
            currentShadowPct <= UPPER_SHADOW_MAX_PCT + TRIGGER_EPS &&
                (shadowMinClose == null || shadowMinClose <= dodgeCeil + TRIGGER_EPS)
        }

        val cond3Req = if (bodyMinClose != null && evalOpen != null) {
            "收盘 − 开盘 ≥ ${f3Trim(minBodyYuan)} 元（开 ${f2(evalOpen)} 需 ≥ ${f2(bodyMinClose)}）"
        } else {
            "收盘 − 开盘 ≥ ${f3Trim(minBodyYuan)} 元"
        }
        val cond3Actual = if (currentBodyYuan == null || currentBodyPct == null) {
            "开盘后按日内开盘实时监测"
        } else {
            "当前 ${signedYuan(currentBodyYuan)}（${signed2(currentBodyPct)}%）"
        }
        val cond3Pass: Boolean? = if (isPreview || currentBodyPct == null) null else {
            currentBodyPct + TRIGGER_EPS >= BODY_MIN_PCT
        }

        val ma5ReqSuffix = ma5Floor?.let { " 且 ≥ MA5底线 ${f2(it)}" } ?: ""
        val cond4Req = "收盘 < 涨停 ${f2(limitUp)}$ma5ReqSuffix"
        val cond4Actual = if (isPreview) {
            ma5Floor?.let { "MA5 守线底线 ${f2(it)}（${PriceDisplay.percent(it, pPre)}）" } ?: "历史不足5日，待观察"
        } else {
            val sealTag = if (isSealedNow) "已封涨停" else "未封板"
            val ma5Tag = when {
                ma5Current == null || aboveMa5 == null -> "MA5 数据不足"
                aboveMa5 -> "守住 MA5(${f2(ma5Current)})"
                else -> "跌破 MA5(${f2(ma5Current)})"
            }
            "$sealTag · $ma5Tag"
        }
        val cond4Pass: Boolean? = if (isSealedNow) false else aboveMa5

        val effectiveNote = if (!isPreview && hasReachableFirstBand && requiredFloor > firstDeviationFloor + 0.005) {
            "（叠加K线后需 ≥ ${f2(requiredFloor)}）"
        } else {
            ""
        }

        return listOf(
            DodgeConditionItem("① 昨日压线 · 10日偏离 ≥ ${f0(dev10MinFirst)}% 且未触发$effectiveNote", cond1Req, cond1Actual, cond1Pass),
            DodgeConditionItem("② 上影线 ≤ ${f1(UPPER_SHADOW_MAX_PCT)}%", cond2Req, cond2Actual, cond2Pass),
            DodgeConditionItem("③ 实体涨幅 ≥ +3.0%", cond3Req, cond3Actual, cond3Pass),
            DodgeConditionItem("④ 未封板 · 守住 MA5", cond4Req, cond4Actual, cond4Pass),
        )
    }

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
