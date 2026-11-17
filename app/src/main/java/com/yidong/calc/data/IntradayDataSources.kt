package com.yidong.calc.data

import org.json.JSONObject

private const val DEFAULT_INTRADAY_TIMEOUT_MILLIS = 4_000

object IntradayPayloadParsers {
    private val tencentTimeRegex = Regex("""^\d{4}$""")
    private val eastmoneyTimeRegex = Regex("""^\d{4}-\d{2}-\d{2}\s+(\d{2}:\d{2})$""")

    fun parseTencentMinute(
        body: String,
        canonicalCode: String,
        fallbackPreClose: Double,
        fetchedAtMillis: Long
    ): IntradaySeries {
        val symbol = MarketSymbols.toTencentSymbol(canonicalCode)
        val root = try {
            JSONObject(body)
        } catch (error: Exception) {
            throw MarketDataException("腾讯分时响应不是 JSON", error)
        }
        if (root.optInt("code", -1) != 0) {
            throw MarketDataException("腾讯分时接口报错 code=${root.opt("code")}")
        }
        val data = root.optJSONObject("data")
            ?: throw MarketDataException("腾讯分时缺少 data")
        val instrument = data.optJSONObject(symbol)
            ?: throw MarketDataException("腾讯分时缺少 $symbol")
        val minuteObj = instrument.optJSONObject("data")
            ?: throw MarketDataException("腾讯分时缺少分钟节点")
        val dateYmd = DateTokens.normalize(minuteObj.optString("date", ""))

        val qtArr = instrument.optJSONObject("qt")?.optJSONArray(symbol)
        val preClose = qtArr?.optString(4)?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?: fallbackPreClose
        require(preClose.isFinite() && preClose > 0.0) { "腾讯分时缺少有效昨收" }

        val rows = minuteObj.optJSONArray("data")
            ?: throw MarketDataException("腾讯分时缺少分钟序列")
        val points = ArrayList<IntradayPoint>(rows.length())
        for (i in 0 until rows.length()) {
            val parts = rows.optString(i, "").trim().split(Regex("\\s+"))
            if (parts.size < 2) continue
            val hhmm = parts[0]
            if (!tencentTimeRegex.matches(hhmm)) continue
            if (hhmm < "0930" || hhmm > "1500" || (hhmm in "1131".."1259")) continue
            val price = parts[1].toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: continue
            val vol = parts.getOrNull(2)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            val amount = parts.getOrNull(3)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            val avg = if (vol != null && amount != null) {
                (amount / (vol * 100.0)).takeIf { it.isFinite() && it > 0.0 }
            } else {
                null
            }
            points += IntradayPoint("${hhmm.substring(0, 2)}:${hhmm.substring(2, 4)}", price, avg)
        }
        if (points.isEmpty()) throw MarketDataException("腾讯分时序列为空")
        return IntradaySeries(
            code = canonicalCode,
            tradeDateYmd = dateYmd,
            preClose = preClose,
            sourceName = "腾讯分时",
            points = points,
            fetchedAtMillis = fetchedAtMillis
        )
    }

    fun parseEastmoneyTrends(
        body: String,
        canonicalCode: String,
        fallbackPreClose: Double,
        fetchedAtMillis: Long
    ): IntradaySeries {
        val root = try {
            JSONObject(body)
        } catch (error: Exception) {
            throw MarketDataException("东财分时响应不是 JSON", error)
        }
        if (root.optInt("rc", -1) != 0) {
            throw MarketDataException("东财分时接口报错 rc=${root.opt("rc")}")
        }
        val data = root.optJSONObject("data")
            ?: throw MarketDataException("东财分时缺少 data")
        val preClose = data.optDouble("preClose", Double.NaN)
            .takeIf { it.isFinite() && it > 0.0 }
            ?: fallbackPreClose
        require(preClose.isFinite() && preClose > 0.0) { "东财分时缺少有效昨收" }

        val trends = data.optJSONArray("trends")
            ?: throw MarketDataException("东财分时缺少 trends")
        var dateYmd: String? = null
        val points = ArrayList<IntradayPoint>(trends.length())
        for (i in 0 until trends.length()) {
            val parts = trends.optString(i, "").split(',')
            if (parts.size < 3) continue
            val rawTime = parts[0].trim()
            val match = eastmoneyTimeRegex.matchEntire(rawTime) ?: continue
            val hhmm = match.groupValues[1]
            if (hhmm < "09:30" || hhmm > "15:00" || (hhmm in "11:31".."12:59")) continue
            if (dateYmd == null) dateYmd = DateTokens.normalize(rawTime.substring(0, 10))
            val price = parts[2].trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: continue
            val avg = parts.getOrNull(7)?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
            points += IntradayPoint(hhmm, price, avg)
        }
        val resolvedDate = dateYmd ?: throw MarketDataException("东财分时序列为空")
        if (points.isEmpty()) throw MarketDataException("东财分时序列为空")
        return IntradaySeries(
            code = canonicalCode,
            tradeDateYmd = resolvedDate,
            preClose = preClose,
            sourceName = "东财分时",
            points = points,
            fetchedAtMillis = fetchedAtMillis
        )
    }
}

class TencentIntradayDataSource(
    private val transport: HttpTransport,
    private val clock: TimeProvider = SystemTimeProvider,
    private val timeoutMillis: Int = DEFAULT_INTRADAY_TIMEOUT_MILLIS
) : IntradayDataSource {
    override fun fetch(code: String, fallbackPreClose: Double): IntradaySeries {
        val canonical = MarketSymbols.canonicalCode(code)
        val symbol = MarketSymbols.toTencentSymbol(canonical)
        val response = try {
            transport.get(
                HttpRequest(
                    url = "https://web.ifzq.gtimg.cn/appstock/app/minute/query?code=$symbol",
                    headers = mapOf(
                        "Referer" to "https://gu.qq.com/",
                        "User-Agent" to "Mozilla/5.0 (Android)"
                    ),
                    connectTimeoutMillis = timeoutMillis,
                    readTimeoutMillis = timeoutMillis
                )
            )
        } catch (error: Exception) {
            throw MarketDataException("腾讯分时请求失败", error)
        }
        if (!response.isSuccessful) {
            throw MarketDataException("腾讯分时 HTTP ${response.statusCode}")
        }
        val fetchedAt = response.fetchedAtMillis.takeIf { it > 0L } ?: clock.nowMillis()
        return IntradayPayloadParsers.parseTencentMinute(
            body = response.body,
            canonicalCode = canonical,
            fallbackPreClose = fallbackPreClose,
            fetchedAtMillis = fetchedAt
        )
    }
}

class EastmoneyIntradayDataSource(
    private val transport: HttpTransport,
    private val clock: TimeProvider = SystemTimeProvider,
    private val timeoutMillis: Int = DEFAULT_INTRADAY_TIMEOUT_MILLIS
) : IntradayDataSource {
    override fun fetch(code: String, fallbackPreClose: Double): IntradaySeries {
        val canonical = MarketSymbols.canonicalCode(code)
        val board = MarketSymbols.board(canonical)
        val market = if (board == MarketBoard.SH) "1" else "0"
        val secid = "$market.${canonical.substringBefore('.')}"
        val url = "https://push2.eastmoney.com/api/qt/stock/trends2/get" +
            "?fields1=f1,f2,f3,f4,f5,f6,f7,f8,f9,f10,f11,f12,f13" +
            "&fields2=f51,f52,f53,f54,f55,f56,f57,f58&secid=$secid&ndays=1"
        val response = try {
            transport.get(
                HttpRequest(
                    url = url,
                    headers = mapOf(
                        "Referer" to "https://quote.eastmoney.com/",
                        "User-Agent" to "Mozilla/5.0 (Android)"
                    ),
                    connectTimeoutMillis = timeoutMillis,
                    readTimeoutMillis = timeoutMillis
                )
            )
        } catch (error: Exception) {
            throw MarketDataException("东财分时请求失败", error)
        }
        if (!response.isSuccessful) {
            throw MarketDataException("东财分时 HTTP ${response.statusCode}")
        }
        val fetchedAt = response.fetchedAtMillis.takeIf { it > 0L } ?: clock.nowMillis()
        return IntradayPayloadParsers.parseEastmoneyTrends(
            body = response.body,
            canonicalCode = canonical,
            fallbackPreClose = fallbackPreClose,
            fetchedAtMillis = fetchedAt
        )
    }
}

class FallbackIntradayDataSource(
    private val primary: IntradayDataSource,
    private val backup: IntradayDataSource
) : IntradayDataSource {
    constructor(transport: HttpTransport) : this(
        primary = TencentIntradayDataSource(transport),
        backup = EastmoneyIntradayDataSource(transport)
    )

    override fun fetch(code: String, fallbackPreClose: Double): IntradaySeries {
        val canonical = MarketSymbols.canonicalCode(code)
        val first = try {
            primary.fetch(canonical, fallbackPreClose)
        } catch (primaryError: Exception) {
            return try {
                backup.fetch(canonical, fallbackPreClose)
            } catch (backupError: Exception) {
                throw MarketDataException(
                    "分时数据不可用: ${primaryError.message}; ${backupError.message}",
                    backupError
                )
            }
        }
        if (first.points.any { it.avgPrice != null } || MarketSymbols.board(canonical) != MarketBoard.BJ) {
            return first
        }
        return try {
            backup.fetch(canonical, fallbackPreClose)
        } catch (_: Exception) {
            first
        }
    }
}
