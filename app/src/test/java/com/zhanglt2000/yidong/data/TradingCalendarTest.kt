package com.zhanglt2000.yidong.data

/** Dependency-free JVM tests; run this object's main after the Android project is wired. */
object TradingCalendarTest {
    @JvmStatic
    fun main(args: Array<String>) {
        parsesAssetSchemaAndRejectsFutureFabrication()
        duplicateAndOutOfRangeDatesAreRejected()
    }

    fun parsesAssetSchemaAndRejectsFutureFabrication() {
        val calendar = TradingCalendarJson.parse(
            """
            {
              "schemaVersion": 1,
              "startDate": "20220101",
              "endDate": "20271231",
              "generatedAt": "2026-08-17T10:00:00+08:00",
              "openDates": ["20220104", "20220105", "20220106", "20220107"]
            }
            """.trimIndent()
        )

        check(calendar.schemaVersion == 1)
        check(calendar.generatedAt == "2026-08-17T10:00:00+08:00")
        check(calendar.isOpen("2022-01-05"))
        check(!calendar.isOpen("2022-01-08"))
        check(listOf("20220105", "20220106") == calendar.nextOpenDates("20220104", 2))
        check(listOf("20220105", "20220106") == calendar.openDatesBetween("20220105", "20220106"))

        try {
            calendar.nextOpenDates("20271231", 1)
            error("expected CalendarCoverageException")
        } catch (_: CalendarCoverageException) {
            // The calendar must never invent a future trading date.
        }
    }

    fun duplicateAndOutOfRangeDatesAreRejected() {
        val duplicate = """
            {"startDate":"20220101","endDate":"20220131","openDates":["20220104","20220104"]}
        """.trimIndent()
        val outOfRange = """
            {"startDate":"20220101","endDate":"20220131","openDates":["20220201"]}
        """.trimIndent()

        assertMarketDataFailure { TradingCalendarJson.parse(duplicate) }
        assertMarketDataFailure { TradingCalendarJson.parse(outOfRange) }
    }

    private fun assertMarketDataFailure(block: () -> Unit) {
        try {
            block()
            error("expected invalid calendar failure")
        } catch (_: MarketDataException) {
            // Expected: parser and model both fail closed.
        }
    }
}
