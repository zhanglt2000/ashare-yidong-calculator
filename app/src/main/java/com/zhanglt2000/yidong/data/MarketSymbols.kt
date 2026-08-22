package com.zhanglt2000.yidong.data

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle

enum class MarketBoard(val suffix: String, val providerPrefix: String) {
    SH("SH", "sh"),
    SZ("SZ", "sz"),
    BJ("BJ", "bj")
}

/** Code and date normalization shared by all adapters. */
object MarketSymbols {
    private val indexAliases = mapOf(
        "上证A股" to "000002.SH",
        "沪A" to "000002.SH",
        "深证A指" to "399107.SZ",
        "深A" to "399107.SZ",
        "上证指数" to "000001.SH",
        "上证" to "000001.SH",
        "创业板指" to "399006.SZ",
        "创业板" to "399006.SZ",
        "创业板综" to "399102.SZ",
        "创业板综指" to "399102.SZ",
        "科创板综" to "000698.SH",
        "科创板综指" to "000698.SH",
        "北证50" to "899050.BJ",
        "沪深300" to "000300.SH",
        "上证50" to "000016.SH"
    )
    private val sixDigits = Regex("\\d{6}")
    private val prefixCode = Regex("(?i)^(SH|SZ|BJ)(\\d{6})$")
    private val suffixCode = Regex("(?i)^(\\d{6})\\.(SH|SZ|BJ)$")
    private val suffixWithoutDot = Regex("(?i)^(\\d{6})(SH|SZ|BJ)$")

    fun canonicalCode(raw: String): String {
        val value = raw.trim().replace(" ", "").uppercase()
        val match = prefixCode.matchEntire(value)
        if (match != null) {
            return match.groupValues[2] + "." + match.groupValues[1]
        }
        val dotted = suffixCode.matchEntire(value)
        if (dotted != null) {
            return dotted.groupValues[1] + "." + dotted.groupValues[2]
        }
        val undotted = suffixWithoutDot.matchEntire(value)
        if (undotted != null) {
            return undotted.groupValues[1] + "." + undotted.groupValues[2]
        }
        if (!sixDigits.matches(value)) {
            throw IllegalArgumentException("unsupported market code: $raw")
        }
        val board = inferBoard(value)
        return "$value.${board.suffix}"
    }

    /**
     * Index inference equivalent to the Python core's _idx(): plain 000xxx
     * indices are Shanghai, while plain 399xxx indices are Shenzhen.
     * Callers should still pass an explicit suffix whenever the code is
     * ambiguous outside the known index catalog.
     */
    fun canonicalIndexCode(raw: String): String {
        val alias = indexAliases[raw.trim()]
        if (alias != null) return alias
        val value = raw.trim().replace(" ", "").uppercase()
        if (value.contains('.') || value.matches(prefixCode) || value.matches(suffixWithoutDot)) {
            return canonicalCode(value)
        }
        if (!sixDigits.matches(value)) return canonicalCode(value)
        val board = when {
            value.startsWith("8") || value.startsWith("92") || value.startsWith("89") -> MarketBoard.BJ
            value.startsWith("000") || value.startsWith("0006") -> MarketBoard.SH
            else -> MarketBoard.SZ
        }
        return "$value.${board.suffix}"
    }

    fun board(raw: String): MarketBoard {
        val canonical = canonicalCode(raw)
        return when (canonical.substringAfter('.')) {
            "SH" -> MarketBoard.SH
            "SZ" -> MarketBoard.SZ
            "BJ" -> MarketBoard.BJ
            else -> error("unsupported market suffix: $canonical")
        }
    }

    fun toTencentSymbol(raw: String): String {
        val canonical = canonicalCode(raw)
        val code = canonical.substringBefore('.')
        return board(canonical).providerPrefix + code
    }

    fun toSinaSymbol(raw: String): String = toTencentSymbol(raw)

    fun canonicalFromProviderSymbol(raw: String): String {
        val value = raw.trim()
        val match = prefixCode.matchEntire(value)
            ?: throw IllegalArgumentException("unsupported provider symbol: $raw")
        return match.groupValues[2] + "." + match.groupValues[1].uppercase()
    }

    private fun inferBoard(code: String): MarketBoard {
        return when {
            code.startsWith("8") || code.startsWith("92") -> MarketBoard.BJ
            code.startsWith("6") -> MarketBoard.SH
            else -> MarketBoard.SZ
        }
    }
}

object DateTokens {
    private val basicFormatter = DateTimeFormatter.ofPattern("uuuuMMdd")
        .withResolverStyle(ResolverStyle.STRICT)
    private val dashedFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd")
        .withResolverStyle(ResolverStyle.STRICT)

    fun normalize(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty()) throw IllegalArgumentException("date must not be blank")
        val parsed = try {
            when {
                value.matches(Regex("\\d{8}")) -> LocalDate.parse(value, basicFormatter)
                value.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) -> LocalDate.parse(value, dashedFormatter)
                else -> throw IllegalArgumentException("unsupported date: $raw")
            }
        } catch (error: DateTimeParseException) {
            throw IllegalArgumentException("invalid date: $raw", error)
        }
        return parsed.format(basicFormatter)
    }

    fun isBefore(left: String, right: String): Boolean = normalize(left) < normalize(right)

    fun isAfter(left: String, right: String): Boolean = normalize(left) > normalize(right)
}
