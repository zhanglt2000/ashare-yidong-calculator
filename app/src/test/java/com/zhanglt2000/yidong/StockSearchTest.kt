package com.zhanglt2000.yidong
import com.zhanglt2000.yidong.ui.StockSearch
import com.zhanglt2000.yidong.ui.StockMatch

import org.junit.Assert.*
import org.junit.Test

class StockSearchTest {
    @Test fun parsesRealInitialsAndChineseSearch() {
        val body = javaClass.getResource("/search-live.json")!!.readText()
        val fixture = org.json.JSONObject(body)
        for (query in listOf("csbm", "常山北明")) {
            val matches = StockSearch.parse(fixture.getJSONObject(query).toString())
            assertEquals("000158.SZ", StockSearch.exact(query, matches)!!.symbol)
            assertEquals("常山北明", matches.single().name)
        }
        val bj = StockSearch.parse(fixture.getJSONObject("wdzc").toString()).single()
        assertEquals("920002.BJ", bj.symbol)
        assertEquals("万达轴承", bj.name)
    }
    @Test fun filtersNonASharesAndSupportsStarBoard() {
        val fixture = org.json.JSONObject(javaClass.getResource("/search-live.json")!!.readText())
        assertEquals(listOf("000002.SZ"),StockSearch.parse(fixture.getJSONObject("万科").toString()).map { it.symbol })
        val star = """{"QuotationCodeTable":{"Status":0,"Data":[{"Code":"688981","Name":"中芯国际","PinYin":"ZXGJ","SecurityType":"25"},{"Code":"000001","Name":"上证指数","SecurityType":"5"}]}}"""
        assertEquals("688981.SH",StockSearch.parse(star).single().symbol)
    }
    @Test fun neverPicksAmbiguousOrPartialNames() {
        val a=StockMatch("000158","常山北明","CSBM","SZ")
        val b=StockMatch("600000","另一个结果","CSBM","SH")
        assertNull(StockSearch.exact("csbm",listOf(a,b)))
        assertNull(StockSearch.exact("常山",listOf(a)))
        assertEquals(a,StockSearch.exact(" CSBM ",listOf(a)))
    }
    @Test fun acceptsOnlyExplicitCodeFormats() {
        listOf("000158","sz000158","000158.SZ"," sz000158.SZ ").forEach { assertEquals("000158",StockSearch.directCode(it)) }
        listOf("csbm","股票000158","12345","sh000158.SZ").forEach { assertNull(StockSearch.directCode(it)) }
    }
    @Test fun emptyResultsAndProtocolErrorsStayDistinct() {
        assertTrue(StockSearch.parse("""{"QuotationCodeTable":{"Status":0,"Data":null}}""").isEmpty())
        assertThrows(Exception::class.java) { StockSearch.parse("{}") }
        assertThrows(Exception::class.java) { StockSearch.parse("""{"QuotationCodeTable":{"Status":1}}""") }
    }
}
