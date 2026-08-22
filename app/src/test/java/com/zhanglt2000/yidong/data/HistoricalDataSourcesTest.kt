package com.zhanglt2000.yidong.data

/** Dependency-free JVM tests; run this object's main after the Android project is wired. */
object HistoricalDataSourcesTest {
    @JvmStatic
    fun main(args: Array<String>) {
        newFqKlineQfqdayIsParsedAndIntradayRowIsIsolated()
        failedNewEndpointFallsBackToLegacyFqKline()
        indexUsesOrdinaryDayArrayWithExplicitNoneArgument()
        legacyCorporateActionMetadataIsNotTreatedAsAmount()
        malformedHighLowDataFailsClosed()
    }

    fun newFqKlineQfqdayIsParsedAndIntradayRowIsIsolated() {
        val transport = RecordingTransport {
            HttpResponse(200, qfqResponse(), 2_026_081_712_000L)
        }
        val result = TencentDailyDataSource(transport).fetch(
            HistoricalRequest(
                code = "600664.SH",
                adjustment = PriceAdjustment.QFQ,
                asOfDateYmd = "20260817",
                minimumCompletedBars = 2
            )
        )

        check(listOf("20260813", "20260814") == result.completedBars.map { it.normalizedDateYmd })
        check(result.asOfDateBar!!.normalizedDateYmd == "20260817")
        assertNear(3.80, result.completedBars[1].close)
        assertNear(2000.50, requireNotNull(result.completedBars[1].amount))
        check(result.fetchedAtMillis == 2_026_081_712_000L)
        check(result.source == MarketDataSource.TENCENT)
        check(transport.requests.single().url.contains("newfqkline/get"))
        check(transport.requests.single().url.contains(",qfq"))
    }

    fun failedNewEndpointFallsBackToLegacyFqKline() {
        val transport = RecordingTransport { request ->
            if (request.url.contains("newfqkline")) {
                HttpResponse(503, "unavailable", 1L)
            } else {
                HttpResponse(200, qfqResponse(), 2L)
            }
        }

        val result = TencentDailyDataSource(transport).fetch(
            HistoricalRequest(
                code = "600664",
                adjustment = PriceAdjustment.QFQ,
                asOfDateYmd = "20260817",
                minimumCompletedBars = 2
            )
        )

        check(transport.requests.size == 2)
        check(transport.requests[1].url.contains("fqkline/get"))
        check(result.completedBars.size == 2)
        check(result.diagnostics[0].status == SourceAttemptStatus.FAILED)
        check(result.diagnostics[1].status == SourceAttemptStatus.SUCCESS)
    }

    fun indexUsesOrdinaryDayArrayWithExplicitNoneArgument() {
        val transport = RecordingTransport {
            HttpResponse(200, dayResponse(), 3L)
        }
        val result = TencentDailyDataSource(transport).fetch(
            HistoricalRequest(
                code = "000002.SH",
                adjustment = PriceAdjustment.NONE,
                asOfDateYmd = "20260817",
                minimumCompletedBars = 1
            )
        )

        check(result.completedBars.size == 1)
        assertNear(3330.0, result.completedBars.single().close)
        check(transport.requests.single().url.contains(",day,,,120,none"))
        check(!transport.requests.single().url.contains(",qfq"))
    }

    fun legacyCorporateActionMetadataIsNotTreatedAsAmount() {
        val transport = RecordingTransport {
            HttpResponse(200, legacyCorporateActionResponse(), 4L)
        }
        val result = TencentDailyDataSource(transport).fetch(
            HistoricalRequest(
                code = "603065",
                adjustment = PriceAdjustment.QFQ,
                asOfDateYmd = "20260817",
                minimumCompletedBars = 1
            )
        )

        check(result.completedBars.single().amount == null)
        assertNear(12.36, result.completedBars.single().close)
    }

    fun malformedHighLowDataFailsClosed() {
        val transport = RecordingTransport {
            HttpResponse(200, dirtyResponse(), 3L)
        }
        try {
            TencentDailyDataSource(transport).fetch(
                HistoricalRequest(
                    code = "600664",
                    adjustment = PriceAdjustment.QFQ,
                    asOfDateYmd = "20260817",
                    minimumCompletedBars = 0
                )
            )
            error("expected HistoricalDataException")
        } catch (error: HistoricalDataException) {
            check(error.message!!.contains("历史"))
        }
    }

    private fun assertNear(expected: Double, actual: Double) {
        check(kotlin.math.abs(expected - actual) < 0.000001) {
            "expected $expected but got $actual"
        }
    }

    private fun qfqResponse(): String = """
        {"code":0,"data":{"sh600664":{"qfqday":[
          ["2026-08-13","3.60","3.70","3.75","3.55","100",{},"1.10","1000.25",""] ,
          ["2026-08-14","3.70","3.80","3.85","3.65","200",{},"1.20","2000.50",""] ,
          ["2026-08-17","3.80","3.90","3.95","3.75","300",{},"1.30","3000.75",""]
        ]}}}
    """.trimIndent()

    private fun legacyCorporateActionResponse(): String = """
        {"code":0,"data":{"sh603065":{"qfqday":[
          ["2026-06-11","12.36","12.36","12.36","12.36","128522",{"nd":"2025","fh_sh":"2"}],
          ["2026-08-17","16.07","16.46","16.79","15.72","315607"]
        ]}}}
    """.trimIndent()

    private fun dayResponse(): String = """
        {"code":0,"data":{"sh000002":{"day":[
          ["2026-08-14","3320","3330","3340","3310","100000"],
          ["2026-08-17","3330","3340","3350","3320","120000"]
        ]}}}
    """.trimIndent()

    private fun dirtyResponse(): String = """
        {"code":0,"data":{"sh600664":{"qfqday":[
          ["2026-08-14","3.70","3.80","3.60","3.90","200"]
        ]}}}
    """.trimIndent()

    private class RecordingTransport(
        private val responder: (HttpRequest) -> HttpResponse
    ) : HttpTransport {
        val requests = ArrayList<HttpRequest>()

        override fun get(request: HttpRequest): HttpResponse {
            requests += request
            return responder(request)
        }
    }
}
