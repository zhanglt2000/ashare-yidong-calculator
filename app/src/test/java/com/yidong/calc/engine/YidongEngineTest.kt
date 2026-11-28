package com.yidong.calc.engine

/**
 * Dependency-free JVM regression tests.  The Android/JVM test runner can
 * call the named functions, and the file can also be run directly through a
 * plain Kotlin/JVM command because [main] uses only check-style assertions.
 */
object YidongEngineTest {
    @JvmStatic
    fun main(args: Array<String>) {
        testCodeMappingAndThresholds()
        testPythonRoundingAndTriggerPrices()
        testRealtimeCalculationAndReport()
        testMissingFutureCalendarOnlySkipsBoardPath()
        testDailyFallbackAndIndexFallback()
        testRecentTriggerRemainsVisibleAfterPriceFallsBack()
        testThirtyDayRuleAlsoUsesTenDayDisplayPeriod()
        testTargetDateAdvancesCalculationToNextSession()
        println("YidongEngineTest: 8 tests passed")
    }

    fun testCodeMappingAndThresholds() {
        assertEquals("603065.SH", YidongConventions.toTsCode("603065"))
        assertEquals("000001.SZ", YidongConventions.toTsCode("1"))
        assertEquals("920001.BJ", YidongConventions.toTsCode("920001"))
        assertEquals("600000.SH", YidongConventions.toTsCode("600000.sh"))

        assertEquals("000002.SH", YidongConventions.toIndexCode("沪A"))
        assertEquals("399102.SZ", YidongConventions.toIndexCode("创业板综"))
        assertEquals("899050.BJ", YidongConventions.toIndexCode("899050"))
        assertEquals("000698.SH", YidongConventions.inferIndexCode("688001.SH"))
        assertEquals("399107.SZ", YidongConventions.inferIndexCode("000001.SZ"))

        assertNear(0.10, YidongConventions.limitPct("600664.SH"))
        assertNear(0.20, YidongConventions.limitPct("300059.SZ"))
        assertNear(0.20, YidongConventions.limitPct("688001.SH"))
        assertNear(0.30, YidongConventions.limitPct("920001.BJ"))
    }

    fun testPythonRoundingAndTriggerPrices() {
        assertNear(2.67, YidongConventions.pythonRound(2.675, 2))
        assertNear(1.00, YidongConventions.triggerPrices(1.0000000001).trigger)
        assertNear(0.99, YidongConventions.triggerPrices(1.0000000001).safe)
        assertNear(1.01, YidongConventions.triggerPrices(1.005).trigger)
        val negativeZero = YidongConventions.pythonRound(-0.004, 2)
        check(negativeZero == 0.0)
        check(negativeZero.toRawBits() == java.lang.Double.doubleToRawLongBits(-0.0)) {
            "Python-style rounding must retain negative zero"
        }
    }

    fun testRealtimeCalculationAndReport() {
        val input = fixture(futureDays = 20, stockLatestDay = 60, withStockRealtime = true)
        val result = YidongEngine.calculate(input)

        check(result.error == null) { "unexpected error: ${result.error}" }
        assertEquals("600664.SH", result.stockCode)
        assertEquals("000002.SH", result.indexCode)
        assertEquals("20260061", result.today)
        assertEquals("实时(腾讯)", result.mode)
        assertEquals("腾讯实时", result.indexNowSource)
        assertEquals(2, result.windowResults.size)
        check(result.tailStrategy != null)
        check(result.boardPath != null)
        assertEquals(20, result.boardPath!!.rows.size)

        val report = YidongReportFormatter.format(result)
        check(report.endsWith("\n"))
        check(report.contains("异动计算器 · 测试股票 (600664.SH)"))
        check(report.contains("基准指数: 000002.SH | ±10%板"))
        check(report.contains("实时(腾讯)"))
        check(report.contains("今日极限:"))
        check(report.contains("明日滚动:"))
        check(report.contains("尾盘策略"))
        check(report.contains("连板不异动测算"))
    }

    fun testMissingFutureCalendarOnlySkipsBoardPath() {
        val input = fixture(futureDays = 0, stockLatestDay = 60, withStockRealtime = true)
        val result = YidongEngine.calculate(input)

        check(result.error == null) { "base result should survive calendar shortage" }
        assertEquals(2, result.windowResults.size)
        check(result.tailStrategy != null)
        check(result.boardPath == null)
        check(result.boardPathSkipReason!!.contains("未来交易日不足"))

        val report = YidongReportFormatter.format(result)
        check(report.contains("[30日200%]"))
        check(report.contains("尾盘策略"))
        check(report.contains("连板测算跳过"))
    }

    fun testDailyFallbackAndIndexFallback() {
        val daily = YidongEngine.calculate(
            fixture(futureDays = 0, stockLatestDay = 61, withStockRealtime = false),
        )
        check(daily.error == null)
        assertEquals("20260061", daily.today)
        assertEquals("收盘", daily.mode)
        check(daily.warningsBeforeHeader.isEmpty())
        assertNear(16.1, daily.priceNow!!)

        val fallback = YidongEngine.calculate(
            fixture(
                futureDays = 0,
                stockLatestDay = 60,
                withStockRealtime = true,
                withIndexRealtime = false,
            ),
        )
        check(fallback.error == null)
        assertEquals("实时(腾讯,指数用前收)", fallback.mode)
        assertEquals("最近收盘", fallback.indexNowSource)
        check(fallback.warningsBeforeHeader.any { it.contains("指数实时不可用") })
    }

    fun testRecentTriggerRemainsVisibleAfterPriceFallsBack() {
        val dates = (1..80).map(::date)
        val stockBars = (1..45).map { day ->
            DailyBar(
                tradeDate = date(day),
                close = when (day) {
                    41 -> 20.0
                    in 42..45 -> 15.0
                    else -> 10.0
                },
            )
        }
        val indexBars = (1..45).map { day ->
            DailyBar(tradeDate = date(day), close = 1000.0)
        }
        val result = YidongEngine.calculate(
            YidongInput(
                stockCode = "600664",
                asOfDate = date(45),
                calendar = TradingCalendar(dates),
                stockBars = stockBars,
                indexBars = indexBars,
                stockName = "历史异动测试",
            ),
        )

        check(result.error == null) { "unexpected error: ${result.error}" }
        val currentTenDay = result.windowResults.single { it.label == "10日100%" }
        check(currentTenDay.deviation < currentTenDay.threshold) {
            "current snapshot should no longer be above the trigger line"
        }
        val trigger = result.recentTriggers.single()
        assertEquals("10日100%", trigger.ruleLabel)
        assertEquals(date(41), trigger.triggerDate)
        assertEquals(4, trigger.tradingDaysAgo)
        assertEquals(10, trigger.displayTradingDays)
        assertEquals(date(51), trigger.displayThroughDate)
        check(!trigger.isRealtime)

        val report = YidongReportFormatter.format(result)
        check(report.contains("近期已触发异动"))
        check(report.contains("${date(41)}触发，当前D+4"))
        check(report.contains("标注至${date(51)}"))
    }

    fun testThirtyDayRuleAlsoUsesTenDayDisplayPeriod() {
        val dates = (1..80).map(::date)
        val stockBars = (1..45).map { day ->
            DailyBar(
                tradeDate = date(day),
                close = when (day) {
                    41 -> 30.0
                    in 42..45 -> 15.0
                    else -> 10.0
                },
            )
        }
        val indexBars = (1..45).map { day ->
            DailyBar(tradeDate = date(day), close = 1000.0)
        }
        val result = YidongEngine.calculate(
            YidongInput(
                stockCode = "600664",
                asOfDate = date(45),
                calendar = TradingCalendar(dates),
                stockBars = stockBars,
                indexBars = indexBars,
            ),
        )

        val thirtyDay = result.recentTriggers.single { it.ruleLabel == "30日200%" }
        assertEquals(10, thirtyDay.displayTradingDays)
        assertEquals(date(51), thirtyDay.displayThroughDate)
    }

    fun testTargetDateAdvancesCalculationToNextSession() {
        val dates = (1..80).map(::date)
        val stockBars = (1..45).map { day ->
            DailyBar(
                tradeDate = date(day),
                close = when {
                    day <= 35 -> 10.0
                    day == 36 -> 12.0
                    day == 45 -> 20.5
                    else -> 12.5
                },
                preClose = if (day == 45) 12.5 else 10.0,
            )
        }
        val indexBars = (1..45).map { day ->
            DailyBar(tradeDate = date(day), close = 1000.0)
        }
        val input = YidongInput(
            stockCode = "600664",
            asOfDate = date(45),
            calendar = TradingCalendar(dates),
            stockBars = stockBars,
            indexBars = indexBars,
            boardStartDate = date(46),
            targetDate = date(46),
        )
        val result = YidongEngine.calculate(input)

        check(result.error == null) { "unexpected error: ${result.error}" }
        assertEquals(date(46), result.today)
        assertEquals(date(45), result.baselineDate)
        assertNear(12.5, result.baselinePreClose!!)
        assertNear(20.5, result.preClose!!)
        assertNear(20.5, result.priceNow!!)
        assertNear(22.55, result.limitUp!!)
        // For date(46), 10-day window runs date(36)..date(45); base close is 12.0 -> safe 23.99.
        val tenDay = result.windowResults.single { it.label == "10日100%" }
        assertEquals(date(36), tenDay.baseDate)
        assertNear(23.99, tenDay.safe)
        // date(45) closed at 20.5 >= 20.0 (vs 10.0 at date(35)), so D+1 recent trigger shows.
        val trigger = result.recentTriggers.single { it.ruleLabel == "10日100%" }
        assertEquals(date(45), trigger.triggerDate)
        assertEquals(1, trigger.tradingDaysAgo)
        check(!trigger.isRealtime)
        val board = requireNotNull(result.boardPath)
        assertEquals(date(46), board.rows.first().date)
        assertEquals(date(45), board.referenceDate)
        assertNear(20.5, board.referencePrice!!)

        val staleIndex = YidongEngine.calculate(input.copy(indexBars = indexBars.dropLast(1)))
        check(staleIndex.error == null)
        assertEquals("最近收盘", staleIndex.indexNowSource)
        check(staleIndex.warningsBeforeHeader.any { it.contains(date(44)) })
        check(staleIndex.recentTriggers.none { it.triggerDate == date(45) })
        check(staleIndex.dodgeAnalysis == null)
    }

    private fun fixture(
        futureDays: Int,
        stockLatestDay: Int,
        withStockRealtime: Boolean,
        withIndexRealtime: Boolean = true,
    ): YidongInput {
        val asOfDay = 61
        val lastCalendarDay = asOfDay + futureDays
        val dates = (1..lastCalendarDay).map(::date)
        val stockBars = (1..stockLatestDay).map { day ->
            val close = 10.0 + day / 10.0
            DailyBar(
                tradeDate = date(day),
                close = close,
                preClose = if (day == 1) close else close - 0.1,
            )
        }
        val indexBars = (1..60).map { day ->
            DailyBar(tradeDate = date(day), close = 1000.0 + day)
        }
        return YidongInput(
            stockCode = "600664",
            asOfDate = date(asOfDay),
            calendar = TradingCalendar(dates),
            stockBars = stockBars,
            indexBars = indexBars,
            stockName = "测试股票",
            stockRealtime = if (withStockRealtime) {
                RealtimeQuote(
                    tradeDate = date(asOfDay),
                    price = 50.0,
                    preClose = 49.9,
                    source = "腾讯",
                )
            } else {
                null
            },
            indexRealtime = if (withIndexRealtime) {
                IndexRealtimeQuote(
                    tradeDate = date(asOfDay),
                    price = 1061.0,
                    source = "腾讯",
                )
            } else {
                null
            },
        )
    }

    private fun date(day: Int): String = "2026${day.toString().padStart(4, '0')}"

    private fun assertNear(expected: Double, actual: Double, tolerance: Double = 1e-9) {
        check(kotlin.math.abs(expected - actual) <= tolerance) {
            "expected $expected, got $actual"
        }
    }

    private fun assertEquals(expected: Any?, actual: Any?) {
        check(expected == actual) { "expected $expected, got $actual" }
    }
}
