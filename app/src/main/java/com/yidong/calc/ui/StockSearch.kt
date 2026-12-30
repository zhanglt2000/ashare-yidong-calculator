package com.yidong.calc.ui

import com.yidong.calc.data.FastParsers
import com.yidong.calc.data.HttpRequest
import com.yidong.calc.data.HttpTransport
import com.yidong.calc.data.JavaNetHttpTransport
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

/** Search metadata only: prices still come from each app's existing market pipeline. */
data class StockMatch(val code: String, val name: String, val initials: String, val market: String) {
    val symbol: String get() = "$code.$market"
    fun json() = JSONObject().put("code", code).put("name", name).put("initials", initials).put("market", market)
}

object StockSearch {
    private val SEARCH_HEADERS = mapOf(
        "User-Agent" to "Mozilla/5.0 (Android)",
        "Referer" to "https://quote.eastmoney.com/"
    )

    fun key(text: String) = text.trim().lowercase(Locale.ROOT)

    fun directCode(text: String): String? {
        var s = 0
        var e = text.length
        while (s < e && text[s] <= ' ') s++
        while (e > s && text[e - 1] <= ' ') e--
        val len = e - s
        if (len == 6) {
            return if (isSixDigits(text, s)) text.substring(s, e) else null
        }
        if (len == 8) {
            return if (isExchangePair(text, s) && isSixDigits(text, s + 2)) {
                text.substring(s + 2, e)
            } else {
                null
            }
        }
        if (len == 9) {
            return if (text[s + 6] == '.' && isSixDigits(text, s) && isExchangePair(text, s + 7)) {
                text.substring(s, s + 6)
            } else {
                null
            }
        }
        if (len == 11) {
            if (text[s + 8] != '.' || !isExchangePair(text, s) || !isSixDigits(text, s + 2) || !isExchangePair(text, s + 9)) {
                return null
            }
            val p0 = asciiLower(text[s])
            val p1 = asciiLower(text[s + 1])
            val s0 = asciiLower(text[s + 9])
            val s1 = asciiLower(text[s + 10])
            return if (p0 == s0 && p1 == s1) text.substring(s + 2, s + 8) else null
        }
        return null
    }

    fun exact(query: String, items: List<StockMatch>): StockMatch? {
        val q = key(query)
        var found: StockMatch? = null
        for (i in 0 until items.size) {
            val it = items[i]
            if (key(it.name) == q || key(it.initials) == q || it.code == q || key(it.symbol) == q) {
                if (found != null) return null
                found = it
            }
        }
        return found
    }

    fun parse(body: String): List<StockMatch> {
        val c = FastParsers.JsonCursor(body)
        var foundTable = false
        var statusOk = false
        var out: ArrayList<StockMatch>? = null

        c.skipWs()
        c.expect('{')
        c.skipWs()
        if (c.peek() != '}') {
            while (true) {
                c.skipWs()
                val key = c.readString()
                c.skipWs()
                c.expect(':')
                c.skipWs()
                if (key == "QuotationCodeTable" && c.peek() == '{') {
                    foundTable = true
                    c.expect('{')
                    c.skipWs()
                    if (c.peek() != '}') {
                        while (true) {
                            c.skipWs()
                            val tk = c.readString()
                            c.skipWs()
                            c.expect(':')
                            c.skipWs()
                            when {
                                tk == "Status" -> statusOk = FastParsers.isZeroScalar(c.readScalarAsStringOrNull())
                                tk == "Data" && c.peek() == '[' -> out = parseDataArray(c)
                                else -> c.skipValue()
                            }
                            c.skipWs()
                            when (c.peek()) {
                                ',' -> c.pos++
                                '}' -> { c.pos++; break }
                                else -> throw IllegalArgumentException("bad table at ${c.pos}")
                            }
                        }
                    } else {
                        c.pos++
                    }
                } else {
                    c.skipValue()
                }
                c.skipWs()
                when (c.peek()) {
                    ',' -> c.pos++
                    '}' -> break
                    else -> throw IllegalArgumentException("bad root at ${c.pos}")
                }
            }
        }
        c.expect('}')
        require(foundTable) { "缺少 QuotationCodeTable" }
        require(statusOk) { "检索服务暂不可用" }
        return out ?: emptyList()
    }

    private fun parseDataArray(c: FastParsers.JsonCursor): ArrayList<StockMatch> {
        c.expect('[')
        val out = ArrayList<StockMatch>(8)
        val seen = HashSet<String>(16)
        c.skipWs()
        if (c.peek() == ']') { c.pos++; return out }
        while (true) {
            c.skipWs()
            if (out.size >= 8 || c.peek() != '{') {
                c.skipValue()
            } else {
                parseDataItem(c)?.let { match ->
                    if (seen.add(match.symbol)) out.add(match)
                }
            }
            c.skipWs()
            when (c.peek()) {
                ',' -> c.pos++
                ']' -> { c.pos++; return out }
                else -> throw IllegalArgumentException("bad data array at ${c.pos}")
            }
        }
    }

    private fun parseDataItem(c: FastParsers.JsonCursor): StockMatch? {
        c.expect('{')
        c.skipWs()
        if (c.peek() == '}') { c.pos++; return null }
        var secType: String? = null
        var code: String? = null
        var name: String? = null
        var pinYin: String? = null
        while (true) {
            c.skipWs()
            val k = c.readString()
            c.skipWs()
            c.expect(':')
            c.skipWs()
            when (k) {
                "SecurityType" -> secType = c.readScalarAsStringOrNull()
                "Code" -> code = c.readScalarAsStringOrNull()
                "Name" -> name = c.readScalarAsStringOrNull()
                "PinYin" -> pinYin = c.readScalarAsStringOrNull()
                else -> c.skipValue()
            }
            c.skipWs()
            when (c.peek()) {
                ',' -> c.pos++
                '}' -> { c.pos++; break }
                else -> throw IllegalArgumentException("bad item at ${c.pos}")
            }
        }
        val market = when (secType) {
            "1", "25" -> "SH"
            "2" -> "SZ"
            "27" -> "BJ"
            else -> return null
        }
        val cVal = code ?: return null
        if (cVal.length != 6 || !isSixDigits(cVal, 0)) return null
        val nVal = name?.trim().orEmpty()
        if (nVal.isEmpty()) return null
        val py = pinYin?.uppercase(Locale.ROOT).orEmpty()
        return StockMatch(cVal, nVal, py, market)
    }

    fun fetch(query: String, transport: HttpTransport = JavaNetHttpTransport.shared): List<StockMatch> {
        val q = query.trim()
        require(q.isNotEmpty() && q.length <= 32) { "请输入股票名称、代码或首字母" }
        val address = "https://searchapi.eastmoney.com/api/suggest/get?type=14&count=20&input=" +
            URLEncoder.encode(q, "UTF-8")
        val response = transport.get(
            HttpRequest(
                url = address,
                headers = SEARCH_HEADERS,
                connectTimeoutMillis = 3_500,
                readTimeoutMillis = 3_500
            )
        )
        require(response.statusCode == 200) { "检索服务 HTTP ${response.statusCode}" }
        return parse(response.body)
    }

    private fun isSixDigits(s: String, offset: Int): Boolean {
        for (i in 0 until 6) {
            val c = s[offset + i]
            if (c < '0' || c > '9') return false
        }
        return true
    }

    private fun isExchangePair(s: String, offset: Int): Boolean {
        val c0 = asciiLower(s[offset])
        val c1 = asciiLower(s[offset + 1])
        return (c0 == 's' && (c1 == 'h' || c1 == 'z')) || (c0 == 'b' && c1 == 'j')
    }

    private fun asciiLower(c: Char): Char =
        if (c in 'A'..'Z') (c.code + 32).toChar() else c
}
