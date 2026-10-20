package com.zhanglt2000.yidong

import com.zhanglt2000.yidong.data.HttpRequest
import com.zhanglt2000.yidong.data.HttpResponse
import com.zhanglt2000.yidong.data.HttpTransport
import com.zhanglt2000.yidong.data.MarketDataException
import com.zhanglt2000.yidong.ui.HistoryStockNames
import org.junit.Assert.*
import org.junit.Test

class HistoryStockNamesTest {
    @Test fun mapsReorderedBatchByCodeAndIgnoresUnrequestedRecords() {
        var calls = 0
        val transport = object : HttpTransport {
            override fun get(request: HttpRequest): HttpResponse {
                calls++
                assertEquals("https://qt.gtimg.cn/q=sh603065,sh600664", request.url)
                return HttpResponse(200,
                    """v_sh600664="1~乙公司~600664~8~7";v_sh600999="1~其他公司~600999~9~8";v_sh603065="1~甲公司~603065~14~13";""", 1L)
            }
        }
        assertEquals(mapOf("603065" to "甲公司", "600664" to "乙公司"),
            HistoryStockNames.fetch(listOf("603065", "600664", "603065"), transport))
        assertEquals(1, calls)
    }

    @Test fun placeholdersDoNotReplacePreviouslyKnownNames() {
        assertNull(HistoryStockNames.usableName("603065", null))
        assertNull(HistoryStockNames.usableName("603065", " "))
        assertNull(HistoryStockNames.usableName("603065", "603065"))
        assertNull(HistoryStockNames.usableName("603065", "603065.SH"))
        assertEquals("*ST示例", HistoryStockNames.usableName("603065", " *ST示例 "))
    }

    @Test fun emptyHistoryMakesNoNetworkRequest() {
        assertTrue(HistoryStockNames.fetch(emptyList(), object : HttpTransport {
            override fun get(request: HttpRequest): HttpResponse = error("Unexpected network request")
        }).isEmpty())
    }

    @Test(expected = MarketDataException::class) fun httpFailureDoesNotBecomeAName() {
        HistoryStockNames.fetch(listOf("603065"), object : HttpTransport {
            override fun get(request: HttpRequest) = HttpResponse(503, "unavailable", 1L)
        })
    }
}
