package com.yidong.calc.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class IntradayDataSourcesTest {
    @Test
    fun parsesTencentMinuteForSzAndExcludesAfterHours() {
        val body = """
            {"code":0,"data":{"sz000001":{
              "data":{"date":"20261117","data":[
                "0930 12.25 5643 6912675.00",
                "1130 12.30 10000 12280000.00",
                "1200 12.30 10000 12280000.00",
                "1500 12.35 20000 24600000.00",
                "1530 12.35 20000 24600000.00"
              ]},
              "qt":{"sz000001":["51","平安银行","000001","12.35","12.20"]}
            }}}
        """.trimIndent()

        val series = IntradayPayloadParsers.parseTencentMinute(body, "000001.SZ", 12.10, 1000L)
        assertEquals("20261117", series.tradeDateYmd)
        assertEquals(12.20, series.preClose, 1e-6)
        assertEquals("腾讯分时", series.sourceName)
        assertEquals(listOf("09:30", "11:30", "15:00"), series.points.map { it.timeHhmm })
        assertEquals(12.25, series.points[0].avgPrice!!, 1e-4)
    }

    @Test
    fun parsesBjMinuteWithoutAmountAsNullAvgPrice() {
        val body = """
            {"code":0,"data":{"bj920002":{
              "data":{"date":"20261117","data":["0930 46.63 11","0931 46.83 140"]},
              "qt":{"bj920002":["62","万达轴承","920002","46.83","46.63"]}
            }}}
        """.trimIndent()

        val series = IntradayPayloadParsers.parseTencentMinute(body, "920002.BJ", 46.63, 1000L)
        assertEquals(2, series.points.size)
        assertNull(series.points[0].avgPrice)
        assertEquals(46.83, series.points[1].price, 1e-6)
    }

    @Test
    fun parsesEastmoneyTrendsAndFiltersCallAuction() {
        val body = """
            {"rc":0,"data":{"preClose":12.3,"trends":[
              "2026-11-17 09:25,12.25,12.25,12.25,12.25,0,0.00,12.250",
              "2026-11-17 09:30,12.25,12.28,12.29,12.25,100,122700.00,12.270",
              "2026-11-17 15:00,12.30,12.31,12.31,12.30,50,61500.00,12.285"
            ]}}
        """.trimIndent()

        val series = IntradayPayloadParsers.parseEastmoneyTrends(body, "000001.SZ", 12.00, 1000L)
        assertEquals("20261117", series.tradeDateYmd)
        assertEquals("东财分时", series.sourceName)
        assertEquals(2, series.points.size)
        assertEquals(12.270, series.points[0].avgPrice!!, 1e-4)
    }

    @Test
    fun fallbackUpgradesBjWithoutAvgUsingEastmoneyAndFallsBackGracefully() {
        val bjTencent = """
            {"code":0,"data":{"bj920002":{
              "data":{"date":"20261117","data":["0930 46.63 11"]},
              "qt":{"bj920002":["62","万达轴承","920002","46.63","46.63"]}
            }}}
        """.trimIndent()
        val bjEastmoney = """
            {"rc":0,"data":{"preClose":46.63,"trends":[
              "2026-11-17 09:30,46.63,46.63,46.63,46.63,11,51293.00,46.630"
            ]}}
        """.trimIndent()

        val upgraded = FallbackIntradayDataSource(
            object : HttpTransport {
                override fun get(request: HttpRequest): HttpResponse {
                    val body = if (request.url.contains("gtimg.cn")) bjTencent else bjEastmoney
                    return HttpResponse(200, body, 1000L)
                }
            }
        ).fetch("920002.BJ", 46.63)
        assertEquals("东财分时", upgraded.sourceName)
        assertEquals(46.630, upgraded.points[0].avgPrice!!, 1e-4)

        val keptTencent = FallbackIntradayDataSource(
            object : HttpTransport {
                override fun get(request: HttpRequest): HttpResponse {
                    if (request.url.contains("gtimg.cn")) return HttpResponse(200, bjTencent, 1000L)
                    throw HttpTransportException("backup down")
                }
            }
        ).fetch("920002.BJ", 46.63)
        assertEquals("腾讯分时", keptTencent.sourceName)

        assertThrows(MarketDataException::class.java) {
            FallbackIntradayDataSource(
                object : HttpTransport {
                    override fun get(request: HttpRequest): HttpResponse = throw HttpTransportException("down")
                }
            ).fetch("000001.SZ", 12.0)
        }
    }
}
