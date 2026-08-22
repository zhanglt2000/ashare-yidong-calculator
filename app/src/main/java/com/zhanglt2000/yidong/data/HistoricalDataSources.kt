package com.zhanglt2000.yidong.data

import org.json.JSONArray
import org.json.JSONObject

private const val DEFAULT_HISTORY_TIMEOUT_MILLIS = 5_000

data class ValidatedHistoryPartition(
    val completedBars: List<DailyBar>,
    val asOfDateBar: DailyBar?
)

/** Fail-closed checks shared by any future historical provider. */
object HistoricalDataValidation {
    fun validateAndPartition(
        rawBars: List<DailyBar>,
        request: HistoricalRequest
    ): ValidatedHistoryPartition {
        if (rawBars.isEmpty()) throw HistoricalDataException("历史日线为空")
        val normalizedAsOf = request.normalizedAsOfDateYmd
        val dates = rawBars.map { it.normalizedDateYmd }
        val ascending = dates.zipWithNext().all { (a, b) -> a < b }
        val descending = dates.zipWithNext().all { (a, b) -> a > b }
        if (!ascending && !descending) {
            throw HistoricalDataException("历史日线日期不单调或存在重复")
        }

        val ordered = if (descending) rawBars.asReversed() else rawBars
        if (ordered.any { it.normalizedDateYmd > normalizedAsOf }) {
            throw HistoricalDataException("历史日线包含未来日期")
        }
        val sameDate = ordered.firstOrNull { it.normalizedDateYmd == normalizedAsOf }
        val completed = if (request.isolateAsOfDateBar) {
            ordered.filter { it.normalizedDateYmd < normalizedAsOf }
        } else {
            ordered.filter { it.normalizedDateYmd <= normalizedAsOf }
        }
        if (completed.size < request.minimumCompletedBars) {
            throw HistoricalDataException(
                "历史日线不足: ${completed.size} < ${request.minimumCompletedBars} 个已完成交易日"
            )
        }
        return ValidatedHistoryPartition(
            completedBars = completed,
            asOfDateBar = if (request.isolateAsOfDateBar) sameDate else null
        )
    }
}

/**
 * Tencent newfqkline is preferred. fqkline is retained as a narrow protocol
 * fallback because Tencent has changed the endpoint name in the past.
 */
class TencentDailyDataSource(
    private val transport: HttpTransport,
    private val clock: TimeProvider = SystemTimeProvider,
    private val timeoutMillis: Int = DEFAULT_HISTORY_TIMEOUT_MILLIS,
    private val endpointPaths: List<String> = listOf(
        "https://web.ifzq.gtimg.cn/appstock/app/newfqkline/get",
        "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get"
    )
) : HistoricalDataSource {
    override val source: MarketDataSource = MarketDataSource.TENCENT

    init {
        require(endpointPaths.isNotEmpty()) { "at least one Tencent history endpoint is required" }
    }

    override fun fetch(request: HistoricalRequest): HistoricalSeries {
        val symbol = MarketSymbols.toTencentSymbol(request.canonicalCode)
        val diagnostics = ArrayList<SourceDiagnostic>()
        val errors = ArrayList<String>()

        for (endpoint in endpointPaths) {
            val startedAt = clock.nowMillis()
            try {
                val url = buildUrl(endpoint, symbol, request)
                val response = transport.get(
                    HttpRequest(
                        url = url,
                        headers = mapOf(
                            "Referer" to "https://gu.qq.com/",
                            "User-Agent" to "Mozilla/5.0 (Android)"
                        ),
                        connectTimeoutMillis = timeoutMillis,
                        readTimeoutMillis = timeoutMillis
                    )
                )
                if (!response.isSuccessful) {
                    throw HistoricalDataException("HTTP ${response.statusCode}")
                }
                val rawBars = parseRows(response.body, symbol, request.adjustment)
                val partition = HistoricalDataValidation.validateAndPartition(rawBars, request)
                diagnostics += SourceDiagnostic(
                    source = source,
                    status = SourceAttemptStatus.SUCCESS,
                    message = endpoint.substringAfter("/appstock/app/").substringBefore("/get"),
                    attemptedAtMillis = startedAt,
                    elapsedMillis = (clock.nowMillis() - startedAt).coerceAtLeast(0L)
                )
                return HistoricalSeries(
                    code = request.canonicalCode,
                    adjustment = request.adjustment,
                    asOfDateYmd = request.normalizedAsOfDateYmd,
                    completedBars = partition.completedBars,
                    asOfDateBar = partition.asOfDateBar,
                    source = source,
                    fetchedAtMillis = response.fetchedAtMillis,
                    isolateAsOfDateBar = request.isolateAsOfDateBar,
                    diagnostics = diagnostics
                )
            } catch (error: Exception) {
                val message = error.message ?: error::class.java.simpleName
                errors += "${endpoint.substringAfter("/appstock/app/")}:$message"
                diagnostics += SourceDiagnostic(
                    source = source,
                    status = SourceAttemptStatus.FAILED,
                    message = message,
                    attemptedAtMillis = startedAt,
                    elapsedMillis = (clock.nowMillis() - startedAt).coerceAtLeast(0L)
                )
            }
        }
        throw HistoricalDataException("腾讯历史日线不可用: ${errors.joinToString(" | ")}")
    }

    private fun buildUrl(endpoint: String, symbol: String, request: HistoricalRequest): String {
        val query = buildString {
            append(symbol)
            append(",day,,,")
            append(request.limit)
            request.adjustment.queryArgument?.let {
                append(',')
                append(it)
            }
        }
        return "$endpoint?param=$query"
    }

    private fun parseRows(
        body: String,
        symbol: String,
        adjustment: PriceAdjustment
    ): List<DailyBar> {
        val root = try {
            JSONObject(body)
        } catch (error: Exception) {
            throw HistoricalDataException("腾讯历史响应不是 JSON", error)
        }
        val codeValue = root.opt("code")
        if (codeValue != null && codeValue.toString() != "0") {
            throw HistoricalDataException("腾讯历史接口 code=$codeValue")
        }
        val data = root.optJSONObject("data")
            ?: throw HistoricalDataException("腾讯历史响应缺少 data")
        val instrument = findInstrument(data, symbol)
            ?: throw HistoricalDataException("腾讯历史响应缺少 $symbol")
        val rows = instrument.optJSONArray(adjustment.responseKey)
            ?: throw HistoricalDataException("腾讯历史响应缺少 ${adjustment.responseKey}")
        if (rows.length() == 0) throw HistoricalDataException("腾讯历史 ${adjustment.responseKey} 为空")

        val result = ArrayList<DailyBar>(rows.length())
        for (index in 0 until rows.length()) {
            val row = rows.optJSONArray(index)
                ?: throw HistoricalDataException("腾讯历史第 $index 行不是数组")
            result += parseRow(row, index)
        }
        return result
    }

    private fun findInstrument(data: JSONObject, symbol: String): JSONObject? {
        data.optJSONObject(symbol)?.let { return it }
        val keys = data.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.equals(symbol, ignoreCase = true)) return data.optJSONObject(key)
        }
        // Some future Tencent responses may wrap a single instrument under a
        // non-symbol key. Accept that only when it is unambiguous.
        if (data.length() == 1) {
            val onlyKey = data.keys().let { if (it.hasNext()) it.next() else return null }
            return data.optJSONObject(onlyKey)
        }
        return null
    }

    private fun parseRow(row: JSONArray, index: Int): DailyBar {
        if (row.length() < 5) throw HistoricalDataException("腾讯历史第 $index 行字段不足")
        val date = value(row, 0).let {
            try {
                DateTokens.normalize(it)
            } catch (error: IllegalArgumentException) {
                throw HistoricalDataException("腾讯历史第 $index 行日期脏数据", error)
            }
        }
        val open = positive(value(row, 1), "open", index)
        val close = positive(value(row, 2), "close", index)
        val high = positive(value(row, 3), "high", index)
        val low = positive(value(row, 4), "low", index)
        val volume = optionalNonNegative(row, 5, "volume", index)
        // newfqkline stores a metadata placeholder at index 6, percentage at
        // index 7, and amount at index 8. Legacy fqkline may instead put a
        // corporate-action object at index 6 and omit amount entirely.
        val amount = optionalNonNegative(row, 8, "amount", index)
        return try {
            DailyBar(date, open, close, high, low, volume, amount)
        } catch (error: IllegalArgumentException) {
            throw HistoricalDataException("腾讯历史第 $index 行价格关系脏数据", error)
        }
    }

    private fun value(row: JSONArray, index: Int): String {
        if (index >= row.length() || row.isNull(index)) {
            throw HistoricalDataException("腾讯历史字段 $index 为空")
        }
        return row.optString(index, "").trim().ifEmpty {
            throw HistoricalDataException("腾讯历史字段 $index 为空")
        }
    }

    private fun positive(raw: String, field: String, index: Int): Double {
        val value = raw.toDoubleOrNull()
        if (value == null || !value.isFinite() || value <= 0.0) {
            throw HistoricalDataException("腾讯历史第 $index 行 $field 非正数")
        }
        return value
    }

    private fun optionalNonNegative(row: JSONArray, index: Int, field: String, rowIndex: Int): Double? {
        if (index >= row.length() || row.isNull(index)) return null
        val raw = row.optString(index, "").trim()
        if (raw.isEmpty()) return null
        val value = raw.toDoubleOrNull()
        if (value == null || !value.isFinite() || value < 0.0) {
            throw HistoricalDataException("腾讯历史第 $rowIndex 行 $field 脏数据")
        }
        return value
    }
}
