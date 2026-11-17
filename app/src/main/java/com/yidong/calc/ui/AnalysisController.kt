package com.yidong.calc.ui

/**
 * UI 与 engine/data 的最小边界。
 *
 * engine/data 只需要实现这个接口并在 Activity 创建时注入；UI 不知道行情来源、
 * 复权方式或计算细节，也不会在未接入引擎时展示伪造结果。
 */
fun interface AnalysisController {
    fun calculate(request: AnalysisRequest): AnalysisResult
}

data class AnalysisRequest(
    val normalizedCode: String,
    val requestedAtEpochMillis: Long,
)

sealed interface AnalysisResult {
    data class Report(
        val text: String,
        val generatedAtEpochMillis: Long,
        val dataStatus: String,
        val structured: com.yidong.calc.engine.YidongResult? = null,
        val intraday: com.yidong.calc.data.IntradaySeries? = null,
    ) : AnalysisResult

    data class Unavailable(
        val message: String,
    ) : AnalysisResult

    data class Failure(
        val message: String,
        val cause: Throwable? = null,
    ) : AnalysisResult
}
