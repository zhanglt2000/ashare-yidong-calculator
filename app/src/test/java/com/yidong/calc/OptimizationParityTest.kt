package com.yidong.calc

import com.yidong.calc.data.DailyBar as DataDailyBar
import com.yidong.calc.data.DateTokens
import com.yidong.calc.data.FastParsers
import com.yidong.calc.data.FallbackIntradayDataSource
import com.yidong.calc.data.FallbackRealtimeRepository
import com.yidong.calc.data.HistoricalRequest
import com.yidong.calc.data.HttpRequest
import com.yidong.calc.data.HttpResponse
import com.yidong.calc.data.HttpTransport
import com.yidong.calc.data.HttpTransportException
import com.yidong.calc.data.IntradayPayloadParsers
import com.yidong.calc.data.MarketSymbols
import com.yidong.calc.data.PriceAdjustment
import com.yidong.calc.data.TencentDailyDataSource
import com.yidong.calc.data.TradingCalendar
import com.yidong.calc.data.TradingCalendarSource
import com.yidong.calc.engine.DailyBar as EngineDailyBar
import com.yidong.calc.engine.FastNumberFormat
import com.yidong.calc.engine.PriceDisplay
import com.yidong.calc.engine.YidongConventions
import com.yidong.calc.engine.YidongEngine
import com.yidong.calc.engine.YidongInput
import com.yidong.calc.ui.AnalysisRequest
import com.yidong.calc.ui.AnalysisResult
import com.yidong.calc.ui.LocalAnalysisController
import com.yidong.calc.ui.StockSearch
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OptimizationParityTest {

    private fun referencePythonRound(value: Double, decimals: Int): Double {
        if (!value.isFinite()) return value
        val negative = value < 0.0 ||
            (value == 0.0 && value.toRawBits() == java.lang.Double.doubleToRawLongBits(-0.0))
        val rounded = BigDecimal(value).setScale(decimals, RoundingMode.HALF_EVEN).toDouble()
        return if (rounded == 0.0 && negative) -0.0 else rounded
    }

    @Test
    fun pythonRoundMatchesBigDecimalBitForBit() {
        val edgeValues = doubleArrayOf(
            0.0, -0.0, -0.004, -0.005, 0.004, 0.005, 0.5, -0.5, 1.5, 2.5,
            2.675, -2.675, 1.005, -1.005, 10.005, 100.005, 999.995, 9999.9999,
            1e-9, -1e-9, 1e-7, -1e-7, 1.0000000001, 21.35 * 1.10, 35.50 * 1.10,
            Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
        )
        for (d in intArrayOf(0, 1, 2, 3, 4, 6)) {
            for (v in edgeValues) {
                val expected = referencePythonRound(v, d)
                val actual = YidongConventions.pythonRound(v, d)
                if (expected.isNaN()) {
                    assertTrue(actual.isNaN())
                } else {
                    assertEquals(
                        "Mismatch for v=$v d=$d (expected=$expected actual=$actual)",
                        expected.toRawBits(),
                        actual.toRawBits(),
                    )
                }
            }
        }

        // Sweep 20,000 half-mill steps + 20,000 random prices across 6 magnitudes
        val rng = Random(42L)
        for (k in -10000..10000) {
            val v = k * 0.0005
            for (d in intArrayOf(0, 1, 2, 4)) {
                assertEquals(
                    referencePythonRound(v, d).toRawBits(),
                    YidongConventions.pythonRound(v, d).toRawBits(),
                )
            }
        }
        repeat(20_000) {
            val mag = Math.pow(10.0, rng.nextDouble() * 6.0 - 2.0)
            val v = (rng.nextDouble() * 2.0 - 1.0) * mag
            for (d in intArrayOf(0, 1, 2, 4, 6)) {
                assertEquals(
                    "Random mismatch v=$v d=$d",
                    referencePythonRound(v, d).toRawBits(),
                    YidongConventions.pythonRound(v, d).toRawBits(),
                )
            }
        }
    }

    @Test
    fun triggerPricesMatchesReferenceAcrossSweep() {
        val rng = Random(7L)
        val samples = DoubleArray(10_000) { i ->
            when {
                i < 2000 -> 1.0 + i * 0.0001
                i < 4000 -> 10.0 + (i - 2000) * 0.005 + 1e-10
                i < 6000 -> 10.0 + (i - 4000) * 0.005 - 1e-10
                else -> 0.5 + rng.nextDouble() * 2000.0
            }
        }
        for (raw in samples) {
            val expectedCents = kotlin.math.ceil(referencePythonRound(raw * 100.0, 6) - 1e-9).toInt()
            val expectedTrig = expectedCents / 100.0
            val expectedSafe = referencePythonRound(expectedTrig - 0.01, 2)
            val actual = YidongConventions.triggerPrices(raw)
            assertEquals("trigger raw=$raw", expectedTrig.toRawBits(), actual.trigger.toRawBits())
            assertEquals("safe raw=$raw", expectedSafe.toRawBits(), actual.safe.toRawBits())
        }
    }

    @Test
    fun fastNumberFormatMatchesStringFormatCharacterForCharacter() {
        val rng = Random(123L)
        val values = ArrayList<Double>(5050)
        values.addAll(
            listOf(
                0.0, -0.0, -0.004, -0.005, 0.004, 0.005, 2.675, -2.675, 1.005, -1.005,
                9.995, 99.999, 100.0, -100.0, 123456.789, -0.0001, 0.0001,
                Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            ),
        )
        repeat(5000) {
            values.add((rng.nextDouble() * 2.0 - 1.0) * Math.pow(10.0, rng.nextDouble() * 5.0 - 1.0))
        }
        val sb = StringBuilder()
        for (v in values) {
            assertEquals(String.format(Locale.US, "%.0f", referencePythonRound(v, 0)), FastNumberFormat.f0Python(v))
            assertEquals(String.format(Locale.US, "%.1f", referencePythonRound(v, 1)), FastNumberFormat.f1Python(v))
            assertEquals(String.format(Locale.US, "%.2f", referencePythonRound(v, 2)), FastNumberFormat.f2Python(v))
            assertEquals(String.format(Locale.US, "%.4f", referencePythonRound(v, 4)), FastNumberFormat.f4Python(v))
            assertEquals(String.format(Locale.US, "%+.1f", referencePythonRound(v, 1)), FastNumberFormat.signed1Python(v))
            assertEquals(String.format(Locale.US, "%+.2f", referencePythonRound(v, 2)), FastNumberFormat.signed2Python(v))
            assertEquals(String.format(Locale.US, "%.0f", v), FastNumberFormat.f0HalfUp(v))
            assertEquals(String.format(Locale.US, "%.1f", v), FastNumberFormat.f1HalfUp(v))
            assertEquals(String.format(Locale.US, "%.2f", v), FastNumberFormat.f2HalfUp(v))
            assertEquals(String.format(Locale.US, "%+.2f", v), FastNumberFormat.signed2HalfUp(v))
            val refF3 = String.format(Locale.US, "%.3f", v).let { if (it.endsWith("0")) it.dropLast(1) else it }
            assertEquals(refF3, FastNumberFormat.f3TrimHalfUp(v))

            sb.setLength(0)
            FastNumberFormat.appendPython(sb, v, 2, signed = true)
            assertEquals(String.format(Locale.US, "%+.2f", referencePythonRound(v, 2)), sb.toString())
        }
        // PriceDisplay parity
        for (p in listOf(10.0, 10.354, 10.355, 23.47, 9.99, 0.01)) {
            val expectedPct = run {
                val shown = String.format(Locale.US, "%.2f", p).toDouble()
                val pct = (shown / 10.0 - 1.0) * 100.0
                String.format(Locale.US, "%+.2f%%", if (kotlin.math.abs(pct) < 0.005) 0.0 else pct)
            }
            assertEquals(expectedPct, PriceDisplay.percent(p, 10.0))
        }
    }

    @Test
    fun dateTokensValidationMatchesStrictGregorianRules() {
        assertEquals("20000229", DateTokens.normalize("2000-02-29"))
        assertEquals("20240229", DateTokens.normalize(" 20240229 "))
        assertEquals("20261231", DateTokens.normalize("2026-12-31"))
        for (bad in listOf("", "   ", "19000229", "20260229", "20260431", "20261301", "20260001", "20260100", "2026-1-1", "abcd1234")) {
            assertThrows("Should reject $bad", IllegalArgumentException::class.java) {
                DateTokens.normalize(bad)
            }
        }
    }

    @Test
    fun fastDoubleSliceMatchesDoubleParseBitForBit() {
        val samples = listOf(
            "0", "0.0", "-0.0", "1", "12.34", "-12.34", "+99.95", "00012.3400",
            "3340.10", "6912675.00", "123456789012.345", "1.2345678901234567",
            "1e5", "1.5E-3", "  42.50  ", ".5", "5.",
        )
        for (s in samples) {
            val wrapped = "xxx${s}yyy"
            val parsed = FastParsers.parseDoubleSlice(wrapped, 3, 3 + s.length)
            assertEquals("Mismatch for '$s'", s.trim().toDouble().toRawBits(), parsed.toRawBits())
        }
        for (bad in listOf("", "   ", "-", "+", ".", "abc", "12.3.4", "12a")) {
            assertTrue("Should be NaN for '$bad'", FastParsers.parseDoubleSlice(bad, 0, bad.length).isNaN())
        }
    }

    @Test
    fun parallelFanOutAndMultiStockHistoryCacheReuseIndexAndSkipAfterCloseIntraday() {
        val dates = (0L..120L).map { LocalDate.of(2026, 1, 1).plusDays(it) }
            .filter { it.dayOfWeek.value <= 5 }
            .map { it.format(DateTimeFormatter.BASIC_ISO_DATE) }
        val calendar = TradingCalendar(dates, dates.first(), dates.last())

        val stockHistCalls = AtomicInteger()
        val indexHistCalls = AtomicInteger()
        val realtimeCalls = AtomicInteger()
        val intradayCalls = AtomicInteger()

        fun klineJson(sym: String, key: String, basePrice: Double): String {
            val rows = dates.take(60).mapIndexed { i, d ->
                val c = String.format(Locale.US, "%.2f", basePrice + i * 0.05)
                """["$d","$c","$c","$c","$c","10000",{},"0.00","100000"]"""
            }.joinToString(",")
            return """{"code":0,"data":{"$sym":{"$key":[$rows]}}}"""
        }

        val transport = object : HttpTransport {
            override fun get(request: HttpRequest): HttpResponse {
                val u = request.url
                Thread.sleep(45) // Simulate network RTT to verify concurrency
                return when {
                    u.contains("sh000002,day") -> {
                        indexHistCalls.incrementAndGet()
                        HttpResponse(200, klineJson("sh000002", "day", 3000.0), 1000L)
                    }
                    u.contains("sh600519,day") -> {
                        stockHistCalls.incrementAndGet()
                        HttpResponse(200, klineJson("sh600519", "qfqday", 100.0), 1000L)
                    }
                    u.contains("sh603065,day") -> {
                        stockHistCalls.incrementAndGet()
                        HttpResponse(200, klineJson("sh603065", "qfqday", 12.0), 1000L)
                    }
                    u.contains("qt.gtimg.cn") -> {
                        realtimeCalls.incrementAndGet()
                        val body = """
                            v_sh600519="1~贵州茅台~600519~105.00~102.95~103.00~106.00~102.50";
                            v_sh603065="1~宿迁联盛~603065~15.20~14.95~15.00~15.40~14.90";
                            v_sh000002="1~上证A股~000002~3050.00~3002.95~3005.00~3060.00~3000.00";
                        """.trimIndent()
                        HttpResponse(200, body, 1000L)
                    }
                    u.contains("minute/query") -> {
                        intradayCalls.incrementAndGet()
                        val sym = u.substringAfter("code=")
                        val body = """{"code":0,"data":{"$sym":{"data":{"date":"${dates[60]}","data":["0930 103.50 100 1035000","0931 104.00 200 2075000"]},"qt":{"$sym":["1","测","0","104.00","102.95"]}}}}"""
                        HttpResponse(200, body, 1000L)
                    }
                    else -> error("Unexpected URL: $u")
                }
            }
        }

        val controller = LocalAnalysisController(
            calendarSource = TradingCalendarSource { calendar },
            realtimeRepository = FallbackRealtimeRepository(transport),
            historicalDataSource = TencentDailyDataSource(transport),
            intradayDataSource = FallbackIntradayDataSource(transport),
        )

        val d = LocalDate.parse(dates[60], DateTimeFormatter.BASIC_ISO_DATE)
        val intradayMillis = ZonedDateTime.of(d.year, d.monthValue, d.dayOfMonth, 14, 0, 0, 0, ZoneId.of("Asia/Shanghai"))
            .toInstant().toEpochMilli()

        // 1. Cold query for 600519: 4 requests should run in parallel (much faster than 4 * 45ms = 180ms)
        val t0 = System.nanoTime()
        val r1 = controller.calculate(AnalysisRequest("600519", intradayMillis))
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue("Expected Report, got $r1", r1 is AnalysisResult.Report)
        assertNotNull((r1 as AnalysisResult.Report).intraday)
        assertEquals(1, stockHistCalls.get())
        assertEquals(1, indexHistCalls.get())
        assertEquals(1, realtimeCalls.get())
        assertEquals(1, intradayCalls.get())
        assertTrue("Parallel fan-out expected < 150ms, was ${elapsedMs}ms", elapsedMs < 150)

        // 2. Different SH stock 603065: must REUSE cached 000002.SH index (0 new index fetch!)
        val r2 = controller.calculate(AnalysisRequest("603065", intradayMillis))
        assertTrue(r2 is AnalysisResult.Report)
        assertEquals(2, stockHistCalls.get())
        assertEquals("Index 000002.SH should be a cache hit!", 1, indexHistCalls.get())
        assertEquals(2, realtimeCalls.get())

        // 3. Re-query 600519: BOTH stock and index are cache hits!
        val r3 = controller.calculate(AnalysisRequest("600519", intradayMillis))
        assertTrue(r3 is AnalysisResult.Report)
        assertEquals("Stock 600519 should be a cache hit!", 2, stockHistCalls.get())
        assertEquals("Index 000002.SH should stay a cache hit!", 1, indexHistCalls.get())
        assertEquals(3, realtimeCalls.get())

        // 4. After-close preview session (15:35): skips useless intraday HTTP request!
        val afterCloseMillis = ZonedDateTime.of(d.year, d.monthValue, d.dayOfMonth, 15, 35, 0, 0, ZoneId.of("Asia/Shanghai"))
            .toInstant().toEpochMilli()
        val intradayBefore = intradayCalls.get()
        val r4 = controller.calculate(AnalysisRequest("600519", afterCloseMillis))
        assertTrue(r4 is AnalysisResult.Report)
        assertNull((r4 as AnalysisResult.Report).intraday)
        assertEquals("Preview session must not waste an intraday HTTP call", intradayBefore, intradayCalls.get())

        // 5. Verify MarketSymbols fast paths
        assertEquals("600519.SH", MarketSymbols.canonicalCode("600519.SH"))
        assertEquals("600519.SH", MarketSymbols.canonicalCode(" sh600519 "))
        assertEquals("600519.SH", MarketSymbols.canonicalCode("600519sh"))
        assertEquals("920002.BJ", MarketSymbols.canonicalCode("bj920002"))
    }

    @Test
    fun regressionAuditFixesParityAndFallback() {
        // 1. Eastmoney trend parser must reject malformed dates on subsequent rows too.
        val emDirty = """{"rc":0,"data":{"preClose":12.3,"trends":[
            "2026-11-17 09:30,1,2,3,4,5,6,7",
            "xxxx-xx-xx 10:00,1,2,3,4,5,6,7"
        ]}}"""
        val emSeries = IntradayPayloadParsers.parseEastmoneyTrends(emDirty, "600519.SH", 12.0, 1000L)
        assertEquals(1, emSeries.points.size)
        assertEquals("09:30", emSeries.points[0].timeHhmm)

        // 2. Numeric zero scalars like 0.0 / 00 must be accepted as success (while 0.5 / 1 rejected).
        val emZeroFloat = """{"rc":0.0,"data":{"preClose":12.3,"trends":["2026-11-17 09:30,1,2,3,4,5,6,7"]}}"""
        assertEquals(1, IntradayPayloadParsers.parseEastmoneyTrends(emZeroFloat, "600519.SH", 12.0, 1000L).points.size)
        val tcZeroFloat = """{"code":0.0,"data":{"sh600519":{"data":{"date":"20261117","data":["0930 12.50 100 125000"]},"qt":{"sh600519":["1","测","0","12.50","12.30"]}}}}"""
        assertEquals(1, IntradayPayloadParsers.parseTencentMinute(tcZeroFloat, "600519.SH", 12.0, 1000L).points.size)
        assertTrue(StockSearch.parse("""{"QuotationCodeTable":{"Status":0.0,"Data":[]}}""").isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            StockSearch.parse("""{"QuotationCodeTable":{"Status":0.5,"Data":[]}}""")
        }
        val histTransport = object : HttpTransport {
            override fun get(request: HttpRequest): HttpResponse =
                HttpResponse(200, """{"code":0.0,"data":{"sh600519":{"qfqday":[["2026-11-17","10.0","10.5","10.6","9.9","1000"]]}}}""", 1000L)
        }
        val hist = TencentDailyDataSource(histTransport).fetch(
            HistoricalRequest("600519.SH", PriceAdjustment.QFQ, "20261117", 10, minimumCompletedBars = 1, isolateAsOfDateBar = false),
        )
        assertEquals(1, hist.completedBars.size)

        // 3. Failed primary intraday prefetch must fall back straight to Eastmoney without retrying Tencent.
        val tencentHits = AtomicInteger()
        val eastmoneyHits = AtomicInteger()
        val fallbackTransport = object : HttpTransport {
            override fun get(request: HttpRequest): HttpResponse = when {
                request.url.contains("minute/query") -> {
                    tencentHits.incrementAndGet()
                    throw HttpTransportException("tencent timeout")
                }
                request.url.contains("trends2/get") -> {
                    eastmoneyHits.incrementAndGet()
                    HttpResponse(200, emZeroFloat, 1000L)
                }
                else -> error("Unexpected URL: ${request.url}")
            }
        }
        val fallbackIntraday = FallbackIntradayDataSource(fallbackTransport)
        val prefetched = fallbackIntraday.prefetchPrimaryRaw("600519.SH")
        val resolved = fallbackIntraday.finishPrefetched("600519.SH", prefetched, 12.0)
        assertEquals(1, resolved.points.size)
        assertEquals("Primary must not be retried after prefetch failure", 1, tencentHits.get())
        assertEquals(1, eastmoneyHits.get())

        // 4. DodgeAnalyzer.sumLast4Before must accumulate in chronological order (IEEE-754 parity).
        val dates = (0L..50L).map { LocalDate.of(2026, 1, 1).plusDays(it) }
            .filter { it.dayOfWeek.value <= 5 }
            .map { it.format(DateTimeFormatter.BASIC_ISO_DATE) }
        val cal = TradingCalendar(dates, dates.first(), dates.last())
        val evalIdx = 30
        val last4 = doubleArrayOf(74.23, 162.509, 49.385, 50.822)
        val stockBars = (0..evalIdx).map { i ->
            val close = when {
                i == evalIdx -> 85.829
                i >= evalIdx - 4 -> last4[i - (evalIdx - 4)]
                else -> 40.0
            }
            EngineDailyBar(dates[i], close, open = close, high = close, low = close)
        }
        val indexBars = (0..evalIdx).map { i -> EngineDailyBar(dates[i], 3000.0) }
        val result = YidongEngine.calculate(
            YidongInput(
                stockCode = "600519.SH",
                asOfDate = dates[evalIdx],
                calendar = cal.engineCalendar,
                stockBars = stockBars,
                indexBars = indexBars,
                indexCode = "000002.SH",
            ),
        )
        assertNotNull(result.dodgeAnalysis)
        assertEquals(84.55, result.dodgeAnalysis!!.ma5Current!!, 0.0)
    }
}
