package com.yidong.calc

import com.yidong.calc.data.HistoricalDataSourcesTest
import com.yidong.calc.data.MarketSymbolsTest
import com.yidong.calc.data.RealtimeDataSourcesTest
import com.yidong.calc.data.TradingCalendarTest
import com.yidong.calc.engine.YidongEngineTest
import org.junit.Test

/** Makes the dependency-free check-style cases visible to Gradle/JUnit. */
class RegressionSuiteTest {
    @Test fun engineCodeMappingAndThresholds() =
        YidongEngineTest.testCodeMappingAndThresholds()

    @Test fun enginePythonRoundingAndTriggerPrices() =
        YidongEngineTest.testPythonRoundingAndTriggerPrices()

    @Test fun engineRealtimeCalculationAndReport() =
        YidongEngineTest.testRealtimeCalculationAndReport()

    @Test fun engineMissingFutureCalendarOnlySkipsBoardPath() =
        YidongEngineTest.testMissingFutureCalendarOnlySkipsBoardPath()

    @Test fun engineDailyFallbackAndIndexFallback() =
        YidongEngineTest.testDailyFallbackAndIndexFallback()

    @Test fun engineTargetDateAdvancesToNextSession() =
        YidongEngineTest.testTargetDateAdvancesCalculationToNextSession()

    @Test fun realtimeTencentParser() =
        RealtimeDataSourcesTest.tencentParserReadsStockAndIndexAndKeepsTimestamp()

    @Test fun realtimeMixedSourceFallback() =
        RealtimeDataSourcesTest.fallbackAllowsStockAndIndexToComeFromDifferentSources()

    @Test fun realtimeDirtyTencentFallback() =
        RealtimeDataSourcesTest.dirtyTencentStockFallsBackToSina()

    @Test fun realtimeUnavailableDiagnostics() =
        RealtimeDataSourcesTest.unavailableStockExposesBothSourceFailures()

    @Test fun historyIntradayIsolation() =
        HistoricalDataSourcesTest.newFqKlineQfqdayIsParsedAndIntradayRowIsIsolated()

    @Test fun historyLegacyEndpointFallback() =
        HistoricalDataSourcesTest.failedNewEndpointFallsBackToLegacyFqKline()

    @Test fun historyIndexUsesOrdinaryDay() =
        HistoricalDataSourcesTest.indexUsesOrdinaryDayArrayWithExplicitNoneArgument()

    @Test fun historyLegacyMetadataIsNotAmount() =
        HistoricalDataSourcesTest.legacyCorporateActionMetadataIsNotTreatedAsAmount()

    @Test fun historyRejectsDirtyHighLow() =
        HistoricalDataSourcesTest.malformedHighLowDataFailsClosed()

    @Test fun calendarParsesAndRejectsFabrication() =
        TradingCalendarTest.parsesAssetSchemaAndRejectsFutureFabrication()

    @Test fun calendarRejectsInvalidDates() =
        TradingCalendarTest.duplicateAndOutOfRangeDatesAreRejected()

    @Test fun symbolsNormalizeExchanges() =
        MarketSymbolsTest.normalizesAllThreeExchangePrefixes()

    @Test fun symbolsNormalizeDates() =
        MarketSymbolsTest.dateNormalizationIsStrictAndEngineFriendly()
}
