package com.zhanglt2000.yidong

import com.zhanglt2000.yidong.engine.PriceDisplay
import org.junit.Assert.*
import org.junit.Test

class PriceDisplayTest {
    @Test fun percentagesUsePreviousCloseAndKeepSignedTwoDecimals() {
        assertEquals("+3.50%", PriceDisplay.percent(10.35, 10.0))
        assertEquals("-3.50%", PriceDisplay.percent(9.65, 10.0))
        assertEquals("+0.00%", PriceDisplay.percent(10.0, 10.0))
        assertEquals("10.35（较昨收 +3.50%）", PriceDisplay.label(10.35, 10.0))
    }

    @Test fun usesDisplayedCentPriceAndSuppressesNegativeZero() {
        assertEquals("+3.50%", PriceDisplay.percent(10.354, 10.0))
        assertEquals("+0.00%", PriceDisplay.percent(100.0, 100.001))
    }

    @Test fun unavailableBaselineNeverProducesInvalidPercent() {
        for (baseline in listOf(null, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals("—", PriceDisplay.percent(10.0, baseline))
        }
        assertEquals("—", PriceDisplay.percent(Double.NaN, 10.0))
    }
}
