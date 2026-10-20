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
import android.text.Editable
import android.text.TextWatcher
import android.widget.PopupWindow
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import com.zhanglt2000.yidong.ui.AppTheme
import com.zhanglt2000.yidong.ui.MarketArtView
import com.zhanglt2000.yidong.ui.StockSearch
import com.zhanglt2000.yidong.ui.StockMatch
import java.util.concurrent.atomic.AtomicInteger
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.zhanglt2000.yidong.ui.AnalysisController
import com.zhanglt2000.yidong.ui.AnalysisRequest
import com.zhanglt2000.yidong.ui.AnalysisResult
import com.zhanglt2000.yidong.ui.LocalAnalysisController
import com.zhanglt2000.yidong.ui.HistoryStockNames
import com.zhanglt2000.yidong.data.JavaNetHttpTransport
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
    private lateinit var historyScroll: HorizontalScrollView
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
        applySystemTheme()
        setContentView(buildContentView())
        loadHistory()
        renderHistory()
        fillMissingHistoryNames()
    }

    override fun onDestroy() {
        themePopup?.dismiss()
        worker.shutdownNow()
        historyWorker.shutdownNow()
        searchWorker.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun buildContentView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            isFocusableInTouchMode = true
            clipChildren = false
            clipToPadding = false
            val side = maxOf(20, (resources.configuration.screenWidthDp - 520) / 2)
            setPadding(dp(side), dp(20), dp(side), dp(20))
        }
        pageContent = root

        val titleRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(MarketArtView(this, logo = true).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, horizontalParams(end = 10, width = 38, height = 38))
        val titleBlock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(this).apply {
            text = getString(R.string.screen_title)
            setTextColor(color(R.color.yidong_text_primary))
            textSize = 21f
            letterSpacing = 0.04f
            typeface = Typeface.DEFAULT_BOLD
        }
        titleBlock.addView(title)
        titleRow.addView(titleBlock, LinearLayout.LayoutParams(0, -2, 1f))
        titleRow.addView(Button(this).apply {
            text = getString(R.string.choose_theme)
            textSize = 12f
            isAllCaps = false
            minWidth = 0; minHeight = 0
            setPadding(dp(12), 0, dp(12), 0)
            setTextColor(color(R.color.yidong_text_primary))
            background = AppTheme.shape(this@MainActivity, radius = 20)
            elevation = dp(if (AppTheme.dark) 0 else 2).toFloat()
            stateListAnimator = null
            setCompoundDrawablesRelativeWithIntrinsicBounds(themeDot(AppTheme.current, 10), null, null, null)
            compoundDrawablePadding = dp(6)
            setOnClickListener { showThemes(it) }
        }, horizontalParams(start = 8, width = 76, height = 40))
        root.addView(titleRow)
        root.addView(TextView(this).apply {
            text = getString(R.string.screen_subtitle)
            textSize = 11f
            setTextColor(color(R.color.yidong_text_muted))
            setPadding(0, dp(10), 0, dp(22))
            setCompoundDrawablesRelativeWithIntrinsicBounds(GradientDrawable().apply {
                setColor(color(R.color.yidong_button)); cornerRadius = dp(1).toFloat(); setSize(dp(14), dp(2))
            }, null, null, null)
            compoundDrawablePadding = dp(8)
        })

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
            filters = arrayOf(InputFilter.LengthFilter(32))
            threshold = 100 // Suggestions are rendered in the explicit themed list below.
            setPadding(dp(12), 0, dp(12), 0)
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            compoundDrawableTintList = ColorStateList.valueOf(color(R.color.yidong_text_muted))
            compoundDrawablePadding = dp(8)
            background = inputBackground(false)
            elevation = dp(if (AppTheme.dark) 0 else 3).toFloat()
            setOnFocusChangeListener { v, focused -> v.background = inputBackground(focused) }
        }
        inputRow.addView(codeInput, LinearLayout.LayoutParams(0, dp(50), 1f))

        calculateButton = Button(this).apply {
            text = getString(R.string.calculate)
            textSize = 14f
            setTextColor(color(R.color.yidong_hero_text))
            isAllCaps = false
            background = AppTheme.accentGradient(this@MainActivity, 14)
            elevation = dp(if (AppTheme.dark) 0 else 4).toFloat()
            stateListAnimator = null
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.08f
            minHeight = 0
            minWidth = 0
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { submitCalculation() }
        }
        inputRow.addView(calculateButton, horizontalParams(start = 8, width = 80, height = 50))
        inputRow.clipChildren = false
        inputRow.clipToPadding = false
        inputRow.setPadding(0, 0, 0, dp(4))
        root.addView(inputRow, verticalParams(bottom = 10))

        searchResults = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = AppTheme.shape(this@MainActivity, radius = 18)
            elevation = dp(if (AppTheme.dark) 0 else 6).toFloat()
        }
        root.addView(searchResults, verticalParams(bottom = 10))
        codeInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (suppressSearch) return
                cancelSearch()
                if (!s.isNullOrBlank()) {
                    searchRunnable = Runnable { searchStocks(false) }
                    mainHandler.postDelayed(searchRunnable!!, 280)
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

        historyScroll = HorizontalScrollView(this).apply {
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
            textSize = 11f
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

        reportHeader = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        val reportLabel = TextView(this).apply {
            text = getString(R.string.report_title)
            setTextColor(color(R.color.yidong_text_primary))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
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
            background = AppTheme.tint(this@MainActivity, 18)
            stateListAnimator = null
            isEnabled = false
            alpha = 0.5f
            setOnClickListener { copyReport() }
        }
        reportHeader.addView(copyButton, horizontalParams(start = 8, width = 84, height = 36))
        root.addView(reportHeader, verticalParams(bottom = 6))

        reportContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(20), 0, dp(12))
        }
        val compactCover = resources.configuration.screenHeightDp < 700
        emptyState = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.cover_eyebrow)
                textSize = 9f
                letterSpacing = 0.2f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(color(R.color.yidong_button))
                background = AppTheme.tint(this@MainActivity, 999, 0x16)
                setPadding(dp(12), dp(4), dp(12), dp(4))
            }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(12) })
            addView(MarketArtView(this@MainActivity).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(if (compactCover) 204 else 256), dp(if (compactCover) 124 else 156)))
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.empty_title)
                textSize = 21f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                setTextColor(color(R.color.yidong_text_primary))
                setPadding(0, dp(18), 0, dp(7))
            })
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.empty_subtitle)
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(color(R.color.yidong_text_muted))
            })
            addView(buildCoverFeatures(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24); bottomMargin = dp(20) })
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.empty_caption)
                textSize = 10f
                gravity = Gravity.CENTER
                setTextColor(color(R.color.yidong_text_muted))
                background = GradientDrawable().apply {
                    cornerRadius = dp(999).toFloat()
                    setStroke(dp(1), color(R.color.yidong_stroke), dp(4).toFloat(), dp(3).toFloat())
                }
                setPadding(dp(12), dp(4), dp(12), dp(4))
            }, LinearLayout.LayoutParams(-2, -2))
            clipChildren = false
        }
        reportContainer.addView(emptyState)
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
            visibility = View.GONE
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

        root.addView(reportContainer, LinearLayout.LayoutParams(-1, -2, 1f))
        // Keep the query area at the top; let the cover breathe in the remaining space.
        // A single scroller keeps large fonts and short screens reachable.
        val pageScroll = ScrollView(this).apply {
            isFillViewport = true
            isScrollbarFadingEnabled = true
            isVerticalScrollBarEnabled = false
            background = pageBackground()
        }
        pageScroll.addView(
            root,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        return pageScroll
    }

    private fun buildCoverFeatures(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = AppTheme.shape(this@MainActivity, radius = 22)
        elevation = dp(if (AppTheme.dark) 0 else 2).toFloat()
        setPadding(dp(16), 0, dp(16), 0)
        val titles = resources.getStringArray(R.array.cover_features)
        val descriptions = resources.getStringArray(R.array.cover_descriptions)
        titles.forEachIndexed { index, title ->
            if (index > 0) addView(View(this@MainActivity).apply { setBackgroundColor(color(R.color.yidong_stroke)) }, LinearLayout.LayoutParams(-1, dp(1)).apply { marginStart = dp(46) })
            val row = LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(12), 0, dp(12))
            }
            row.addView(TextView(this@MainActivity).apply {
                text = String.format(java.util.Locale.ROOT, "%02d", index + 1)
                textSize = 11f
                gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(color(R.color.yidong_accent_soft))
                background = AppTheme.tint(this@MainActivity, 10)
            }, horizontalParams(end = 14, width = 32, height = 32))
            row.addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = title; textSize = 13f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(color(R.color.yidong_text_primary))
                })
                addView(TextView(this@MainActivity).apply {
                    text = descriptions[index]; textSize = 10f
                    setTextColor(color(R.color.yidong_text_muted))
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(row)
        }
    }

    private fun applySystemTheme() {
        window.statusBarColor = color(R.color.yidong_background)
        window.navigationBarColor = color(R.color.yidong_background)
        window.decorView.systemUiVisibility = if (AppTheme.dark) 0 else
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }

    private fun showThemes(anchor: View) {
        themePopup?.dismiss()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = AppTheme.shape(this@MainActivity, radius = 22)
        }
        panel.addView(TextView(this).apply {
            text = getString(R.string.theme_panel_title)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(color(R.color.yidong_text_primary))
        }, verticalParams(bottom = 12))
        val popup = PopupWindow(panel, dp(minOf(284, resources.configuration.screenWidthDp - 40)), -2, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(12).toFloat()
            isOutsideTouchable = true
        }
        AppTheme.palettes.chunked(2).forEachIndexed { rowIndex, palettes ->
            val row = LinearLayout(this)
            palettes.forEachIndexed { column, palette ->
                val selected = palette.id == AppTheme.current.id
                val tile = LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(46)
                    setPadding(dp(9), dp(9), dp(9), dp(9))
                    background = AppTheme.shape(this@MainActivity, R.color.yidong_background, 12).apply {
                        if (selected) { setStroke(dp(2), color(R.color.yidong_accent_soft)); setColor(AppTheme.alpha(color(R.color.yidong_button), 0x14)) }
                    }
                    isFocusable = true
                    isSelected = selected
                    contentDescription = palette.name + if (selected) getString(R.string.theme_selected) else ""
                }
                tile.addView(View(this).apply { background = themeDot(palette, 20) }, horizontalParams(end = 7, width = 20, height = 20))
                tile.addView(TextView(this).apply {
                    text = palette.name
                    textSize = 12f
                    setTextColor(color(R.color.yidong_text_primary))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                tile.setOnClickListener {
                    popup.dismiss()
                    if (!selected) { AppTheme.select(this, palette.id); rebuildTheme() }
                }
                row.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply { if(column == 0) marginEnd = dp(8) })
            }
            panel.addView(row, verticalParams(bottom = if (rowIndex < (AppTheme.palettes.size + 1) / 2 - 1) 8 else 0))
        }
        themePopup = popup
        popup.setOnDismissListener { themePopup = null }
        popup.showAsDropDown(anchor, 0, dp(8), Gravity.END)
    }

    private fun rebuildTheme() {
        val input = codeInput.text.toString()
        val status = statusView.text.toString()
        val tone = currentTone
        val loading = calculating
        val oldReport = reportView.text.toString()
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
        renderHistory()
        if (!hadCover) {
            emptyState.visibility = View.GONE
            reportHeader.visibility = View.VISIBLE
            reportContainer.gravity = Gravity.TOP
            (reportContainer.layoutParams as LinearLayout.LayoutParams).weight = 0f
            if (loading) {
                reportView.visibility = View.VISIBLE
                reportView.text = oldReport
            } else currentResult?.let { (code, result) -> renderResult(code, result) }
            detailExpanded = expanded
            if (detailToggle.visibility == View.VISIBLE) updateDetailVisibility()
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
        searchResults.addView(TextView(this).apply {
            text = message; textSize = 12f
            setTextColor(color(R.color.yidong_text_muted))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        })
    }

    private fun searchStocks(submit: Boolean) {
        searchRunnable?.let { mainHandler.removeCallbacks(it) }
        val query = StockSearch.key(codeInput.text.toString())
        val epoch = searchEpoch.incrementAndGet()
        if (query.isEmpty()) { cancelSearch(); return }
        searchCache[query]?.let { showSearch(query, it, submit); return }
        searchMessage(getString(R.string.search_loading))
        searchWorker.execute {
            if (searchEpoch.get() != epoch) return@execute
            val result = runCatching { StockSearch.fetch(query) }
            mainHandler.post {
                if (isFinishing || isDestroyed || searchEpoch.get() != epoch || StockSearch.key(codeInput.text.toString()) != query) return@post
                result.fold(onSuccess = { items ->
                    searchCache[query] = items
                    if (searchCache.size > 40) searchCache.remove(searchCache.keys.first())
                    showSearch(query, items, submit)
                }, onFailure = { searchMessage(getString(R.string.search_failed)) })
            }
        }
    }

    private fun showSearch(query: String, items: List<StockMatch>, submit: Boolean) {
        if (submit) StockSearch.exact(query, items)?.let { chooseStock(it); return }
        if (items.isEmpty()) { searchMessage(getString(R.string.search_empty)); return }
        searchResults.removeAllViews()
        searchResults.visibility = View.VISIBLE
        items.forEach { item ->
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(40)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                isFocusable = true
                contentDescription = getString(R.string.search_match, item.name, item.code, item.market, item.initials)
                tooltipText = contentDescription
                setOnClickListener { chooseStock(item) }
            }
            row.addView(TextView(this).apply {
                text = item.name
                textSize = 13f
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(color(R.color.yidong_text_primary))
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) })
            row.addView(TextView(this).apply {
                text = getString(R.string.search_code_market, item.code, item.market)
                textSize = 11f
                setSingleLine(true)
                setTextColor(color(R.color.yidong_text_muted))
            })
            searchResults.addView(row)
        }
    }

    private fun chooseStock(item: StockMatch) {
        cancelSearch()
        suppressSearch = true
        codeInput.setText(item.code)
        codeInput.setSelection(item.code.length)
        suppressSearch = false
        preferences.edit().putString("$NAME_KEY_PREFIX${item.code}", item.name).apply()
        submitCalculation()
    }

    private fun submitCalculation() {
        if (calculating) return
        val raw = codeInput.text?.toString().orEmpty()
        val code = normalizeCode(raw)
        if (code == null) {
            if (raw.isNotBlank()) searchStocks(true)
            else { setStatus(getString(R.string.invalid_code), StatusTone.ERROR); codeInput.requestFocus() }
            return
        }
        cancelSearch()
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
        currentResult = code to result
        setCalculating(false)
        when (result) {
            is AnalysisResult.Report -> {
                reportView.text = ReportStyler.style(this, result.text)
                copyButton.isEnabled = result.text.isNotBlank()
                copyButton.alpha = if (result.text.isNotBlank()) 1f else 0.5f
                HistoryStockNames.usableName(code, result.structured?.stockName)?.let { name ->
                    preferences.edit().putString("$NAME_KEY_PREFIX$code", name).apply()
                }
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
        calculating = loading
        calculateButton.isEnabled = !loading
        calculateButton.alpha = if (loading) 0.55f else 1f
        calculateButton.text = getString(if (loading) R.string.calculating_button else R.string.calculate)
        statusProgress.visibility = if (loading) View.VISIBLE else View.GONE
    }

    private fun setStatus(text: String, tone: StatusTone) {
        currentTone = tone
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
        historyScroll.visibility = if (recentCodes.isEmpty()) View.GONE else View.VISIBLE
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
            val name = preferences.getString("$NAME_KEY_PREFIX$code", null)
            val label = if (name.isNullOrBlank()) code else "$name  $code"
            val chip = Button(this).apply {
                val fullLabel = if (triggerBadge != null) "$label · 已异动" else label
                text = SpannableString(fullLabel).apply {
                    val start = fullLabel.indexOf(code)
                    setSpan(TypefaceSpan("monospace"), start, start + code.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(ForegroundColorSpan(color(R.color.yidong_text_muted)), start, start + code.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                setSingleLine(true)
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
                background = if (triggerBadge != null) GradientDrawable().apply {
                    setColor(AppTheme.alpha(color(R.color.yidong_danger), 0x14))
                    setStroke(dp(1), AppTheme.alpha(color(R.color.yidong_danger), 0x40))
                    cornerRadius = dp(999).toFloat()
                } else AppTheme.shape(this@MainActivity, R.color.yidong_surface, 999)
                stateListAnimator = null
                setPadding(dp(14), 0, dp(14), 0)
                setOnClickListener {
                    codeInput.setText(code)
                    codeInput.setSelection(code.length)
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
    }

    private fun fillMissingHistoryNames() {
        val missing = recentCodes.filter { preferences.getString("$NAME_KEY_PREFIX$it", null).isNullOrBlank() }
        if (missing.isEmpty()) return
        historyWorker.execute {
            val names = try {
                HistoryStockNames.fetch(missing, JavaNetHttpTransport())
            } catch (_: Exception) {
                emptyMap()
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                val editor = preferences.edit()
                names.forEach { (code, name) ->
                    // A newer completed calculation takes precedence over startup metadata.
                    if (preferences.getString("$NAME_KEY_PREFIX$code", null).isNullOrBlank()) {
                        editor.putString("$NAME_KEY_PREFIX$code", name)
                    }
                }
                editor.apply()
                renderHistory()
            }
        }
    }

    private fun normalizeCode(raw: String): String? {
        return StockSearch.directCode(raw)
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

    private fun color(resourceId: Int): Int = AppTheme.color(this, resourceId)

    /** Background tone with a faint accent glow from the top-right corner. */
    private fun pageBackground() = android.graphics.drawable.LayerDrawable(arrayOf(
        ColorDrawable(color(R.color.yidong_background)),
        GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = resources.displayMetrics.widthPixels * 0.9f
            setGradientCenter(1f, 0f)
            colors = intArrayOf(AppTheme.alpha(color(R.color.yidong_button), if (AppTheme.dark) 0x22 else 0x16), Color.TRANSPARENT)
        },
    ))

    private fun inputBackground(focused: Boolean) = GradientDrawable().apply {
        setColor(color(R.color.yidong_surface))
        cornerRadius = dp(16).toFloat()
        if (focused) setStroke(dp(2), AppTheme.alpha(color(R.color.yidong_button), 0x99))
        else setStroke(dp(1), AppTheme.alpha(color(R.color.yidong_stroke), if (AppTheme.dark) 0xFF else 0x80))
    }

    /** Two-tone swatch (background / accent) so palettes with similar accents stay distinguishable. */
    private fun themeDot(palette: AppTheme.Palette, size: Int) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(palette.colors[0], palette.colors[0], palette.colors[6], palette.colors[6]),
    ).apply {
        shape = GradientDrawable.OVAL
        setSize(dp(size), dp(size))
        setStroke(dp(1), AppTheme.alpha(palette.colors[3], 0x33))
    }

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
        const val NAME_KEY_PREFIX = "recent_name_"
        const val TRIGGER_BADGE_KEY_PREFIX = "recent_trigger_"
        const val MAX_HISTORY = 20
    }
}
