package com.zhanglt2000.yidong
import com.zhanglt2000.yidong.ui.StockSearch
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

class StockSearchLiveTest {
    @Test fun liveNameAndInitialsResolveTheExpectedAShare() {
        assumeTrue(System.getenv("STOCK_SEARCH_LIVE") == "1")
        for ((query, symbol) in listOf("csbm" to "000158.SZ", "常山北明" to "000158.SZ", "wdzc" to "920002.BJ", "中芯国际" to "688981.SH")) {
            assertEquals(query, symbol, StockSearch.exact(query, StockSearch.fetch(query))?.symbol)
        }
    }
}
