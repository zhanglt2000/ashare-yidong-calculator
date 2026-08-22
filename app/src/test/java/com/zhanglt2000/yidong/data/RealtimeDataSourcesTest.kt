package com.zhanglt2000.yidong.data

/** Dependency-free JVM tests; run this object's main after the Android project is wired. */
object RealtimeDataSourcesTest {
    @JvmStatic
    fun main(args: Array<String>) {
        tencentParserReadsStockAndIndexAndKeepsTimestamp()
        fallbackAllowsStockAndIndexToComeFromDifferentSources()
        dirtyTencentStockFallsBackToSina()
        unavailableStockExposesBothSourceFailures()
    }

    fun tencentParserReadsStockAndIndexAndKeepsTimestamp() {
        val raw = """
            v_sh600664="1~哈药股份~600664~3.82~3.78~3.80~3.90~3.70~0~0~0~0~0~0~0~0~0~0~0~0~0~0~0~0~0~0~0~0~0~0~0~0~0~0~0~0~1000~2000";
            v_sh000002="1~上证A股~000002~3340.10~3330.00~3331.00~3345.00~3320.00";
        """.trimIndent()

        val parsed = RealtimePayloadParsers.parseTencent(
            body = raw,
            requestedCodes = setOf("600664.SH", "000002.SH"),
            stockCode = "600664.SH",
            fetchedAtMillis = 1234L
        )

        val stock = parsed.quotesByCode["600664.SH"]
        val index = parsed.quotesByCode["000002.SH"]
        check(stock != null) { "Tencent stock quote was not parsed" }
        check(index != null) { "Tencent index quote was not parsed" }
        assertNear(3.82, stock!!.price)
        assertNear(3.78, stock.preClose!!)
        assertNear(3340.10, index!!.price)
        check(stock.fetchedAtMillis == 1234L)
        check(stock.source == MarketDataSource.TENCENT)
    }

    fun fallbackAllowsStockAndIndexToComeFromDifferentSources() {
        val transport = QueueTransport { request ->
            if (request.url.startsWith("https://qt.gtimg.cn")) {
                HttpResponse(
                    statusCode = 200,
                    body = "v_sh600664=\"1~哈药股份~600664~3.82~3.78~3.80~3.90~3.70\";",
                    fetchedAtMillis = 100L
                )
            } else {
                HttpResponse(
                    statusCode = 200,
                    body = "var hq_str_sh000002=\"上证A股,3331.00,3330.00,3340.10,3345.00,3320.00\";",
                    fetchedAtMillis = 200L
                )
            }
        }

        val snapshot = FallbackRealtimeRepository(
            transport = transport,
            clock = TimeProvider { 500L }
        ).fetch(RealtimeRequest("600664.SH", "000002.SH"))

        check(snapshot.stockSource == MarketDataSource.TENCENT)
        check(snapshot.indexSource == MarketDataSource.SINA)
        assertNear(3.82, snapshot.stock.price)
        assertNear(3340.10, snapshot.index!!.price)
        check(snapshot.fetchedAtMillis == 200L)
        check(snapshot.diagnostics[0].status == SourceAttemptStatus.PARTIAL)
        check(snapshot.diagnostics[1].status == SourceAttemptStatus.PARTIAL)
        check(transport.requests.size == 2)
    }

    fun dirtyTencentStockFallsBackToSina() {
        val transport = QueueTransport { request ->
            if (request.url.startsWith("https://qt.gtimg.cn")) {
                HttpResponse(
                    200,
                    "v_sh600664=\"1~哈药股份~600664~0~3.78~3.80~3.90~3.70\";" +
                        "v_sh000002=\"1~上证A股~000002~3340.10~3330.00~3331~3345~3320\";",
                    100L
                )
            } else {
                HttpResponse(
                    200,
                    "var hq_str_sh600664=\"哈药股份,3.80,3.78,3.82,3.90,3.70\";" +
                        "var hq_str_sh000002=\"上证A股,3330.00,3330.00,3340.10,3345.00,3320.00\";",
                    200L
                )
            }
        }

        val snapshot = FallbackRealtimeRepository(transport).fetch(
            RealtimeRequest("600664", "000002")
        )

        check(snapshot.stockSource == MarketDataSource.SINA)
        check(snapshot.indexSource == MarketDataSource.TENCENT)
        assertNear(3.82, snapshot.stock.price)
        check(snapshot.diagnostics.any { it.status == SourceAttemptStatus.PARTIAL })
    }

    fun unavailableStockExposesBothSourceFailures() {
        val transport = QueueTransport {
            HttpResponse(503, "", 10L)
        }
        try {
            FallbackRealtimeRepository(transport).fetch(RealtimeRequest("600664", "000002"))
            error("expected RealtimeUnavailableException")
        } catch (error: RealtimeUnavailableException) {
            check(error.diagnostics.size == 2)
            check(error.diagnostics.all { it.status == SourceAttemptStatus.FAILED })
            check(error.diagnostics.all { it.message.contains("HTTP 503") })
        }
    }

    private fun assertNear(expected: Double, actual: Double) {
        check(kotlin.math.abs(expected - actual) < 0.000001) {
            "expected $expected but got $actual"
        }
    }

    private class QueueTransport(
        private val responder: (HttpRequest) -> HttpResponse
    ) : HttpTransport {
        val requests = ArrayList<HttpRequest>()

        override fun get(request: HttpRequest): HttpResponse {
            requests += request
            return responder(request)
        }
    }
}
