package com.zhanglt2000.yidong.ui

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** Search metadata only: prices still come from each app's existing market pipeline. */
data class StockMatch(val code: String, val name: String, val initials: String, val market: String) {
    val symbol: String get() = "$code.$market"
    fun json() = JSONObject().put("code", code).put("name", name).put("initials", initials).put("market", market)
}

object StockSearch {
    fun key(text: String) = text.trim().lowercase(Locale.ROOT)

    fun directCode(text: String): String? {
        val m = Regex("^(?:(sh|sz|bj))?(\\d{6})(?:\\.(sh|sz|bj))?$", RegexOption.IGNORE_CASE)
            .matchEntire(text.trim()) ?: return null
        val prefix = m.groupValues[1]
        val suffix = m.groupValues[3]
        if (prefix.isNotEmpty() && suffix.isNotEmpty() && !prefix.equals(suffix, true)) return null
        return m.groupValues[2]
    }

    fun exact(query: String, items: List<StockMatch>): StockMatch? {
        val q = key(query)
        return items.filter { key(it.name) == q || key(it.initials) == q || it.code == q || key(it.symbol) == q }
            .singleOrNull()
    }

    fun parse(body: String): List<StockMatch> {
        val table = JSONObject(body).getJSONObject("QuotationCodeTable")
        require(table.optInt("Status", -1) == 0) { "检索服务暂不可用" }
        val rows = table.optJSONArray("Data") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            val item = rows.optJSONObject(i) ?: return@mapNotNull null
            val market = when (item.optString("SecurityType")) {
                "1", "25" -> "SH"
                "2" -> "SZ"
                "27" -> "BJ"
                else -> return@mapNotNull null // Exclude indices, funds, B shares and other markets.
            }
            val code = item.optString("Code")
            val name = item.optString("Name").trim()
            if (!Regex("\\d{6}").matches(code) || name.isEmpty()) return@mapNotNull null
            StockMatch(code, name, item.optString("PinYin").uppercase(Locale.ROOT), market)
        }.distinctBy { it.symbol }.take(8)
    }

    fun fetch(query: String): List<StockMatch> {
        val q = query.trim()
        require(q.isNotEmpty() && q.length <= 32) { "请输入股票名称、代码或首字母" }
        val address = "https://searchapi.eastmoney.com/api/suggest/get?type=14&count=20&input=" +
            URLEncoder.encode(q, "UTF-8")
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 3500
            connection.readTimeout = 3500
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Android)")
            connection.setRequestProperty("Referer", "https://quote.eastmoney.com/")
            require(connection.responseCode == 200) { "检索服务 HTTP ${connection.responseCode}" }
            return parse(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        } finally { connection.disconnect() }
    }
}
