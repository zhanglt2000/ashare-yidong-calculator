package com.yidong.calc

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.yidong.calc.data.JavaNetHttpTransport
import com.yidong.calc.ui.AnalysisController
import com.yidong.calc.ui.AnalysisRequest
import com.yidong.calc.ui.AnalysisResult
import com.yidong.calc.ui.AppTheme
import com.yidong.calc.ui.FeatureGlyphView
import com.yidong.calc.ui.HistoryStockNames
import com.yidong.calc.ui.LocalAnalysisController
import com.yidong.calc.ui.MarketArtView
import com.yidong.calc.ui.ReportStyler
import com.yidong.calc.ui.StockMatch
import com.yidong.calc.ui.StockSearch
import com.yidong.calc.ui.StructuredReportView
import com.yidong.calc.ui.ThemeSwatchView
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : android.app.Activity() {

    private lateinit var inputBox: LinearLayout
    private lateinit var codeInput: AutoCompleteTextView
    private lateinit var clearInputButton: TextView
    private lateinit var calculateButton: Button
    private lateinit var autoRefreshButton: Button
    private lateinit var copyButton: Button
    private lateinit var statusDot: TextView
    private lateinit var statusView: TextView
    private lateinit var statusProgress: ProgressBar
    private lateinit var reportContainer: LinearLayout
    private lateinit var cardsContainer: LinearLayout
    private lateinit var detailCard: LinearLayout
    private lateinit var detailToggleRow: LinearLayout
    private lateinit var detailToggle: TextView
    private lateinit var detailDivider: View
    private lateinit var reportViewWrapper: LinearLayout
    private lateinit var reportView: TextView
    private var detailExpanded = false
    private var pendingDetailText: String? = null
    private var detailStyled = false
    private lateinit var historyBar: LinearLayout
    private lateinit var historyRow: LinearLayout
    private lateinit var historyScroll: HorizontalScrollView
    private lateinit var clearHistoryButton: Button
    private lateinit var emptyState: LinearLayout
    private lateinit var pageContent: LinearLayout
    private lateinit var reportHeader: LinearLayout
    private lateinit var searchResults: LinearLayout

    private val searchWorker = Executors.newSingleThreadExecutor()
    private val searchEpoch = AtomicInteger()
    private val searchCache = linkedMapOf<String, List<StockMatch>>()
    private var searchRunnable: Runnable? = null
    private var suppressSearch = false
    private var calculating = false
    private var refreshing = false
    private var active = false
    private var autoRefreshEnabled = false
    private var refreshRunnable: Runnable? = null
    private var currentResult: Pair<String, AnalysisResult>? = null
    private var currentTone = StatusTone.READY
    private var themePopup: PopupWindow? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val historyWorker: ExecutorService = Executors.newSingleThreadExecutor()
    private val preferences: SharedPreferences by lazy {
        getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    }

    private val analysisController: AnalysisController by lazy {
        LocalAnalysisController(applicationContext)
    }

    private val recentCodes = mutableListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppTheme.load(this)
        autoRefreshEnabled = preferences.getBoolean(AUTO_REFRESH_KEY, false)
        setContentView(buildContentView())
        applySystemTheme()
        loadHistory()
        renderHistory()
        // Pre-warm bundled trading calendar and system TLS truststore off the UI thread
        // so the user's first query pays zero cold-start initialization penalty.
        historyWorker.execute {
            runCatching { (analysisController as? LocalAnalysisController)?.warmupCalendar() }
            runCatching { javax.net.ssl.SSLContext.getDefault() }
        }
        fillMissingHistoryNames()
    }

    override fun onResume() {
        super.onResume()
        active = true
        scheduleAutoRefresh()
    }

    override fun onPause() {
        active = false
        cancelAutoRefresh()
        super.onPause()
    }

    override fun onDestroy() {
        cancelAutoRefresh()
        themePopup?.dismiss()
        worker.shutdownNow()
        historyWorker.shutdownNow()
        searchWorker.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun buildContentView(): View {
        val p = AppTheme.current
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            isFocusableInTouchMode = true
            clipChildren = false
            clipToPadding = false
            val side = maxOf(20, (resources.configuration.screenWidthDp - 520) / 2)
            setPadding(dp(side), dp(18), dp(side), dp(22))
        }
        pageContent = root

        // ---- Top Brand & Theme Pill Row ----
        val titleRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
        }
        titleRow.addView(
            MarketArtView(this, logo = true).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            horizontalParams(end = 10, width = 38, height = 38),
        )
        titleRow.addView(
            TextView(this).apply {
                text = getString(R.string.screen_title)
                setTextColor(p.text)
                textSize = 20.5f
                letterSpacing = 0.03f
                typeface = Typeface.DEFAULT_BOLD
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        titleRow.addView(buildThemeButton(), horizontalParams(start = 8, height = 38))
        root.addView(titleRow)

        val subtitleRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(18))
        }
        subtitleRow.addView(
            View(this).apply {
                background = GradientDrawable().apply {
                    setColor(p.accent)
                    cornerRadius = dp(2).toFloat()
                }
            },
            horizontalParams(end = 8, width = 14, height = 3),
        )
        subtitleRow.addView(
            TextView(this).apply {
                text = getString(R.string.screen_subtitle)
                textSize = 11.5f
                setTextColor(p.muted)
            },
        )
        root.addView(subtitleRow)

        // ---- Search & Calculate Dock ----
        val inputRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, 0, 0, dp(4))
        }
        inputBox = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(13), 0, dp(8), 0)
            background = inputBackground(false)
            elevation = dp(if (p.dark) 0 else 1).toFloat()
        }
        inputBox.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_search)
                imageTintList = ColorStateList.valueOf(p.muted)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            horizontalParams(end = 8, width = 18, height = 18),
        )
        codeInput = AutoCompleteTextView(this).apply {
            hint = getString(R.string.code_hint)
            setHintTextColor(p.muted)
            setTextColor(p.text)
            textSize = 15.5f
            background = null
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_DONE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            filters = arrayOf(InputFilter.LengthFilter(32))
            threshold = 100 // Suggestions are rendered in the themed list below.
            setPadding(0, 0, dp(4), 0)
            setOnFocusChangeListener { _, focused -> inputBox.background = inputBackground(focused) }
        }
        inputBox.addView(codeInput, LinearLayout.LayoutParams(0, dp(48), 1f))

        clearInputButton = TextView(this).apply {
            text = "×"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(p.secondary)
            background = GradientDrawable().apply {
                setColor(p.raised)
                shape = GradientDrawable.OVAL
            }
            visibility = View.GONE
            isFocusable = true
            isClickable = true
            contentDescription = getString(R.string.clear_input)
            setOnClickListener {
                codeInput.setText("")
                cancelSearch()
                codeInput.requestFocus()
            }
        }
        inputBox.addView(clearInputButton, horizontalParams(start = 4, width = 26, height = 26))
        inputRow.addView(inputBox, LinearLayout.LayoutParams(0, dp(50), 1f))

        calculateButton = Button(this).apply {
            text = getString(R.string.calculate)
            textSize = 14.5f
            setTextColor(p.onAccent)
            isAllCaps = false
            background = AppTheme.accentGradient(this@MainActivity, 16)
            elevation = dp(if (p.dark) 0 else 2).toFloat()
            stateListAnimator = null
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.05f
            minHeight = 0
            minWidth = 0
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { submitCalculation() }
        }
        inputRow.addView(calculateButton, horizontalParams(start = 8, width = 76, height = 50))
        root.addView(inputRow, verticalParams(bottom = 10))

        // ---- Live Search Results ----
        searchResults = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = AppTheme.shape(this@MainActivity, radius = 20)
            elevation = dp(if (p.dark) 0 else 4).toFloat()
        }
        root.addView(searchResults, verticalParams(bottom = 10))

        codeInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                clearInputButton.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                if (suppressSearch) return
                cancelSearch()
                if (!s.isNullOrBlank()) {
                    searchRunnable = Runnable { searchStocks(false) }
                    mainHandler.postDelayed(searchRunnable!!, 160)
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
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

        // ---- History Strip ----
        historyBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        historyScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(14))
        }
        historyRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        historyScroll.addView(
            historyRow,
            FrameLayout.LayoutParams(-2, dp(36)),
        )
        historyBar.addView(historyScroll, LinearLayout.LayoutParams(0, dp(36), 1f))
        clearHistoryButton = Button(this).apply {
            text = getString(R.string.clear_history)
            textSize = 11.5f
            isAllCaps = false
            minHeight = 0
            minWidth = 0
            stateListAnimator = null
            setPadding(dp(11), 0, dp(11), 0)
            visibility = View.GONE
            setOnClickListener {
                recentCodes.clear()
                preferences.edit().remove(HISTORY_KEY).apply()
                renderHistory()
            }
        }
        historyBar.addView(clearHistoryButton, horizontalParams(start = 6, height = 30))
        root.addView(historyBar, verticalParams(bottom = 8, height = 36))

        // ---- Status Indicator ----
        val statusRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = TextView(this).apply {
            text = "●"
            textSize = 8.5f
            setTextColor(p.accent)
        }
        statusRow.addView(statusDot)
        statusView = TextView(this).apply {
            text = getString(R.string.ready_status)
            setTextColor(p.secondary)
            textSize = 11.5f
        }
        statusRow.addView(
            statusView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            },
        )
        statusProgress = ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
            visibility = View.GONE
            indeterminateTintList = ColorStateList.valueOf(p.warn)
        }
        statusRow.addView(statusProgress, LinearLayout.LayoutParams(dp(18), dp(18)))
        root.addView(statusRow, verticalParams(bottom = 10))

        // ---- Report Header ----
        reportHeader = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        reportHeader.addView(
            TextView(this).apply {
                text = getString(R.string.report_title)
                setTextColor(p.text)
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        autoRefreshButton = Button(this).apply {
            textSize = 11.5f
            isAllCaps = false
            minHeight = 0
            minWidth = 0
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(11), 0, dp(11), 0)
            stateListAnimator = null
            setOnClickListener { toggleAutoRefresh() }
        }
        styleAutoRefreshButton()
        reportHeader.addView(autoRefreshButton, horizontalParams(start = 8, height = 34))
        copyButton = Button(this).apply {
            text = getString(R.string.copy_report)
            textSize = 12f
            isAllCaps = false
            minHeight = 0
            minWidth = 0
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(12), 0, dp(12), 0)
            setTextColor(p.accent)
            background = AppTheme.tint(this@MainActivity, 999, if (p.dark) 0x26 else 0x16)
            stateListAnimator = null
            isEnabled = false
            alpha = 0.5f
            setOnClickListener { copyReport() }
        }
        reportHeader.addView(copyButton, horizontalParams(start = 8, height = 34))
        root.addView(reportHeader, verticalParams(bottom = 8))

        // ---- Report / Cover Container ----
        reportContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(12), 0, dp(12))
        }

        emptyState = buildCoverView()
        reportContainer.addView(emptyState)

        cardsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            clipChildren = false
            clipToPadding = false
        }
        reportContainer.addView(cardsContainer)

        detailCard = buildDetailCard()
        reportContainer.addView(detailCard)

        root.addView(reportContainer, LinearLayout.LayoutParams(-1, -2, 1f))

        val pageScroll = ScrollView(this).apply {
            isFillViewport = true
            isScrollbarFadingEnabled = true
            isVerticalScrollBarEnabled = false
            background = pageBackground()
        }
        pageScroll.addView(
            root,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        return pageScroll
    }

    private fun buildThemeButton(): View {
        val p = AppTheme.current
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            setPadding(dp(11), 0, dp(11), 0)
            background = AppTheme.shape(this@MainActivity, radius = 999)
            elevation = dp(if (p.dark) 0 else 1).toFloat()
            contentDescription = "${getString(R.string.choose_theme)}：${p.name}"
            addView(
                ThemeSwatchView(this@MainActivity, p),
                horizontalParams(end = 6, width = 16, height = 16),
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = p.name
                    textSize = 11.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(p.text)
                    setSingleLine(true)
                },
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = " ▾"
                    textSize = 10f
                    setTextColor(p.muted)
                },
            )
            setOnClickListener { showThemes(it) }
        }
    }

    private fun buildCoverView(): LinearLayout {
        val p = AppTheme.current
        val compactCover = resources.configuration.screenHeightDp < 700
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            setPadding(0, dp(if (compactCover) 6 else 14), 0, 0)

            addView(
                MarketArtView(this@MainActivity).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                LinearLayout.LayoutParams(
                    dp(if (compactCover) 220 else 268),
                    dp(if (compactCover) 122 else 149),
                ),
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = getString(R.string.empty_title)
                    textSize = 20.5f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setTextColor(p.text)
                    setPadding(0, dp(if (compactCover) 14 else 18), 0, dp(6))
                },
            )
            addView(
                TextView(this@MainActivity).apply {
                    text = getString(R.string.empty_subtitle)
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setTextColor(p.muted)
                },
            )
            addView(
                buildCoverFeatures(),
                LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = dp(if (compactCover) 16 else 22)
                    bottomMargin = dp(if (compactCover) 14 else 18)
                },
            )
            addView(buildQuickTryRow())
        }
    }

    private fun buildCoverFeatures(): View {
        val p = AppTheme.current
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = AppTheme.shape(this@MainActivity, radius = 22)
            elevation = dp(if (p.dark) 0 else 1).toFloat()
            setPadding(dp(16), dp(2), dp(16), dp(2))

            val titles = resources.getStringArray(R.array.cover_features)
            val descriptions = resources.getStringArray(R.array.cover_descriptions)
            titles.forEachIndexed { index, title ->
                if (index > 0) {
                    addView(
                        View(this@MainActivity).apply {
                            setBackgroundColor(AppTheme.alpha(p.border, 0x65))
                        },
                        LinearLayout.LayoutParams(-1, dp(1)).apply { marginStart = dp(48) },
                    )
                }
                val row = LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(12), 0, dp(12))
                }
                row.addView(
                    FeatureGlyphView(this@MainActivity, index),
                    horizontalParams(end = 14, width = 34, height = 34),
                )
                row.addView(
                    LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(
                            TextView(this@MainActivity).apply {
                                text = title
                                textSize = 13.5f
                                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                                setTextColor(p.text)
                            },
                        )
                        addView(
                            TextView(this@MainActivity).apply {
                                text = descriptions[index]
                                textSize = 11f
                                setTextColor(p.muted)
                                setPadding(0, dp(2), 0, 0)
                            },
                        )
                    },
                    LinearLayout.LayoutParams(0, -2, 1f),
                )
                addView(row)
            }
        }
    }

    private fun buildQuickTryRow(): View {
        val p = AppTheme.current
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER
        }
        row.addView(
            TextView(this).apply {
                text = getString(R.string.empty_caption)
                textSize = 11f
                setTextColor(p.muted)
                setPadding(0, 0, dp(8), 0)
            },
        )
        val samples = listOf(
            "常山北明" to false,
            "csbm" to false,
            "002242" to true,
        )
        samples.forEachIndexed { idx, (label, autoCalc) ->
            row.addView(
                TextView(this).apply {
                    text = label
                    textSize = 11.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    fontFeatureSettings = "tnum"
                    setTextColor(p.accent)
                    setPadding(dp(12), dp(5), dp(12), dp(5))
                    background = GradientDrawable().apply {
                        setColor(AppTheme.alpha(p.accent, if (p.dark) 0x20 else 0x11))
                        cornerRadius = dp(999).toFloat()
                    }
                    isFocusable = true
                    isClickable = true
                    setOnClickListener {
                        suppressSearch = true
                        codeInput.setText(label)
                        codeInput.setSelection(label.length)
                        suppressSearch = false
                        clearInputButton.visibility = View.VISIBLE
                        if (autoCalc) {
                            submitCalculation()
                        } else {
                            codeInput.requestFocus()
                            searchStocks(false)
                        }
                    }
                },
                LinearLayout.LayoutParams(-2, -2).apply {
                    if (idx < samples.lastIndex) marginEnd = dp(6)
                },
            )
        }
        return row
    }

    private fun buildDetailCard(): LinearLayout {
        val p = AppTheme.current
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(16), dp(12), dp(16), dp(14))
            background = AppTheme.shape(this@MainActivity, radius = 20)
            elevation = dp(if (p.dark) 0 else 1).toFloat()
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
        }
        detailToggleRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(34)
            isFocusable = true
            isClickable = true
            setOnClickListener { toggleDetail() }
        }
        detailToggle = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(p.accent)
        }
        detailToggleRow.addView(detailToggle, LinearLayout.LayoutParams(0, -2, 1f))
        detailToggleRow.addView(
            TextView(this).apply {
                text = getString(R.string.detail_hint)
                textSize = 11f
                setTextColor(p.muted)
            },
        )
        card.addView(detailToggleRow)

        detailDivider = View(this).apply {
            setBackgroundColor(AppTheme.alpha(p.border, 0x65))
            visibility = View.GONE
        }
        card.addView(
            detailDivider,
            LinearLayout.LayoutParams(-1, dp(1)).apply {
                topMargin = dp(10)
                bottomMargin = dp(12)
            },
        )

        reportViewWrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                setColor(AppTheme.blend(p.surface, p.raised, 0.78f))
                cornerRadius = dp(14).toFloat()
            }
        }
        reportView = TextView(this).apply {
            setTextColor(p.text)
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.38f)
            setTextIsSelectable(true)
            isFocusable = true
            isFocusableInTouchMode = true
            movementMethod = android.text.method.ScrollingMovementMethod.getInstance()
        }
        reportViewWrapper.addView(reportView)
        card.addView(reportViewWrapper)
        return card
    }

    private fun applySystemTheme() {
        val bg = AppTheme.current.bg
        val lightBars = !AppTheme.dark
        window.statusBarColor = bg
        window.navigationBarColor = bg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.decorView.windowInsetsController?.setSystemBarsAppearance(
                if (lightBars) mask else 0,
                mask,
            )
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (lightBars) {
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            } else {
                0
            }
        }
    }

    private fun showThemes(anchor: View) {
        themePopup?.dismiss()
        val p = AppTheme.current
        val panelWidth = minOf(304, resources.configuration.screenWidthDp - 36)
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = AppTheme.shape(this@MainActivity, radius = 22)
        }

        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            TextView(this).apply {
                text = getString(R.string.theme_panel_title)
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(p.text)
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        header.addView(
            TextView(this).apply {
                text = p.name
                textSize = 11f
                setTextColor(p.accent)
                setPadding(dp(8), dp(3), dp(8), dp(3))
                background = AppTheme.tint(this@MainActivity, 999, if (p.dark) 0x28 else 0x16)
            },
        )
        outer.addView(header, verticalParams(bottom = 12))

        val listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val popup = PopupWindow(outer, dp(panelWidth), -2, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(14).toFloat()
            isOutsideTouchable = true
        }

        fun addGroup(title: String, items: List<AppTheme.Palette>, bottomPad: Int) {
            listContainer.addView(
                TextView(this).apply {
                    text = title
                    textSize = 11f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(p.muted)
                },
                verticalParams(bottom = 6),
            )
            val rows = items.chunked(2)
            rows.forEachIndexed { rowIndex, pair ->
                val row = LinearLayout(this)
                pair.forEachIndexed { column, palette ->
                    val selected = palette.id == p.id
                    val tile = LinearLayout(this).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = dp(44)
                        setPadding(dp(9), dp(8), dp(9), dp(8))
                        background = GradientDrawable().apply {
                            setColor(if (selected) AppTheme.alpha(p.accent, if (p.dark) 0x24 else 0x14) else p.bg)
                            cornerRadius = dp(13).toFloat()
                            setStroke(
                                dp(if (selected) 2 else 1),
                                if (selected) p.accent else AppTheme.alpha(p.border, 0xCC),
                            )
                        }
                        isFocusable = true
                        isSelected = selected
                        contentDescription = palette.name + if (selected) getString(R.string.theme_selected) else ""
                    }
                    tile.addView(
                        ThemeSwatchView(this, palette),
                        horizontalParams(end = 8, width = 22, height = 18),
                    )
                    tile.addView(
                        TextView(this).apply {
                            text = palette.name
                            textSize = 12f
                            typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                            setTextColor(if (selected) p.accent else p.text)
                            setSingleLine(true)
                        },
                        LinearLayout.LayoutParams(0, -2, 1f),
                    )
                    tile.setOnClickListener {
                        popup.dismiss()
                        if (!selected) {
                            AppTheme.select(this, palette.id)
                            rebuildTheme()
                        }
                    }
                    row.addView(
                        tile,
                        LinearLayout.LayoutParams(0, -2, 1f).apply {
                            if (column == 0) marginEnd = dp(8)
                        },
                    )
                }
                if (pair.size == 1) {
                    row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
                }
                val isLastRow = rowIndex == rows.lastIndex
                listContainer.addView(row, verticalParams(bottom = if (isLastRow) bottomPad else 8))
            }
        }

        addGroup(getString(R.string.theme_group_light), AppTheme.palettes.filter { !it.dark }, bottomPad = 12)
        addGroup(getString(R.string.theme_group_dark), AppTheme.palettes.filter { it.dark }, bottomPad = 0)

        val scroller = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(listContainer)
        }
        val maxListHeight = dp(maxOf(240, resources.configuration.screenHeightDp - 140))
        outer.addView(scroller, LinearLayout.LayoutParams(-1, -2).apply {
            if (resources.configuration.screenHeightDp < 520) height = maxListHeight
        })

        themePopup = popup
        popup.setOnDismissListener { themePopup = null }
        popup.showAsDropDown(anchor, 0, dp(8), Gravity.END)
    }

    private fun rebuildTheme() {
        val input = codeInput.text.toString()
        val status = statusView.text.toString()
        val tone = currentTone
        val loading = calculating
        val oldReport = pendingDetailText ?: reportView.text.toString()
        val hadCover = emptyState.visibility == View.VISIBLE
        val expanded = detailExpanded
        val oldScroll = pageContent.parent as ScrollView
        val scrollY = oldScroll.scrollY
        cancelSearch()
        applySystemTheme()
        setContentView(buildContentView())
        suppressSearch = true
        codeInput.setText(input)
        codeInput.setSelection(input.length)
        suppressSearch = false
        clearInputButton.visibility = if (input.isEmpty()) View.GONE else View.VISIBLE
        renderHistory()
        if (!hadCover) {
            emptyState.visibility = View.GONE
            reportHeader.visibility = View.VISIBLE
            reportContainer.gravity = Gravity.TOP
            (reportContainer.layoutParams as LinearLayout.LayoutParams).weight = 0f
            if (loading) {
                showPlainReport(oldReport)
            } else {
                currentResult?.let { (code, result) -> renderResult(code, result) }
            }
            detailExpanded = expanded
            if (detailToggleRow.visibility == View.VISIBLE) updateDetailVisibility()
        }
        setCalculating(loading)
        setStatus(status, tone)
        (pageContent.parent as ScrollView).post { (pageContent.parent as ScrollView).scrollTo(0, scrollY) }
    }

    private fun cancelSearch() {
        searchEpoch.incrementAndGet()
        searchRunnable?.let { mainHandler.removeCallbacks(it) }
        searchResults.visibility = View.GONE
    }

    private fun searchMessage(message: String) {
        searchResults.removeAllViews()
        searchResults.visibility = View.VISIBLE
        searchResults.addView(
            TextView(this).apply {
                text = message
                textSize = 12f
                setTextColor(AppTheme.current.muted)
                setPadding(dp(10), dp(10), dp(10), dp(10))
            },
        )
    }

    private fun searchStocks(submit: Boolean) {
        searchRunnable?.let { mainHandler.removeCallbacks(it) }
        val query = StockSearch.key(codeInput.text.toString())
        val epoch = searchEpoch.incrementAndGet()
        if (query.isEmpty()) {
            cancelSearch()
            return
        }
        searchCache[query]?.let { showSearch(query, it, submit); return }
        searchMessage(getString(R.string.search_loading))
        searchWorker.execute {
            if (searchEpoch.get() != epoch) return@execute
            val result = runCatching { StockSearch.fetch(query) }
            mainHandler.post {
                if (isFinishing || isDestroyed || searchEpoch.get() != epoch ||
                    StockSearch.key(codeInput.text.toString()) != query
                ) return@post
                result.fold(
                    onSuccess = { items ->
                        searchCache[query] = items
                        if (searchCache.size > 40) searchCache.remove(searchCache.keys.first())
                        showSearch(query, items, submit)
                    },
                    onFailure = { searchMessage(getString(R.string.search_failed)) },
                )
            }
        }
    }

    private fun showSearch(query: String, items: List<StockMatch>, submit: Boolean) {
        if (submit) StockSearch.exact(query, items)?.let { chooseStock(it); return }
        if (items.isEmpty()) {
            searchMessage(getString(R.string.search_empty))
            return
        }
        val p = AppTheme.current
        searchResults.removeAllViews()
        searchResults.visibility = View.VISIBLE
        items.forEachIndexed { idx, item ->
            if (idx > 0) {
                searchResults.addView(
                    View(this).apply { setBackgroundColor(AppTheme.alpha(p.border, 0x55)) },
                    LinearLayout.LayoutParams(-1, dp(1)).apply {
                        marginStart = dp(10)
                        marginEnd = dp(10)
                    },
                )
            }
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(44)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                isFocusable = true
                contentDescription = getString(R.string.search_match, item.name, item.code, item.market, item.initials)
                tooltipText = contentDescription
                setOnClickListener { chooseStock(item) }
            }
            row.addView(
                TextView(this).apply {
                    text = item.name
                    textSize = 13.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(p.text)
                },
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) },
            )
            row.addView(
                TextView(this).apply {
                    text = item.code
                    textSize = 12f
                    typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                    fontFeatureSettings = "tnum"
                    setSingleLine(true)
                    setTextColor(p.secondary)
                },
                horizontalParams(end = 6),
            )
            row.addView(
                TextView(this).apply {
                    text = item.market
                    textSize = 10f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(p.accent)
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                    background = AppTheme.tint(this@MainActivity, 999, if (p.dark) 0x22 else 0x12)
                },
            )
            searchResults.addView(row)
        }
    }

    private fun chooseStock(item: StockMatch) {
        cancelSearch()
        suppressSearch = true
        codeInput.setText(item.code)
        codeInput.setSelection(item.code.length)
        suppressSearch = false
        clearInputButton.visibility = View.VISIBLE
        preferences.edit().putString("$NAME_KEY_PREFIX${item.code}", item.name).apply()
        submitCalculation()
    }

    private fun submitCalculation() {
        if (calculating) return
        val raw = codeInput.text?.toString().orEmpty()
        val code = normalizeCode(raw)
        if (code == null) {
            if (raw.isNotBlank()) searchStocks(true)
            else {
                setStatus(getString(R.string.invalid_code), StatusTone.ERROR)
                codeInput.requestFocus()
            }
            return
        }
        cancelSearch()
        cancelAutoRefresh()
        rememberCode(code)
        emptyState.visibility = View.GONE
        pageContent.gravity = Gravity.TOP
        reportHeader.visibility = View.VISIBLE
        reportContainer.gravity = Gravity.TOP
        (reportContainer.layoutParams as LinearLayout.LayoutParams).weight = 0f
        setCalculating(true)
        copyButton.isEnabled = false
        copyButton.alpha = 0.5f
        detailExpanded = false
        cardsContainer.visibility = View.GONE
        setStatus(getString(R.string.calculating_status, code), StatusTone.WARN)
        showPlainReport(getString(R.string.calculating_report, code))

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

    private fun showPlainReport(styledText: CharSequence) {
        pendingDetailText = null
        detailStyled = true
        detailCard.visibility = View.VISIBLE
        detailToggleRow.visibility = View.GONE
        detailDivider.visibility = View.GONE
        reportViewWrapper.visibility = View.VISIBLE
        reportView.visibility = View.VISIBLE
        reportView.text = styledText
    }

    private fun renderResult(code: String, result: AnalysisResult) {
        currentResult = code to result
        setCalculating(false)
        when (result) {
            is AnalysisResult.Report -> {
                pendingDetailText = result.text
                detailStyled = false
                copyButton.isEnabled = result.text.isNotBlank()
                copyButton.alpha = if (result.text.isNotBlank()) 1f else 0.5f
                var historyChanged = false
                HistoryStockNames.usableName(code, result.structured?.stockName)?.let { name ->
                    val nameKey = "$NAME_KEY_PREFIX$code"
                    if (preferences.getString(nameKey, null) != name) {
                        preferences.edit().putString(nameKey, name).apply()
                        historyChanged = true
                    }
                }
                if (updateTriggerBadge(code, result.structured) || historyChanged) {
                    renderHistory()
                }
                renderStructured(result)
                setStatus(
                    getString(R.string.completed_status, result.dataStatus),
                    StatusTone.OK,
                )
                scheduleAutoRefresh()
            }

            is AnalysisResult.Unavailable -> {
                cardsContainer.visibility = View.GONE
                showPlainReport(ReportStyler.style(this, buildUnavailableReport(code, result.message)))
                copyButton.isEnabled = true
                copyButton.alpha = 1f
                setStatus(getString(R.string.engine_unavailable_status), StatusTone.WARN)
            }

            is AnalysisResult.Failure -> {
                cardsContainer.visibility = View.GONE
                showPlainReport(ReportStyler.style(this, getString(R.string.failure_report, result.message)))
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
            showPlainReport(ReportStyler.style(this, result.text))
            return
        }

        cardsContainer.removeAllViews()
        cardsContainer.addView(StructuredReportView.build(this, structured, result.intraday))
        cardsContainer.visibility = View.VISIBLE
        detailCard.visibility = View.VISIBLE
        detailToggleRow.visibility = View.VISIBLE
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
        val vis = if (detailExpanded) View.VISIBLE else View.GONE
        detailDivider.visibility = vis
        reportViewWrapper.visibility = vis
        reportView.visibility = vis
        if (detailExpanded && !detailStyled) {
            pendingDetailText?.let { raw ->
                reportView.text = ReportStyler.style(this, raw)
                detailStyled = true
            }
        }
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

    private fun toggleAutoRefresh() {
        autoRefreshEnabled = !autoRefreshEnabled
        preferences.edit().putBoolean(AUTO_REFRESH_KEY, autoRefreshEnabled).apply()
        styleAutoRefreshButton()
        if (autoRefreshEnabled) {
            scheduleAutoRefresh()
        } else {
            cancelAutoRefresh()
        }
    }

    private fun styleAutoRefreshButton() {
        if (!::autoRefreshButton.isInitialized) return
        val p = AppTheme.current
        autoRefreshButton.text = getString(
            if (autoRefreshEnabled) R.string.auto_refresh_on else R.string.auto_refresh_off,
        )
        autoRefreshButton.setTextColor(if (autoRefreshEnabled) p.accent else p.muted)
        autoRefreshButton.background = if (autoRefreshEnabled) {
            GradientDrawable().apply {
                setColor(AppTheme.alpha(p.accent, if (p.dark) 0x26 else 0x16))
                cornerRadius = dp(999).toFloat()
            }
        } else {
            GradientDrawable().apply {
                setColor(p.surface)
                setStroke(dp(1), AppTheme.alpha(p.border, 0x68))
                cornerRadius = dp(999).toFloat()
            }
        }
    }

    private fun cancelAutoRefresh() {
        refreshRunnable?.let { mainHandler.removeCallbacks(it) }
        refreshRunnable = null
    }

    private fun scheduleAutoRefresh() {
        cancelAutoRefresh()
        val current = currentResult
        if (!autoRefreshEnabled || !active || calculating || refreshing) return
        if (current == null || current.second !is AnalysisResult.Report) return
        val code = current.first
        val runnable = Runnable { performSilentRefresh(code) }
        refreshRunnable = runnable
        mainHandler.postDelayed(runnable, AUTO_REFRESH_INTERVAL_MS)
    }

    private fun performSilentRefresh(code: String) {
        if (!autoRefreshEnabled || !active || calculating || refreshing) return
        if (currentResult?.first != code || currentResult?.second !is AnalysisResult.Report) return
        refreshing = true
        val request = AnalysisRequest(
            normalizedCode = code,
            requestedAtEpochMillis = System.currentTimeMillis(),
        )
        worker.execute {
            val result = try {
                val controller = analysisController
                if (controller is LocalAnalysisController) controller.refresh(request)
                else controller.calculate(request)
            } catch (_: Throwable) {
                null
            }
            mainHandler.post {
                refreshing = false
                if (isFinishing || isDestroyed) return@post
                if (currentResult?.first == code && result is AnalysisResult.Report) {
                    applySilentRefresh(code, result)
                }
                scheduleAutoRefresh()
            }
        }
    }

    private fun applySilentRefresh(code: String, result: AnalysisResult.Report) {
        currentResult = code to result
        pendingDetailText = result.text
        detailStyled = false
        if (detailExpanded) {
            reportView.text = ReportStyler.style(this, result.text)
            detailStyled = true
        }
        copyButton.isEnabled = result.text.isNotBlank()
        copyButton.alpha = if (result.text.isNotBlank()) 1f else 0.5f
        if (updateTriggerBadge(code, result.structured)) {
            renderHistory()
        }
        val structured = result.structured?.takeIf { it.error == null }
        if (structured != null) {
            cardsContainer.removeAllViews()
            cardsContainer.addView(StructuredReportView.build(this, structured, result.intraday))
            cardsContainer.visibility = View.VISIBLE
        }
        val timeText = LocalTime.now(SHANGHAI_ZONE).format(TIME_FORMATTER)
        setStatus("实时已更新 ($timeText) · ${result.dataStatus}", StatusTone.OK)
    }

    private fun copyReport() {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val textToCopy = (currentResult?.second as? AnalysisResult.Report)?.text ?: reportView.text
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.report_title), textToCopy))
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
    }

    private enum class StatusTone { READY, WARN, OK, ERROR }

    private fun setCalculating(loading: Boolean) {
        calculating = loading
        calculateButton.isEnabled = !loading
        calculateButton.alpha = if (loading) 0.55f else 1f
        calculateButton.text = getString(if (loading) R.string.calculating_button else R.string.calculate)
        statusProgress.visibility = if (loading) View.VISIBLE else View.GONE
    }

    private fun setStatus(text: String, tone: StatusTone) {
        val p = AppTheme.current
        currentTone = tone
        statusView.text = text
        statusView.setTextColor(if (tone == StatusTone.ERROR) p.danger else p.secondary)
        statusDot.setTextColor(
            when (tone) {
                StatusTone.READY -> p.accent
                StatusTone.WARN -> p.warn
                StatusTone.OK -> p.safe
                StatusTone.ERROR -> p.danger
            },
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
        val p = AppTheme.current
        historyRow.removeAllViews()
        historyBar.visibility = if (recentCodes.isEmpty()) View.GONE else View.VISIBLE
        if (recentCodes.isEmpty()) {
            clearHistoryButton.visibility = View.GONE
            val empty = TextView(this).apply {
                text = getString(R.string.no_history)
                setTextColor(p.muted)
                textSize = 12f
                gravity = Gravity.CENTER_VERTICAL
            }
            historyRow.addView(empty, LinearLayout.LayoutParams(-2, dp(36)))
            return
        }

        val shanghaiToday = LocalDate.now(SHANGHAI_ZONE).format(DateTimeFormatter.BASIC_ISO_DATE)
        recentCodes.forEach { code ->
            val triggerBadge = loadTriggerBadge(code, shanghaiToday)
            val name = preferences.getString("$NAME_KEY_PREFIX$code", null)
            val label = if (name.isNullOrBlank()) code else "$name $code"
            val chip = Button(this).apply {
                val fullLabel = if (triggerBadge != null) "● $label · 已异动" else label
                text = SpannableString(fullLabel).apply {
                    val start = fullLabel.indexOf(code)
                    setSpan(TypefaceSpan("sans-serif"), start, start + code.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(ForegroundColorSpan(p.muted), start, start + code.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                fontFeatureSettings = "tnum"
                setSingleLine(true)
                textSize = 12f
                isAllCaps = false
                minHeight = 0
                minWidth = 0
                setTextColor(if (triggerBadge != null) p.danger else p.secondary)
                background = if (triggerBadge != null) GradientDrawable().apply {
                    setColor(AppTheme.alpha(p.danger, if (p.dark) 0x1E else 0x10))
                    cornerRadius = dp(999).toFloat()
                } else AppTheme.shape(this@MainActivity, R.color.yidong_surface, 999)
                stateListAnimator = null
                setPadding(dp(13), 0, dp(13), 0)
                setOnClickListener {
                    suppressSearch = true
                    codeInput.setText(code)
                    codeInput.setSelection(code.length)
                    suppressSearch = false
                    clearInputButton.visibility = View.VISIBLE
                    codeInput.requestFocus()
                }
                if (triggerBadge != null) {
                    contentDescription =
                        "$label ${triggerBadge.ruleLabels}于${triggerBadge.triggerDate}触发异动，" +
                            "标注至${triggerBadge.displayThroughDate}"
                }
            }
            historyRow.addView(chip, horizontalParams(end = 8, height = 32))
        }

        if (recentCodes.size >= 2) {
            clearHistoryButton.visibility = View.VISIBLE
            clearHistoryButton.setTextColor(p.muted)
            clearHistoryButton.background = GradientDrawable().apply {
                setColor(AppTheme.alpha(p.raised, 0x88))
                cornerRadius = dp(999).toFloat()
            }
        } else {
            clearHistoryButton.visibility = View.GONE
        }
    }

    private fun fillMissingHistoryNames() {
        val missing = recentCodes.filter { preferences.getString("$NAME_KEY_PREFIX$it", null).isNullOrBlank() }
        if (missing.isEmpty()) return
        historyWorker.execute {
            val names = try {
                HistoryStockNames.fetch(missing, JavaNetHttpTransport.shared)
            } catch (_: Exception) {
                emptyMap()
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                val editor = preferences.edit()
                names.forEach { (code, name) ->
                    if (preferences.getString("$NAME_KEY_PREFIX$code", null).isNullOrBlank()) {
                        editor.putString("$NAME_KEY_PREFIX$code", name)
                    }
                }
                editor.apply()
                renderHistory()
            }
        }
    }

    private fun normalizeCode(raw: String): String? = StockSearch.directCode(raw)

    private data class TriggerBadge(
        val triggerDate: String,
        val displayThroughDate: String,
        val ruleLabels: String,
    )

    private fun updateTriggerBadge(
        code: String,
        result: com.yidong.calc.engine.YidongResult?,
    ): Boolean {
        val key = "$TRIGGER_BADGE_KEY_PREFIX$code"
        val triggers = result?.recentTriggers.orEmpty()
        val previous = preferences.getString(key, null)
        if (triggers.isEmpty()) {
            if (previous == null) return false
            preferences.edit().remove(key).apply()
            return true
        }
        val newest = triggers.minByOrNull { it.tradingDaysAgo }!!
        val through = triggers.mapNotNull { it.displayThroughDate }.maxOrNull()
            ?: newest.triggerDate
        val labels = triggers.joinToString("+") { it.ruleLabel }
        val encoded = "${newest.triggerDate}|$through|$labels"
        if (previous == encoded) return false
        preferences.edit().putString(key, encoded).apply()
        return true
    }

    private fun loadTriggerBadge(code: String, shanghaiToday: String): TriggerBadge? {
        val key = "$TRIGGER_BADGE_KEY_PREFIX$code"
        val parts = preferences.getString(key, null)?.split('|', limit = 3) ?: return null
        if (parts.size != 3 || parts[0].length != 8 || parts[1].length != 8) {
            preferences.edit().remove(key).apply()
            return null
        }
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

    /** Background tone with a subtle top-right accent glow. */
    private fun pageBackground(): android.graphics.drawable.LayerDrawable {
        val p = AppTheme.current
        return android.graphics.drawable.LayerDrawable(
            arrayOf(
                ColorDrawable(p.bg),
                GradientDrawable().apply {
                    gradientType = GradientDrawable.RADIAL_GRADIENT
                    gradientRadius = resources.displayMetrics.widthPixels * 0.95f
                    setGradientCenter(1f, 0f)
                    colors = intArrayOf(
                        AppTheme.alpha(p.accent, if (p.dark) 0x24 else 0x12),
                        Color.TRANSPARENT,
                    )
                },
            ),
        )
    }

    private fun inputBackground(focused: Boolean): GradientDrawable {
        val p = AppTheme.current
        return GradientDrawable().apply {
            setColor(p.surface)
            cornerRadius = dp(16).toFloat()
            if (focused) {
                setStroke(dp(1), AppTheme.alpha(p.accent, 0x85))
            } else {
                setStroke(dp(1), if (p.dark) AppTheme.alpha(p.border, 0x80) else AppTheme.alpha(p.border, 0x60))
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun verticalParams(
        bottom: Int = 0,
        height: Int = LinearLayout.LayoutParams.WRAP_CONTENT,
    ): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        -1,
        if (height == LinearLayout.LayoutParams.WRAP_CONTENT) height else dp(height),
    ).apply {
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
        val SHANGHAI_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")
        val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        const val PREFERENCES_NAME = "yidong_ui_preferences"
        const val HISTORY_KEY = "recent_codes"
        const val NAME_KEY_PREFIX = "recent_name_"
        const val TRIGGER_BADGE_KEY_PREFIX = "recent_trigger_"
        const val AUTO_REFRESH_KEY = "auto_refresh_15s"
        const val AUTO_REFRESH_INTERVAL_MS = 15_000L
        const val MAX_HISTORY = 20
    }
}
