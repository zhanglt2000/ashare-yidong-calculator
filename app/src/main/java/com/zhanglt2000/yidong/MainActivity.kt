package com.zhanglt2000.yidong

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.zhanglt2000.yidong.ui.AnalysisController
import com.zhanglt2000.yidong.ui.AnalysisRequest
import com.zhanglt2000.yidong.ui.AnalysisResult
import com.zhanglt2000.yidong.ui.LocalAnalysisController
import com.zhanglt2000.yidong.ui.ReportStyler
import com.zhanglt2000.yidong.ui.StructuredReportView
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : android.app.Activity() {

    private lateinit var codeInput: AutoCompleteTextView
    private lateinit var calculateButton: Button
    private lateinit var copyButton: Button
    private lateinit var statusDot: TextView
    private lateinit var statusView: TextView
    private lateinit var statusProgress: ProgressBar
    private lateinit var reportContainer: LinearLayout
    private lateinit var cardsContainer: LinearLayout
    private lateinit var detailToggle: TextView
    private lateinit var reportView: TextView
    private var detailExpanded = false
    private lateinit var historyRow: LinearLayout

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val preferences: SharedPreferences by lazy {
        getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    }

    private val analysisController: AnalysisController by lazy {
        LocalAnalysisController(applicationContext)
    }

    private val recentCodes = mutableListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = color(R.color.yidong_background)
        window.navigationBarColor = color(R.color.yidong_background)
        setContentView(buildContentView())
        loadHistory()
        renderHistory()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun buildContentView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.yidong_background))
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }

        val titleRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(color(R.color.yidong_text_primary))
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
        }
        titleRow.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val localBadge = TextView(this).apply {
            text = getString(R.string.local_badge)
            setTextColor(color(R.color.yidong_accent_soft))
            textSize = 12f
            setPadding(dp(8), dp(5), dp(8), dp(5))
            setBackgroundResource(R.drawable.bg_badge)
        }
        titleRow.addView(localBadge)
        root.addView(titleRow, verticalParams(bottom = 12))

        val inputRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        codeInput = AutoCompleteTextView(this).apply {
            hint = getString(R.string.code_hint)
            setHintTextColor(color(R.color.yidong_text_muted))
            setTextColor(color(R.color.yidong_text_primary))
            textSize = 16f
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_DONE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            filters = arrayOf(InputFilter.LengthFilter(10))
            threshold = 0
            setPadding(dp(12), 0, dp(12), 0)
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            compoundDrawablePadding = dp(8)
            setBackgroundResource(R.drawable.bg_input)
        }
        inputRow.addView(codeInput, LinearLayout.LayoutParams(0, dp(52), 1f))

        calculateButton = Button(this).apply {
            text = getString(R.string.calculate)
            textSize = 15f
            setTextColor(Color.WHITE)
            isAllCaps = false
            setBackgroundResource(R.drawable.bg_button_primary)
            minHeight = 0
            minWidth = 0
            setPadding(dp(16), 0, dp(16), 0)
            setOnClickListener { submitCalculation() }
        }
        inputRow.addView(calculateButton, horizontalParams(start = 8, width = 96, height = 52))
        root.addView(inputRow, verticalParams(bottom = 8))

        codeInput.setOnEditorActionListener { _, actionId, event ->
            val submitted = actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (submitted) {
                submitCalculation()
                true
            } else {
                false
            }
        }

        val historyLabel = TextView(this).apply {
            text = getString(R.string.recent_codes)
            setTextColor(color(R.color.yidong_text_secondary))
            textSize = 12f
        }
        root.addView(historyLabel, verticalParams(bottom = 4))

        val historyScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        historyRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        historyScroll.addView(
            historyRow,
            android.widget.FrameLayout.LayoutParams(-2, dp(36)),
        )
        root.addView(historyScroll, verticalParams(bottom = 10, height = 36))

        val statusRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = TextView(this).apply {
            text = "●"
            textSize = 9f
            setTextColor(color(R.color.yidong_accent_soft))
        }
        statusRow.addView(statusDot)
        statusView = TextView(this).apply {
            text = getString(R.string.ready_status)
            setTextColor(color(R.color.yidong_text_secondary))
            textSize = 13f
        }
        statusRow.addView(
            statusView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            },
        )
        statusProgress = ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
            visibility = View.GONE
            indeterminateTintList = ColorStateList.valueOf(color(R.color.yidong_warn))
        }
        statusRow.addView(statusProgress, LinearLayout.LayoutParams(dp(18), dp(18)))
        root.addView(statusRow, verticalParams(bottom = 8))

        val reportHeader = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        val reportLabel = TextView(this).apply {
            text = getString(R.string.report_title)
            setTextColor(color(R.color.yidong_text_secondary))
            textSize = 12f
        }
        reportHeader.addView(reportLabel, LinearLayout.LayoutParams(0, -2, 1f))
        copyButton = Button(this).apply {
            text = getString(R.string.copy_report)
            textSize = 12f
            isAllCaps = false
            minHeight = 0
            minWidth = 0
            setPadding(dp(10), 0, dp(10), 0)
            setTextColor(color(R.color.yidong_accent_soft))
            setBackgroundResource(R.drawable.bg_button_ghost)
            isEnabled = false
            alpha = 0.5f
            setOnClickListener { copyReport() }
        }
        reportHeader.addView(copyButton, horizontalParams(start = 8, width = 84, height = 36))
        root.addView(reportHeader, verticalParams(bottom = 6))

        reportContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        cardsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        reportContainer.addView(cardsContainer)

        detailToggle = TextView(this).apply {
            textSize = 12f
            setTextColor(color(R.color.yidong_accent_soft))
            setPadding(0, dp(2), 0, dp(8))
            visibility = View.GONE
            setOnClickListener { toggleDetail() }
        }
        reportContainer.addView(detailToggle)

        reportView = TextView(this).apply {
            text = getString(R.string.report_placeholder)
            setTextColor(color(R.color.yidong_text_primary))
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.35f)
            setTextIsSelectable(true)
            isFocusable = true
            isFocusableInTouchMode = true
            movementMethod = android.text.method.ScrollingMovementMethod.getInstance()
        }
        reportContainer.addView(reportView)

        val reportScroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundResource(R.drawable.bg_report)
            isScrollbarFadingEnabled = true
            elevation = dp(3).toFloat()
            clipToOutline = true
        }
        reportScroll.addView(
            reportContainer,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        root.addView(reportScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        return root
    }

    private fun submitCalculation() {
        val code = normalizeCode(codeInput.text?.toString().orEmpty())
        if (code == null) {
            setStatus(getString(R.string.invalid_code), StatusTone.ERROR)
            codeInput.requestFocus()
            return
        }

        rememberCode(code)
        setCalculating(true)
        copyButton.isEnabled = false
        copyButton.alpha = 0.5f
        detailExpanded = false
        cardsContainer.visibility = View.GONE
        detailToggle.visibility = View.GONE
        reportView.visibility = View.VISIBLE
        setStatus(getString(R.string.calculating_status, code), StatusTone.WARN)
        reportView.text = getString(R.string.calculating_report, code)

        val request = AnalysisRequest(
            normalizedCode = code,
            requestedAtEpochMillis = System.currentTimeMillis(),
        )
        worker.execute {
            val result = try {
                analysisController.calculate(request)
            } catch (error: Throwable) {
                AnalysisResult.Failure(
                    message = error.message ?: getString(R.string.unknown_error),
                    cause = error,
                )
            }
            mainHandler.post {
                if (!isFinishing && !isDestroyed) renderResult(code, result)
            }
        }
    }

    private fun renderResult(code: String, result: AnalysisResult) {
        setCalculating(false)
        when (result) {
            is AnalysisResult.Report -> {
                reportView.text = ReportStyler.style(this, result.text)
                copyButton.isEnabled = result.text.isNotBlank()
                copyButton.alpha = if (result.text.isNotBlank()) 1f else 0.5f
                updateTriggerBadge(code, result.structured)
                renderStructured(result)
                setStatus(
                    getString(R.string.completed_status, result.dataStatus),
                    StatusTone.OK,
                )
            }

            is AnalysisResult.Unavailable -> {
                reportView.text = ReportStyler.style(this, buildUnavailableReport(code, result.message))
                copyButton.isEnabled = true
                copyButton.alpha = 1f
                setStatus(getString(R.string.engine_unavailable_status), StatusTone.WARN)
            }

            is AnalysisResult.Failure -> {
                reportView.text = ReportStyler.style(this, getString(R.string.failure_report, result.message))
                copyButton.isEnabled = true
                copyButton.alpha = 1f
                setStatus(getString(R.string.failure_status), StatusTone.ERROR)
            }
        }
    }

    private fun renderStructured(result: AnalysisResult.Report) {
        val structured = result.structured?.takeIf { it.error == null }
        if (structured == null) {
            cardsContainer.visibility = View.GONE
            detailToggle.visibility = View.GONE
            reportView.visibility = View.VISIBLE
            return
        }

        cardsContainer.removeAllViews()
        cardsContainer.addView(StructuredReportView.build(this, structured))
        cardsContainer.visibility = View.VISIBLE
        detailToggle.visibility = View.VISIBLE
        updateDetailVisibility()

        reportContainer.alpha = 0f
        reportContainer.translationY = dp(8).toFloat()
        reportContainer.animate().alpha(1f).translationY(0f).setDuration(180).start()

        val tail = structured.tailStrategy
        if (tail != null && tail.binding.deviation >= tail.binding.threshold) {
            reportContainer.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    private fun toggleDetail() {
        detailExpanded = !detailExpanded
        updateDetailVisibility()
    }

    private fun updateDetailVisibility() {
        detailToggle.text = if (detailExpanded) "▾ 收起完整计算明细" else "▸ 展开完整计算明细"
        reportView.visibility = if (detailExpanded) View.VISIBLE else View.GONE
    }

    private fun buildUnavailableReport(code: String, message: String): String {
        return buildString {
            appendLine("本次未执行异动测算")
            appendLine("代码: $code")
            appendLine()
            appendLine(message)
            appendLine()
            append("请检查网络连接；若提示交易日历覆盖不足，请更新应用版本。")
        }
    }

    private fun copyReport() {
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.report_title), reportView.text))
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
    }

    private enum class StatusTone { READY, WARN, OK, ERROR }

    private fun setCalculating(loading: Boolean) {
        calculateButton.isEnabled = !loading
        calculateButton.alpha = if (loading) 0.55f else 1f
        calculateButton.text = getString(if (loading) R.string.calculating_button else R.string.calculate)
        statusProgress.visibility = if (loading) View.VISIBLE else View.GONE
    }

    private fun setStatus(text: String, tone: StatusTone) {
        statusView.text = text
        statusView.setTextColor(
            color(if (tone == StatusTone.ERROR) R.color.yidong_danger else R.color.yidong_text_secondary),
        )
        statusDot.setTextColor(
            color(
                when (tone) {
                    StatusTone.READY -> R.color.yidong_accent_soft
                    StatusTone.WARN -> R.color.yidong_warn
                    StatusTone.OK -> R.color.yidong_safe
                    StatusTone.ERROR -> R.color.yidong_danger
                },
            ),
        )
    }

    private fun rememberCode(code: String) {
        recentCodes.remove(code)
        recentCodes.add(0, code)
        while (recentCodes.size > MAX_HISTORY) recentCodes.removeLast()
        preferences.edit().putString(HISTORY_KEY, recentCodes.joinToString(",")).apply()
        renderHistory()
    }

    private fun loadHistory() {
        recentCodes.clear()
        val encoded = preferences.getString(HISTORY_KEY, "").orEmpty()
        recentCodes.addAll(
            encoded.split(',')
                .map { it.trim() }
                .filter { normalizeCode(it) == it }
                .distinct()
                .take(MAX_HISTORY),
        )
    }

    private fun renderHistory() {
        historyRow.removeAllViews()
        if (recentCodes.isEmpty()) {
            val empty = TextView(this).apply {
                text = getString(R.string.no_history)
                setTextColor(color(R.color.yidong_text_muted))
                textSize = 12f
                gravity = Gravity.CENTER_VERTICAL
            }
            historyRow.addView(empty, LinearLayout.LayoutParams(-2, dp(36)))
            return
        }

        recentCodes.forEach { code ->
            val triggerBadge = loadTriggerBadge(code)
            val chip = Button(this).apply {
                text = if (triggerBadge != null) "$code  🚨已异动" else code
                textSize = 12f
                isAllCaps = false
                minHeight = 0
                minWidth = 0
                setTextColor(
                    color(
                        if (triggerBadge != null) R.color.yidong_danger
                        else R.color.yidong_text_secondary,
                    ),
                )
                setBackgroundResource(R.drawable.bg_chip)
                setPadding(dp(14), 0, dp(14), 0)
                setOnClickListener {
                    codeInput.setText(code)
                    codeInput.setSelection(code.length)
                    codeInput.requestFocus()
                }
                if (triggerBadge != null) {
                    contentDescription =
                        "$code ${triggerBadge.ruleLabels}于${triggerBadge.triggerDate}触发异动，" +
                            "标注至${triggerBadge.displayThroughDate}"
                }
            }
            historyRow.addView(chip, horizontalParams(end = 8, height = 32))
        }
    }

    private fun normalizeCode(raw: String): String? {
        val digits = raw.filter { it in '0'..'9' }
        return digits.takeIf { it.length == 6 }
    }

    private data class TriggerBadge(
        val triggerDate: String,
        val displayThroughDate: String,
        val ruleLabels: String,
    )

    private fun updateTriggerBadge(
        code: String,
        result: com.zhanglt2000.yidong.engine.YidongResult?,
    ) {
        val key = "$TRIGGER_BADGE_KEY_PREFIX$code"
        val triggers = result?.recentTriggers.orEmpty()
        if (triggers.isEmpty()) {
            preferences.edit().remove(key).apply()
        } else {
            val newest = triggers.minByOrNull { it.tradingDaysAgo }!!
            val through = triggers.mapNotNull { it.displayThroughDate }.maxOrNull()
                ?: newest.triggerDate
            val labels = triggers.joinToString("+") { it.ruleLabel }
            preferences.edit()
                .putString(key, "${newest.triggerDate}|$through|$labels")
                .apply()
        }
        renderHistory()
    }

    private fun loadTriggerBadge(code: String): TriggerBadge? {
        val key = "$TRIGGER_BADGE_KEY_PREFIX$code"
        val parts = preferences.getString(key, null)?.split('|', limit = 3) ?: return null
        if (parts.size != 3 || parts[0].length != 8 || parts[1].length != 8) {
            preferences.edit().remove(key).apply()
            return null
        }
        val shanghaiToday = LocalDate.now(ZoneId.of("Asia/Shanghai"))
            .format(DateTimeFormatter.BASIC_ISO_DATE)
        if (shanghaiToday > parts[1]) {
            preferences.edit().remove(key).apply()
            return null
        }
        return TriggerBadge(
            triggerDate = parts[0],
            displayThroughDate = parts[1],
            ruleLabels = parts[2],
        )
    }

    private fun color(resourceId: Int): Int = getColor(resourceId)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun verticalParams(
        bottom: Int = 0,
        height: Int = LinearLayout.LayoutParams.WRAP_CONTENT,
    ): LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, if (height == LinearLayout.LayoutParams.WRAP_CONTENT) height else dp(height)).apply {
        bottomMargin = dp(bottom)
    }

    private fun horizontalParams(
        start: Int = 0,
        end: Int = 0,
        width: Int = LinearLayout.LayoutParams.WRAP_CONTENT,
        height: Int = LinearLayout.LayoutParams.WRAP_CONTENT,
    ): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        if (width == LinearLayout.LayoutParams.WRAP_CONTENT) width else dp(width),
        if (height == LinearLayout.LayoutParams.WRAP_CONTENT) height else dp(height),
    ).apply {
        marginStart = dp(start)
        marginEnd = dp(end)
    }

    private companion object {
        const val PREFERENCES_NAME = "yidong_ui_preferences"
        const val HISTORY_KEY = "recent_codes"
        const val TRIGGER_BADGE_KEY_PREFIX = "recent_trigger_"
        const val MAX_HISTORY = 20
    }
}
