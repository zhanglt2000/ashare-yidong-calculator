package com.zhanglt2000.yidong.ui

import com.zhanglt2000.yidong.data.HttpRequest
import com.zhanglt2000.yidong.data.HttpTransport
import com.zhanglt2000.yidong.data.MarketDataException
import com.zhanglt2000.yidong.data.MarketSymbols
import com.zhanglt2000.yidong.data.RealtimePayloadParsers

/** Optional UI metadata only. Never supplies prices to the calculation engine. */
object HistoryStockNames {
    fun usableName(code: String, name: String?): String? = name?.trim()?.takeIf {
        it.isNotEmpty() && it != code && it != MarketSymbols.canonicalCode(code)
    }

    fun fetch(codes: List<String>, transport: HttpTransport): Map<String, String> {
        val canonical = codes.mapNotNull { runCatching { MarketSymbols.canonicalCode(it) }.getOrNull() }
            .distinct().take(20).toSet()
        if (canonical.isEmpty()) return emptyMap()
        val symbols = canonical.joinToString(",", transform = MarketSymbols::toTencentSymbol)
        val response = transport.get(HttpRequest(
            url = "https://qt.gtimg.cn/q=$symbols",
            headers = mapOf("Referer" to "https://gu.qq.com/", "User-Agent" to "Mozilla/5.0 (Android)"),
        ))
        if (!response.isSuccessful) throw MarketDataException("历史名称 HTTP ${response.statusCode}")
        return RealtimePayloadParsers.parseTencent(
            body = response.body,
            requestedCodes = canonical,
            stockCode = canonical.first(),
            fetchedAtMillis = response.fetchedAtMillis,
        ).quotesByCode.mapNotNull { (canonicalCode, quote) ->
            val code = canonicalCode.substringBefore('.')
            usableName(code, quote.name)?.let { code to it }
        }.toMap()
    }
}
