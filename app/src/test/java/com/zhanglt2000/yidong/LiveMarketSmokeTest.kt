package com.zhanglt2000.yidong

import com.zhanglt2000.yidong.data.FallbackRealtimeRepository
import com.zhanglt2000.yidong.data.HistoricalRequest
import com.zhanglt2000.yidong.data.JavaNetHttpTransport
import com.zhanglt2000.yidong.data.PriceAdjustment
import com.zhanglt2000.yidong.data.RealtimeRequest
import com.zhanglt2000.yidong.data.TencentDailyDataSource
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in real-network smoke test: set YIDONG_LIVE_TEST=1. */
class LiveMarketSmokeTest {
    @Test
    fun phoneDataSourcesReturnUsableStockAndIndexData() {
        assumeTrue("live test disabled", System.getenv("YIDONG_LIVE_TEST") == "1")

        val transport = JavaNetHttpTransport()
        val realtime = FallbackRealtimeRepository(transport).fetch(
            RealtimeRequest("600664.SH", "000002.SH"),
        )
        check(realtime.stock.price > 0.0)
        check(realtime.stock.preClose != null && realtime.stock.preClose!! > 0.0)
        check(realtime.index != null && realtime.index!!.price > 0.0)

        val asOf = LocalDate.now(ZoneId.of("Asia/Shanghai"))
            .format(DateTimeFormatter.BASIC_ISO_DATE)
        val history = TencentDailyDataSource(transport).fetch(
            HistoricalRequest(
                code = "600664.SH",
                adjustment = PriceAdjustment.QFQ,
                asOfDateYmd = asOf,
                limit = 120,
                minimumCompletedBars = 31,
                isolateAsOfDateBar = true,
            ),
        )
        check(history.completedBars.size >= 31)
        check(history.completedBars.zipWithNext().all { (a, b) ->
            a.normalizedDateYmd < b.normalizedDateYmd
        })
    }
}
