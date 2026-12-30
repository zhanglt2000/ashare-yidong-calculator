package com.yidong.calc.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import com.yidong.calc.data.IntradaySeries
import com.yidong.calc.engine.FastNumberFormat

/**
 * Custom Canvas glyphs for Cover capability rows (replacing generic 01/02/03 numbers).
 */
class FeatureGlyphView(
    context: Context,
    private val kind: Int,
) : View(context) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val dash = DashPathEffect(floatArrayOf(4f, 3f), 0f)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val p = AppTheme.current
        canvas.save()
        canvas.scale(width / 100f, height / 100f)

        // Rounded badge surface
        rect.set(2f, 2f, 98f, 98f)
        fillPaint.color = AppTheme.alpha(p.accent, if (p.dark) 0x26 else 0x16)
        canvas.drawRoundRect(rect, 26f, 26f, fillPaint)

        when (kind) {
            0 -> {
                // Dual window gauge bars (10d / 30d)
                fillPaint.color = AppTheme.alpha(p.accent, 0x35)
                rect.set(22f, 32f, 78f, 44f)
                canvas.drawRoundRect(rect, 6f, 6f, fillPaint)
                fillPaint.color = p.accent
                rect.set(22f, 32f, 58f, 44f)
                canvas.drawRoundRect(rect, 6f, 6f, fillPaint)

                fillPaint.color = AppTheme.alpha(p.safe, 0x35)
                rect.set(22f, 56f, 78f, 68f)
                canvas.drawRoundRect(rect, 6f, 6f, fillPaint)
                fillPaint.color = p.safe
                rect.set(22f, 56f, 68f, 68f)
                canvas.drawRoundRect(rect, 6f, 6f, fillPaint)
            }
            1 -> {
                // Trigger redline vs Safe ceiling caliper
                strokePaint.pathEffect = dash
                strokePaint.color = p.danger
                strokePaint.strokeWidth = 4.5f
                canvas.drawLine(22f, 34f, 78f, 34f, strokePaint)

                strokePaint.pathEffect = null
                strokePaint.color = p.safe
                strokePaint.strokeWidth = 4.5f
                canvas.drawLine(22f, 66f, 78f, 66f, strokePaint)

                // Caliper vertical bracket
                strokePaint.color = p.accent
                strokePaint.strokeWidth = 4f
                canvas.drawLine(50f, 38f, 50f, 62f, strokePaint)
                fillPaint.color = p.danger
                canvas.drawCircle(70f, 34f, 5f, fillPaint)
                fillPaint.color = p.safe
                canvas.drawCircle(34f, 66f, 5f, fillPaint)
            }
            else -> {
                // Stepped board bars + top ceiling bar
                val bars = floatArrayOf(30f, 44f, 58f, 68f)
                val xs = floatArrayOf(22f, 37f, 52f, 67f)
                for (i in bars.indices) {
                    fillPaint.color = if (i < 3) p.accent else p.warn
                    rect.set(xs[i], 76f - bars[i] * 0.72f, xs[i] + 10f, 76f)
                    canvas.drawRoundRect(rect, 4f, 4f, fillPaint)
                }
                strokePaint.pathEffect = null
                strokePaint.color = AppTheme.alpha(p.danger, 0xCC)
                strokePaint.strokeWidth = 3f
                canvas.drawLine(20f, 24f, 80f, 24f, strokePaint)
            }
        }
        canvas.restore()
    }
}

/**
 * Segmented deviation progress gauge with 50% and 80% calibration tick marks.
 */
class ThresholdGaugeView(context: Context) : View(context) {
    private var ratio = 0f
    private var barColor = 0
    private var barStartColor = 0
    private var gradientWidth = -1
    private var barShader: LinearGradient? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val barRect = RectF()

    fun configure(ratio: Double, fillColor: Int) {
        this.ratio = ratio.toFloat().coerceIn(0f, 1f)
        this.barColor = fillColor
        this.barStartColor = AppTheme.alpha(fillColor, 0xB8)
        this.gradientWidth = -1
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val p = AppTheme.current
        val r = h * 0.5f

        rect.set(0f, 0f, w, h)
        trackPaint.color = p.raised
        canvas.drawRoundRect(rect, r, r, trackPaint)

        val fillW = (w * ratio).coerceAtLeast(if (ratio > 0f) h else 0f)
        if (fillW > 0f) {
            if (gradientWidth != width) {
                gradientWidth = width
                barShader = LinearGradient(
                    0f, 0f, fillW.coerceAtLeast(1f), 0f,
                    barStartColor, barColor,
                    Shader.TileMode.CLAMP,
                )
            }
            barPaint.shader = barShader
            barRect.set(0f, 0f, fillW, h)
            canvas.drawRoundRect(barRect, r, r, barPaint)
        }

        // Calibration ticks at 50% and 80%
        val tickStroke = (resources.displayMetrics.density * 1.2f).coerceAtLeast(1.5f)
        tickPaint.strokeWidth = tickStroke
        tickPaint.color = AppTheme.alpha(p.surface, 0xCC)
        val x50 = w * 0.50f
        val x80 = w * 0.80f
        canvas.drawLine(x50, h * 0.18f, x50, h * 0.82f, tickPaint)
        canvas.drawLine(x80, h * 0.18f, x80, h * 0.82f, tickPaint)
    }
}

/**
 * Miniature 3-tone architectural swatch (background / card surface / accent bar)
 * for theme selector pills and tiles.
 */
class ThemeSwatchView(
    context: Context,
    private val palette: AppTheme.Palette,
) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val clipPath = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = h * 0.5f

        canvas.save()
        rect.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(rect, r, r, Path.Direction.CW)
        canvas.clipPath(clipPath)

        // Left half: background
        paint.style = Paint.Style.FILL
        paint.color = palette.bg
        canvas.drawRect(0f, 0f, w * 0.52f, h, paint)

        // Right half: surface
        paint.color = palette.surface
        canvas.drawRect(w * 0.52f, 0f, w, h, paint)

        // Center-bottom diagonal or crisp accent slice
        paint.color = palette.accent
        canvas.drawRect(w * 0.52f, h * 0.45f, w, h, paint)

        canvas.restore()

        // Outer hairline ring
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = resources.displayMetrics.density.coerceAtLeast(1f)
        paint.color = AppTheme.alpha(palette.text, 0x38)
        rect.set(0.5f, 0.5f, w - 0.5f, h - 0.5f)
        canvas.drawRoundRect(rect, r, r, paint)
    }
}

/**
 * Intraday minute-by-minute price chart (09:30-11:30 / 13:00-15:00) with symmetric
 * preClose baseline, VWAP average line (when available), and optional tight redline marker.
 *
 * Precomputes smooth paths, shaders, and axis labels when data/size/theme change so
 * [onDraw] performs zero heap allocations.
 */
class IntradayChartView(context: Context) : View(context) {
    private var preClose = 0.0
    private var tightTrigger: Double? = null
    private var pointCount = 0
    private var slots = FloatArray(0)
    private var prices = DoubleArray(0)
    private var avgs = DoubleArray(0)

    // Precomputed domain & label strings (computed once per setSeries)
    private var maxP = 0.0
    private var minP = 0.0
    private var span = 1e-6
    private var activeTrigger = Double.NaN
    private var lastPriceAbovePreClose = true
    private var maxPLabel = ""
    private var minPLabel = ""
    private var posPctLabel = ""
    private var negPctLabel = ""

    // Cached layout geometry & paths (rebuilt only on size/data/theme change)
    private var cachedWidth = -1
    private var cachedHeight = -1
    private var cachedPaletteId: String? = null
    private var geometryDirty = true
    private var padL = 0f
    private var padT = 0f
    private var plotW = 0f
    private var plotH = 0f
    private var plotBottom = 0f
    private var midX = 0f
    private var midY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var trigY = Float.NaN
    private var hasAvgPath = false
    private var cachedTextSize = 0f

    private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(5f, 5f), 0f)
    }
    private val triggerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(7f, 5f), 0f)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val avgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }

    private val pricePath = Path()
    private val areaPath = Path()
    private val avgPath = Path()
    private val rect = RectF()
    private var aboveShader: LinearGradient? = null
    private var belowShader: LinearGradient? = null

    fun setSeries(series: IntradaySeries, tightTrigger: Double? = null) {
        this.preClose = series.preClose
        this.tightTrigger = tightTrigger

        val srcPoints = series.points
        val n = srcPoints.size
        if (slots.size < n) {
            slots = FloatArray(n)
            prices = DoubleArray(n)
            avgs = DoubleArray(n)
        }
        var count = 0
        var maxDiff = preClose * 0.003
        for (i in 0 until n) {
            val pt = srcPoints[i]
            val slot = slotOf(pt.timeHhmm)
            if (slot < 0f) continue
            val price = pt.price
            val avg = pt.avgPrice ?: Double.NaN
            slots[count] = slot
            prices[count] = price
            avgs[count] = avg
            count++
            val pd = kotlin.math.abs(price - preClose)
            if (pd > maxDiff) maxDiff = pd
            if (!avg.isNaN()) {
                val ad = kotlin.math.abs(avg - preClose)
                if (ad > maxDiff) maxDiff = ad
            }
        }
        this.pointCount = count

        val trig = tightTrigger?.takeIf {
            it.isFinite() && it > 0.0 && kotlin.math.abs(it - preClose) <= maxDiff * 1.15
        }
        if (trig != null) {
            activeTrigger = trig
            val td = kotlin.math.abs(trig - preClose)
            if (td > maxDiff) maxDiff = td
        } else {
            activeTrigger = Double.NaN
        }

        maxP = preClose + maxDiff
        minP = preClose - maxDiff
        span = (maxP - minP).coerceAtLeast(1e-6)
        lastPriceAbovePreClose = count == 0 || prices[count - 1] >= preClose

        val pctSpan = if (preClose > 0.0) (maxDiff / preClose) * 100.0 else 0.0
        val pctStr = FastNumberFormat.f2HalfUp(pctSpan)
        maxPLabel = FastNumberFormat.f2HalfUp(maxP)
        minPLabel = FastNumberFormat.f2HalfUp(minP)
        posPctLabel = "+$pctStr%"
        negPctLabel = "-$pctStr%"

        geometryDirty = true
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        geometryDirty = true
    }

    private fun rebuildGeometry(w: Float, h: Float, p: AppTheme.Palette) {
        val d = resources.displayMetrics.density
        padL = 2f * d
        val padR = 2f * d
        padT = 6f * d
        val padB = 16f * d
        plotW = (w - padL - padR).coerceAtLeast(1f)
        plotH = (h - padT - padB).coerceAtLeast(1f)
        plotBottom = padT + plotH

        val xScale = plotW / 240f
        val yInvSpan = 1.0 / span

        midX = padL + 120f * xScale
        midY = padT + (((maxP - preClose) * yInvSpan).toFloat() * plotH)
        trigY = if (!activeTrigger.isNaN()) {
            padT + (((maxP - activeTrigger) * yInvSpan).toFloat() * plotH)
        } else {
            Float.NaN
        }

        val count = pointCount
        val xs = FloatArray(count)
        val ys = FloatArray(count)
        for (i in 0 until count) {
            xs[i] = padL + slots[i] * xScale
            ys[i] = padT + (((maxP - prices[i]) * yInvSpan).toFloat() * plotH)
        }
        val firstX = xs[0]
        lastX = xs[count - 1]
        lastY = ys[count - 1]

        pricePath.reset()
        appendSmoothCurve(pricePath, xs, ys, count, moveFirst = true)

        areaPath.reset()
        areaPath.moveTo(firstX, midY)
        appendSmoothCurve(areaPath, xs, ys, count, moveFirst = false)
        areaPath.lineTo(lastX, midY)
        areaPath.close()

        var avgCount = 0
        for (i in 0 until count) {
            val a = avgs[i]
            if (!a.isNaN()) {
                xs[avgCount] = padL + slots[i] * xScale
                ys[avgCount] = padT + (((maxP - a) * yInvSpan).toFloat() * plotH)
                avgCount++
            }
        }
        hasAvgPath = avgCount >= 2
        if (hasAvgPath) {
            avgPath.reset()
            appendSmoothCurve(avgPath, xs, ys, avgCount, moveFirst = true)
        }

        aboveShader = LinearGradient(
            0f, padT, 0f, midY,
            AppTheme.alpha(p.danger, if (p.dark) 0x28 else 0x20),
            AppTheme.alpha(p.danger, 0x02),
            Shader.TileMode.CLAMP,
        )
        belowShader = LinearGradient(
            0f, midY, 0f, plotBottom,
            AppTheme.alpha(p.safe, 0x02),
            AppTheme.alpha(p.safe, if (p.dark) 0x28 else 0x20),
            Shader.TileMode.CLAMP,
        )
        cachedTextSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            9.5f,
            resources.displayMetrics,
        )
        cachedWidth = width
        cachedHeight = height
        cachedPaletteId = p.id
        geometryDirty = false
    }

    private fun appendSmoothCurve(target: Path, xs: FloatArray, ys: FloatArray, count: Int, moveFirst: Boolean) {
        if (count <= 0) return
        if (moveFirst) target.moveTo(xs[0], ys[0]) else target.lineTo(xs[0], ys[0])
        if (count == 1) return
        if (count == 2) {
            target.lineTo(xs[1], ys[1])
            return
        }
        target.lineTo((xs[0] + xs[1]) * 0.5f, (ys[0] + ys[1]) * 0.5f)
        val lastIdx = count - 1
        for (i in 1 until lastIdx) {
            val cx = xs[i]
            val cy = ys[i]
            target.quadTo(cx, cy, (cx + xs[i + 1]) * 0.5f, (cy + ys[i + 1]) * 0.5f)
        }
        target.lineTo(xs[lastIdx], ys[lastIdx])
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (preClose <= 0.0 || pointCount < 2) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val p = AppTheme.current
        if (geometryDirty || cachedWidth != width || cachedHeight != height || cachedPaletteId != p.id) {
            rebuildGeometry(w, h, p)
        }

        val d = resources.displayMetrics.density

        // Soft borderless rounded canvas backdrop
        rect.set(padL, padT, padL + plotW, plotBottom)
        backdropPaint.color = AppTheme.alpha(p.raised, if (p.dark) 0x50 else 0x68)
        canvas.drawRoundRect(rect, 10f * d, 10f * d, backdropPaint)

        // Midday divider + preClose center dashed baseline
        dashPaint.strokeWidth = 0.8f * d
        dashPaint.color = AppTheme.alpha(p.borderStrong, if (p.dark) 0x70 else 0x85)
        canvas.drawLine(midX, padT + 4f * d, midX, plotBottom - 4f * d, dashPaint)
        canvas.drawLine(padL + 4f * d, midY, padL + plotW - 4f * d, midY, dashPaint)

        // Above preClose: red fill & red curve
        canvas.save()
        canvas.clipRect(padL, padT, padL + plotW, midY)
        fillPaint.shader = aboveShader
        canvas.drawPath(areaPath, fillPaint)
        linePaint.color = p.danger
        linePaint.strokeWidth = 1.65f * d
        canvas.drawPath(pricePath, linePaint)
        canvas.restore()

        // Below preClose: green fill & green curve
        canvas.save()
        canvas.clipRect(padL, midY, padL + plotW, plotBottom)
        fillPaint.shader = belowShader
        canvas.drawPath(areaPath, fillPaint)
        linePaint.color = p.safe
        linePaint.strokeWidth = 1.65f * d
        canvas.drawPath(pricePath, linePaint)
        canvas.restore()

        // Optional tight trigger redline inside intraday band
        if (!trigY.isNaN()) {
            triggerPaint.color = AppTheme.alpha(p.danger, 0xB8)
            triggerPaint.strokeWidth = 1.05f * d
            canvas.drawLine(padL + 4f * d, trigY, padL + plotW - 4f * d, trigY, triggerPaint)
        }

        // VWAP avg line (when available)
        if (hasAvgPath) {
            avgPaint.color = AppTheme.alpha(p.warn, 0xE6)
            avgPaint.strokeWidth = 1.2f * d
            canvas.drawPath(avgPath, avgPaint)
        }

        // Endpoint halo + dot
        val endColor = if (lastPriceAbovePreClose) p.danger else p.safe
        dotPaint.color = AppTheme.alpha(endColor, 0x2E)
        canvas.drawCircle(lastX, lastY, 5.2f * d, dotPaint)
        dotPaint.color = endColor
        canvas.drawCircle(lastX, lastY, 2.5f * d, dotPaint)

        // Price, pct, and time labels
        textPaint.textSize = cachedTextSize
        textPaint.color = AppTheme.alpha(p.muted, 0xD8)
        val topTextY = padT + 11f * d
        val botTextY = plotBottom - 4.5f * d

        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(maxPLabel, padL + 6f * d, topTextY, textPaint)
        canvas.drawText(minPLabel, padL + 6f * d, botTextY, textPaint)

        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(posPctLabel, padL + plotW - 6f * d, topTextY, textPaint)
        canvas.drawText(negPctLabel, padL + plotW - 6f * d, botTextY, textPaint)

        val axisY = h - 3f * d
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("09:30", padL + 4f * d, axisY, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("11:30/13:00", midX, axisY, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("15:00", padL + plotW - 4f * d, axisY, textPaint)
    }

    private fun slotOf(hhmm: String): Float {
        if (hhmm.length != 5 || hhmm[2] != ':') return -1f
        val h0 = hhmm[0].code - '0'.code
        val h1 = hhmm[1].code - '0'.code
        val m0 = hhmm[3].code - '0'.code
        val m1 = hhmm[4].code - '0'.code
        if ((h0 or h1 or m0 or m1) < 0 || h0 > 9 || h1 > 9 || m0 > 9 || m1 > 9) return -1f
        val mins = (h0 * 10 + h1) * 60 + (m0 * 10 + m1)
        return when (mins) {
            in 570..690 -> (mins - 570).toFloat()
            in 780..900 -> (120 + (mins - 780)).toFloat()
            else -> -1f
        }
    }
}
