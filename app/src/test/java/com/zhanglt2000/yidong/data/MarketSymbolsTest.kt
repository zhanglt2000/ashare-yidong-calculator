package com.zhanglt2000.yidong.data

/** Dependency-free JVM tests; run this object's main after the Android project is wired. */
object MarketSymbolsTest {
    @JvmStatic
    fun main(args: Array<String>) {
        normalizesAllThreeExchangePrefixes()
        dateNormalizationIsStrictAndEngineFriendly()
    }

    fun normalizesAllThreeExchangePrefixes() {
        check(MarketSymbols.canonicalCode("600664") == "600664.SH")
        check(MarketSymbols.canonicalIndexCode("000002") == "000002.SH")
        check(MarketSymbols.canonicalIndexCode("沪A") == "000002.SH")
        check(MarketSymbols.canonicalCode("000002") == "000002.SZ")
        check(MarketSymbols.canonicalCode("399107.SZ") == "399107.SZ")
        check(MarketSymbols.canonicalCode("300001") == "300001.SZ")
        check(MarketSymbols.canonicalCode("bj899050") == "899050.BJ")
        check(MarketSymbols.toTencentSymbol("899050.BJ") == "bj899050")
        check(MarketSymbols.toSinaSymbol("399107.SZ") == "sz399107")
    }

    fun dateNormalizationIsStrictAndEngineFriendly() {
        check(DateTokens.normalize("2026-08-17") == "20260817")
        check(DateTokens.normalize("20260817") == "20260817")
    }
}
