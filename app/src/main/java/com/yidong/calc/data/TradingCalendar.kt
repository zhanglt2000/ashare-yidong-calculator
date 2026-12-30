package com.yidong.calc.data

import com.yidong.calc.engine.TradingCalendar as EngineTradingCalendar
import java.util.Arrays

/**
 * Compact `RandomAccess` `List<String>` backed by a single primitive `IntArray` of `YYYYMMDD`
 * integers. Avoids allocating 1,460+ `String` objects during calendar JSON parsing while
 * preserving 100% `List<String>` API, `equals`, `hashCode`, and O(1) indexed access.
 */
internal class YmdIntDateList(
    internal val ymdInts: IntArray,
    private val count: Int = ymdInts.size,
) : AbstractList<String>(), RandomAccess {
    @Volatile
    private var stringCache: Array<String?>? = null

    override val size: Int
        get() = count

    override fun get(index: Int): String {
        if (index < 0 || index >= count) {
            throw IndexOutOfBoundsException("Index: $index, Size: $count")
        }
        var cache = stringCache
        if (cache == null) {
            cache = arrayOfNulls(count)
            stringCache = cache
        }
        cache[index]?.let { return it }
        val formatted = formatYmdInt(ymdInts[index])
        cache[index] = formatted
        return formatted
    }

    internal fun binarySearchYmd(ymdInt: Int): Int =
        Arrays.binarySearch(ymdInts, 0, count, ymdInt)

    companion object {
        internal fun formatYmdInt(ymd: Int): String {
            val b = ByteArray(8)
            var v = ymd
            b[7] = ('0'.code + v % 10).toByte(); v /= 10
            b[6] = ('0'.code + v % 10).toByte(); v /= 10
            b[5] = ('0'.code + v % 10).toByte(); v /= 10
            b[4] = ('0'.code + v % 10).toByte(); v /= 10
            b[3] = ('0'.code + v % 10).toByte(); v /= 10
            b[2] = ('0'.code + v % 10).toByte(); v /= 10
            b[1] = ('0'.code + v % 10).toByte(); v /= 10
            b[0] = ('0'.code + v % 10).toByte()
            return String(b, Charsets.ISO_8859_1)
        }
    }
}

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
    val normalizedStartDateYmd: String
    val normalizedEndDateYmd: String
    private val normalizedOpenDates: List<String>
    private val fastYmdList: YmdIntDateList?

    init {
        if (skipInitValidation.get() == true) {
            normalizedStartDateYmd = startDateYmd
            normalizedEndDateYmd = endDateYmd
            normalizedOpenDates = openDates
            fastYmdList = openDates as? YmdIntDateList
        } else {
            val start = DateTokens.normalize(startDateYmd)
            val end = DateTokens.normalize(endDateYmd)
            require(start <= end) { "calendar startDate must not be after endDate" }
            normalizedStartDateYmd = start
            normalizedEndDateYmd = end

            if (generatedAt != null) {
                require(generatedAt.isNotBlank()) { "generatedAt must not be blank" }
            }
            if (schemaVersion != null) {
                require(schemaVersion > 0) { "schemaVersion must be positive" }
            }

            val count = openDates.size
            if (count == 0) {
                normalizedOpenDates = emptyList()
                fastYmdList = null
            } else {
                var allAlreadyNormalized = true
                var normalizedList: ArrayList<String>? = null
                var prev: String? = null
                for (i in 0 until count) {
                    val raw = openDates[i]
                    val norm = DateTokens.normalize(raw)
                    if (prev != null) {
                        val cmp = prev.compareTo(norm)
                        if (cmp == 0) throw IllegalArgumentException("calendar openDates contains duplicates")
                        if (cmp > 0) throw IllegalArgumentException("calendar openDates must be strictly ascending")
                    }
                    if (allAlreadyNormalized && norm !== raw) {
                        allAlreadyNormalized = false
                        normalizedList = ArrayList<String>(count).apply {
                            for (j in 0 until i) add(openDates[j])
                        }
                    }
                    normalizedList?.add(norm)
                    prev = norm
                }
                val dates = normalizedList ?: openDates
                require(dates.first() >= start && dates.last() <= end) {
                    "calendar openDates must stay inside startDate/endDate"
                }
                normalizedOpenDates = dates
                fastYmdList = dates as? YmdIntDateList
            }
        }
    }

    /** Cached engine-side calendar sharing the validated ascending list. */
    internal val engineCalendar: EngineTradingCalendar by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val fast = fastYmdList
        if (fast != null) {
            EngineTradingCalendar.fromValidatedInts(fast, fast.ymdInts, fast.size)
        } else {
            EngineTradingCalendar.fromValidated(normalizedOpenDates)
        }
    }

    private fun binarySearchNormalized(normalizedYmd: String): Int {
        val fast = fastYmdList
        if (fast != null && normalizedYmd.length == 8) {
            val ymdInt = DateTokens.parse8DigitYmdInt(normalizedYmd, 0)
            if (ymdInt >= 0) return fast.binarySearchYmd(ymdInt)
        }
        return normalizedOpenDates.binarySearch(normalizedYmd)
    }

    fun isOpen(dateYmd: String): Boolean {
        val norm = DateTokens.normalize(dateYmd)
        return binarySearchNormalized(norm) >= 0
    }

    /** Fast lookup for callers that already hold a normalized YYYYMMDD date. */
    internal fun isOpenNormalized(normalizedYmd: String): Boolean =
        binarySearchNormalized(normalizedYmd) >= 0

    internal fun lastOpenBefore(normalizedYmd: String): String? {
        val idx = binarySearchNormalized(normalizedYmd)
        val pos = if (idx >= 0) idx - 1 else (-idx - 1) - 1
        return if (pos >= 0) normalizedOpenDates[pos] else null
    }

    internal fun lastOpenOnOrBefore(normalizedYmd: String): String? {
        val idx = binarySearchNormalized(normalizedYmd)
        val pos = if (idx >= 0) idx else (-idx - 1) - 1
        return if (pos >= 0) normalizedOpenDates[pos] else null
    }

    internal fun firstOpenAfter(normalizedYmd: String): String? {
        val idx = binarySearchNormalized(normalizedYmd)
        val pos = if (idx >= 0) idx + 1 else (-idx - 1)
        return if (pos < normalizedOpenDates.size) normalizedOpenDates[pos] else null
    }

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
        if (count == 0) return emptyList()
        val idx = binarySearchNormalized(after)
        val startPos = if (idx >= 0) idx + 1 else (-idx - 1)
        val available = normalizedOpenDates.size - startPos
        if (available < count) {
            throw CalendarCoverageException(
                "calendar has only ${available.coerceAtLeast(0)} open dates after $after; requested $count"
            )
        }
        val out = ArrayList<String>(count)
        for (i in 0 until count) out.add(normalizedOpenDates[startPos + i])
        return out
    }

    fun openDatesBetween(startYmd: String, endYmd: String): List<String> {
        val start = DateTokens.normalize(startYmd)
        val end = DateTokens.normalize(endYmd)
        require(start <= end) { "range start must not be after range end" }
        requireCoveredThrough(start)
        requireCoveredThrough(end)
        val sIdx = binarySearchNormalized(start)
        val from = if (sIdx >= 0) sIdx else (-sIdx - 1)
        val eIdx = binarySearchNormalized(end)
        val to = if (eIdx >= 0) eIdx + 1 else (-eIdx - 1)
        if (from >= to) return emptyList()
        val out = ArrayList<String>(to - from)
        for (i in from until to) out.add(normalizedOpenDates[i])
        return out
    }

    internal companion object {
        private val skipInitValidation = ThreadLocal.withInitial { false }

        fun fromPreValidated(
            openDates: List<String>,
            normalizedStart: String,
            normalizedEnd: String,
            generatedAt: String?,
            schemaVersion: Int?
        ): TradingCalendar {
            skipInitValidation.set(true)
            return try {
                TradingCalendar(
                    openDates = openDates,
                    startDateYmd = normalizedStart,
                    endDateYmd = normalizedEnd,
                    generatedAt = generatedAt,
                    schemaVersion = schemaVersion
                )
            } finally {
                skipInitValidation.set(false)
            }
        }
    }
}

class CalendarCoverageException(message: String) : MarketDataException(message)

fun interface TradingCalendarSource {
    fun load(): TradingCalendar
}

/**
 * Single-pass strict JSON parser for [TradingCalendar].
 * Parses `openDates` directly into a compact primitive [IntArray] (zero per-date String
 * allocation) while enforcing full JSON validity and strict calendar invariants.
 */
object TradingCalendarJson {
    fun parse(json: String): TradingCalendar {
        try {
            val scanner = CalendarJsonScanner(json)
            return scanner.parseCalendar()
        } catch (error: MarketDataException) {
            throw error
        } catch (error: Exception) {
            throw MarketDataException("invalid trading calendar JSON", error)
        }
    }

    private class CalendarJsonScanner(private val src: String) {
        private val len = src.length
        private var pos = 0

        fun parseCalendar(): TradingCalendar {
            skipWs()
            expect('{')
            var startDate: String? = null
            var endDate: String? = null
            var openDateInts: IntArray? = null
            var openDateCount = 0
            var generatedAt: String? = null
            var schemaVersion: Int? = null

            skipWs()
            if (peek() != '}') {
                while (true) {
                    skipWs()
                    val key = readString()
                    skipWs()
                    expect(':')
                    skipWs()
                    when (key) {
                        "startDate" -> startDate = readString()
                        "endDate" -> endDate = readString()
                        "generatedAt" -> {
                            generatedAt = if (peek() == 'n') {
                                readNull()
                                null
                            } else {
                                readString().takeIf { it.isNotBlank() }
                            }
                        }
                        "schemaVersion" -> {
                            schemaVersion = if (peek() == 'n') {
                                readNull()
                                null
                            } else {
                                readInt()
                            }
                        }
                        "openDates" -> {
                            val parsed = readDateIntArray()
                            openDateInts = parsed.first
                            openDateCount = parsed.second
                        }
                        else -> skipValue()
                    }
                    skipWs()
                    val ch = peek()
                    if (ch == ',') {
                        pos++
                    } else if (ch == '}') {
                        break
                    } else {
                        throw IllegalArgumentException("expected ',' or '}' at $pos")
                    }
                }
            }
            expect('}')
            skipWs()
            if (pos != len) throw IllegalArgumentException("trailing JSON content at $pos")

            val start = DateTokens.normalize(startDate ?: throw IllegalArgumentException("missing startDate"))
            val end = DateTokens.normalize(endDate ?: throw IllegalArgumentException("missing endDate"))
            val startInt = DateTokens.parse8DigitYmdInt(start, 0)
            val endInt = DateTokens.parse8DigitYmdInt(end, 0)
            require(startInt <= endInt) { "calendar startDate must not be after endDate" }
            if (generatedAt != null) {
                require(generatedAt.isNotBlank()) { "generatedAt must not be blank" }
            }
            if (schemaVersion != null) {
                require(schemaVersion > 0) { "schemaVersion must be positive" }
            }
            val ints = openDateInts ?: throw IllegalArgumentException("missing openDates")
            if (openDateCount > 0) {
                require(ints[0] >= startInt && ints[openDateCount - 1] <= endInt) {
                    "calendar openDates must stay inside startDate/endDate"
                }
            }
            val datesList = if (openDateCount == 0) emptyList() else YmdIntDateList(ints, openDateCount)
            return TradingCalendar.fromPreValidated(
                openDates = datesList,
                normalizedStart = start,
                normalizedEnd = end,
                generatedAt = generatedAt,
                schemaVersion = schemaVersion
            )
        }

        private fun readDateIntArray(): Pair<IntArray, Int> {
            expect('[')
            var out = IntArray(1536)
            var count = 0
            skipWs()
            if (peek() == ']') {
                pos++
                return out to 0
            }
            var prevInt = -1
            val s = src
            val n = len
            while (true) {
                // Ultra-fast compact path for `"YYYYMMDD",` / `"YYYYMMDD"]` — ZERO String allocations!
                val p = pos
                if (p + 10 < n && s[p] == '"' && s[p + 9] == '"') {
                    val ymdInt = DateTokens.parse8DigitYmdInt(s, p + 1)
                    if (ymdInt >= 0) {
                        if (prevInt >= 0) {
                            if (prevInt == ymdInt) throw IllegalArgumentException("calendar openDates contains duplicates")
                            if (prevInt > ymdInt) throw IllegalArgumentException("calendar openDates must be strictly ascending")
                        }
                        prevInt = ymdInt
                        if (count == out.size) out = out.copyOf(out.size * 2)
                        out[count++] = ymdInt
                        val after = p + 10
                        val nextCh = s[after]
                        if (nextCh == ',') {
                            pos = after + 1
                            if (pos < n && s[pos] == '"') continue
                            skipWs()
                            continue
                        } else if (nextCh == ']') {
                            pos = after + 1
                            return out to count
                        }
                        pos = after
                        skipWs()
                        val ch = peek()
                        if (ch == ',') {
                            pos++
                            skipWs()
                            continue
                        } else if (ch == ']') {
                            pos++
                            return out to count
                        } else {
                            throw IllegalArgumentException("expected ',' or ']' at $pos")
                        }
                    }
                }

                skipWs()
                expect('"')
                val strStart = pos
                var hasEscape = false
                while (pos < n) {
                    val c = s[pos]
                    if (c == '"') break
                    if (c == '\\') {
                        hasEscape = true
                        pos += 2
                        continue
                    }
                    if (c < ' ') throw IllegalArgumentException("unescaped control char at $pos")
                    pos++
                }
                if (pos >= n) throw IllegalArgumentException("unterminated string")
                val strEnd = pos
                pos++
                val normalized = if (!hasEscape) {
                    DateTokens.normalizeSlice(s, strStart, strEnd)
                } else {
                    DateTokens.normalize(unescape(strStart, strEnd))
                }
                val ymdInt = DateTokens.parse8DigitYmdInt(normalized, 0)
                if (prevInt >= 0) {
                    if (prevInt == ymdInt) throw IllegalArgumentException("calendar openDates contains duplicates")
                    if (prevInt > ymdInt) throw IllegalArgumentException("calendar openDates must be strictly ascending")
                }
                prevInt = ymdInt
                if (count == out.size) out = out.copyOf(out.size * 2)
                out[count++] = ymdInt
                skipWs()
                val ch = peek()
                if (ch == ',') {
                    pos++
                    skipWs()
                } else if (ch == ']') {
                    pos++
                    return out to count
                } else {
                    throw IllegalArgumentException("expected ',' or ']' at $pos")
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val s = pos
            var hasEscape = false
            while (pos < len) {
                val c = src[pos]
                if (c == '"') break
                if (c == '\\') {
                    hasEscape = true
                    pos += 2
                    continue
                }
                if (c < ' ') throw IllegalArgumentException("unescaped control char at $pos")
                pos++
            }
            if (pos >= len) throw IllegalArgumentException("unterminated string")
            val e = pos
            pos++
            return if (!hasEscape) src.substring(s, e) else unescape(s, e)
        }

        private fun unescape(start: Int, end: Int): String {
            val sb = StringBuilder(end - start)
            var i = start
            while (i < end) {
                val c = src[i++]
                if (c != '\\') {
                    sb.append(c)
                } else {
                    if (i >= end) throw IllegalArgumentException("bad escape")
                    when (val esc = src[i++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (i + 4 > end) throw IllegalArgumentException("bad unicode escape")
                            sb.append(src.substring(i, i + 4).toInt(16).toChar())
                            i += 4
                        }
                        else -> throw IllegalArgumentException("invalid escape \\$esc")
                    }
                }
            }
            return sb.toString()
        }

        private fun readInt(): Int {
            val s = pos
            if (pos < len && src[pos] == '-') pos++
            val digitsStart = pos
            while (pos < len && src[pos] in '0'..'9') pos++
            if (pos == digitsStart) throw IllegalArgumentException("expected int at $s")
            return src.substring(s, pos).toInt()
        }

        private fun readNull() {
            if (pos + 4 <= len && src.regionMatches(pos, "null", 0, 4)) {
                pos += 4
            } else {
                throw IllegalArgumentException("expected null at $pos")
            }
        }

        private fun skipValue() {
            skipWs()
            when (peek()) {
                '"' -> {
                    pos++
                    while (pos < len) {
                        val c = src[pos++]
                        if (c == '"') return
                        if (c == '\\') {
                            if (pos >= len) throw IllegalArgumentException("unterminated escape")
                            pos++
                        }
                    }
                    throw IllegalArgumentException("unterminated string")
                }
                '{' -> {
                    pos++
                    skipWs()
                    if (peek() == '}') { pos++; return }
                    while (true) {
                        skipWs()
                        readString()
                        skipWs()
                        expect(':')
                        skipValue()
                        skipWs()
                        when (peek()) {
                            ',' -> pos++
                            '}' -> { pos++; return }
                            else -> throw IllegalArgumentException("bad object at $pos")
                        }
                    }
                }
                '[' -> {
                    pos++
                    skipWs()
                    if (peek() == ']') { pos++; return }
                    while (true) {
                        skipValue()
                        skipWs()
                        when (peek()) {
                            ',' -> pos++
                            ']' -> { pos++; return }
                            else -> throw IllegalArgumentException("bad array at $pos")
                        }
                    }
                }
                't' -> {
                    if (pos + 4 <= len && src.regionMatches(pos, "true", 0, 4)) pos += 4
                    else throw IllegalArgumentException("bad literal at $pos")
                }
                'f' -> {
                    if (pos + 5 <= len && src.regionMatches(pos, "false", 0, 5)) pos += 5
                    else throw IllegalArgumentException("bad literal at $pos")
                }
                'n' -> readNull()
                else -> {
                    val s = pos
                    if (pos < len && src[pos] == '-') pos++
                    val ds = pos
                    while (pos < len && src[pos] in '0'..'9') pos++
                    if (pos == ds) throw IllegalArgumentException("expected value at $s")
                    if (pos < len && src[pos] == '.') {
                        pos++
                        while (pos < len && src[pos] in '0'..'9') pos++
                    }
                    if (pos < len && (src[pos] == 'e' || src[pos] == 'E')) {
                        pos++
                        if (pos < len && (src[pos] == '+' || src[pos] == '-')) pos++
                        while (pos < len && src[pos] in '0'..'9') pos++
                    }
                }
            }
        }

        private fun skipWs() {
            while (pos < len) {
                val c = src[pos]
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++ else break
            }
        }

        private fun peek(): Char =
            if (pos < len) src[pos] else throw IllegalArgumentException("unexpected EOF")

        private fun expect(expected: Char) {
            if (pos >= len || src[pos] != expected) {
                throw IllegalArgumentException("expected '$expected' at $pos")
            }
            pos++
        }
    }
}
