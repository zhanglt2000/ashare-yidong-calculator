package com.zhanglt2000.yidong.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Immutable open-date calendar loaded from an APK asset.
 *
 * Supported JSON schema (the producer may add unrelated fields):
 * {
 *   "schemaVersion": 1,
 *   "startDate": "20220101",
 *   "endDate": "20271231",
 *   "generatedAt": "2026-08-17T12:00:00+08:00",
 *   "openDates": ["20220104", "20220105"]
 * }
 */
data class TradingCalendar(
    val openDates: List<String>,
    val startDateYmd: String,
    val endDateYmd: String,
    val generatedAt: String? = null,
    val schemaVersion: Int? = null
) {
    private val openDateSet: Set<String>

    init {
        val start = DateTokens.normalize(startDateYmd)
        val end = DateTokens.normalize(endDateYmd)
        require(start <= end) { "calendar startDate must not be after endDate" }

        val normalized = openDates.map(DateTokens::normalize)
        require(normalized == normalized.distinct()) { "calendar openDates contains duplicates" }
        require(normalized.zipWithNext().all { (a, b) -> a < b }) {
            "calendar openDates must be strictly ascending"
        }
        require(normalized.all { it in start..end }) {
            "calendar openDates must stay inside startDate/endDate"
        }
        if (generatedAt != null) {
            require(generatedAt.isNotBlank()) { "generatedAt must not be blank" }
        }
        if (schemaVersion != null) {
            require(schemaVersion > 0) { "schemaVersion must be positive" }
        }
        openDateSet = normalized.toHashSet()
    }

    val normalizedStartDateYmd: String
        get() = DateTokens.normalize(startDateYmd)

    val normalizedEndDateYmd: String
        get() = DateTokens.normalize(endDateYmd)

    fun isOpen(dateYmd: String): Boolean = openDateSet.contains(DateTokens.normalize(dateYmd))

    fun requireCoveredThrough(dateYmd: String) {
        val date = DateTokens.normalize(dateYmd)
        if (date > normalizedEndDateYmd) {
            throw CalendarCoverageException(
                "calendar ends at $normalizedEndDateYmd; cannot fabricate dates through $date"
            )
        }
        if (date < normalizedStartDateYmd) {
            throw CalendarCoverageException(
                "calendar starts at $normalizedStartDateYmd; cannot answer $date"
            )
        }
    }

    /** Returns at most [count] future open dates, or throws if the asset is too short. */
    fun nextOpenDates(afterDateYmd: String, count: Int): List<String> {
        require(count >= 0) { "count must not be negative" }
        val after = DateTokens.normalize(afterDateYmd)
        if (after >= normalizedEndDateYmd && count > 0) {
            throw CalendarCoverageException("no calendar coverage after $after")
        }
        val result = openDates
            .asSequence()
            .map(DateTokens::normalize)
            .filter { it > after }
            .take(count)
            .toList()
        if (result.size < count) {
            throw CalendarCoverageException(
                "calendar has only ${result.size} open dates after $after; requested $count"
            )
        }
        return result
    }

    fun openDatesBetween(startYmd: String, endYmd: String): List<String> {
        val start = DateTokens.normalize(startYmd)
        val end = DateTokens.normalize(endYmd)
        require(start <= end) { "range start must not be after range end" }
        requireCoveredThrough(start)
        requireCoveredThrough(end)
        return openDates.map(DateTokens::normalize).filter { it in start..end }
    }
}

class CalendarCoverageException(message: String) : MarketDataException(message)

fun interface TradingCalendarSource {
    fun load(): TradingCalendar
}

/** Android's built-in org.json is sufficient; no JSON dependency is required. */
object TradingCalendarJson {
    fun parse(json: String): TradingCalendar {
        try {
            val root = JSONObject(json)
            val start = root.getString("startDate")
            val end = root.getString("endDate")
            val dates = root.getJSONArray("openDates").toDateStrings()
            val generatedAt = root.optString("generatedAt", "").takeIf { it.isNotBlank() }
            val schemaVersion = if (root.has("schemaVersion") && !root.isNull("schemaVersion")) {
                root.getInt("schemaVersion")
            } else {
                null
            }
            return TradingCalendar(
                openDates = dates,
                startDateYmd = start,
                endDateYmd = end,
                generatedAt = generatedAt,
                schemaVersion = schemaVersion
            )
        } catch (error: MarketDataException) {
            throw error
        } catch (error: Exception) {
            throw MarketDataException("invalid trading calendar JSON", error)
        }
    }

    private fun JSONArray.toDateStrings(): List<String> {
        val result = ArrayList<String>(length())
        for (index in 0 until length()) {
            val value = optString(index, "")
            if (value.isBlank()) throw IllegalArgumentException("openDates[$index] is blank")
            result += DateTokens.normalize(value)
        }
        return result
    }
}
