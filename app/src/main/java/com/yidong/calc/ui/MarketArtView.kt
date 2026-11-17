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
import android.view.View

/**
 * Theme-aware calibrated instrument artwork:
 * - logo = true: proportional 108x108 brand mark (threshold line + rising curve + boundary dot)
 * - logo = false: cover price-boundary caliper scene (safe area fill, redline threshold, callouts)
 */
class MarketArtView @JvmOverloads constructor(
    context: Context,
    private val logo: Boolean = false,
) : View(context) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val rect = RectF()
    private val pillRect = RectF()
    private val dashEffect = DashPathEffect(floatArrayOf(5f, 4f), 0f)
    private val projDashEffect = DashPathEffect(floatArrayOf(4f, 4f), 0f)

    private val logoCurve = Path().apply {
        moveTo(20f, 75f)
        lineTo(39f, 57f)
        lineTo(52f, 64f)
        lineTo(71f, 41f)
        lineTo(88f, 45f)
    }

    private val coverCurve = Path().apply {
        moveTo(34f, 122f)
        lineTo(68f, 96f)
        lineTo(98f, 108f)
        lineTo(138f, 68f)
        lineTo(166f, 82f)
        lineTo(202f, 58f)
    }

    private val coverArea = Path().apply {
        addPath(coverCurve)
        lineTo(202f, 134f)
        lineTo(34f, 134f)
        close()
    }

    private val cornerTicks = Path().apply {
        // Top-left & top-right
        moveTo(16f, 24f); lineTo(16f, 14f); lineTo(26f, 14f)
        moveTo(254f, 14f); lineTo(264f, 14f); lineTo(264f, 24f)
        // Bottom-left & bottom-right
        moveTo(16f, 132f); lineTo(16f, 142f); lineTo(26f, 142f)
        moveTo(254f, 142f); lineTo(264f, 142f); lineTo(264f, 132f)
    }

    private var logoShader: LinearGradient? = null
    private var areaShader: LinearGradient? = null
    private var lastPaletteId: String? = null

    private fun ensureShaders() {
        val p = AppTheme.current
        if (lastPaletteId == p.id && logoShader != null && areaShader != null) return
        lastPaletteId = p.id
        logoShader = LinearGradient(
            0f, 0f, 108f, 108f,
            p.accent, AppTheme.blend(p.accent, p.accentSoft, 0.35f),
            Shader.TileMode.CLAMP,
        )
        areaShader = LinearGradient(
            0f, 56f, 0f, 134f,
            AppTheme.alpha(p.safe, if (p.dark) 0x48 else 0x32),
            AppTheme.alpha(p.safe, 0x00),
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        ensureShaders()
        if (logo) drawLogo(canvas) else drawCover(canvas)
    }

    private fun drawLogo(canvas: Canvas) {
        val p = AppTheme.current
        canvas.save()
        canvas.scale(width / 108f, height / 108f)

        fillPaint.shader = logoShader
        rect.set(2f, 2f, 106f, 106f)
        canvas.drawRoundRect(rect, 26f, 26f, fillPaint)
        fillPaint.shader = null

        // Upper boundary hairline
        strokePaint.color = AppTheme.alpha(p.onAccent, 0x70)
        strokePaint.strokeWidth = 3f
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.pathEffect = null
        canvas.drawLine(20f, 32f, 88f, 32f, strokePaint)

        // Price trajectory
        strokePaint.color = p.onAccent
        strokePaint.strokeWidth = 6.5f
        strokePaint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(logoCurve, strokePaint)

        // Critical boundary node
        fillPaint.color = AppTheme.alpha(p.onAccent, 0x45)
        canvas.drawCircle(71f, 41f, 9f, fillPaint)
        fillPaint.color = p.onAccent
        canvas.drawCircle(71f, 41f, 4.8f, fillPaint)

        canvas.restore()
    }

    private fun drawCover(canvas: Canvas) {
        val p = AppTheme.current
        canvas.save()
        canvas.scale(width / 280f, height / 156f)

        // Outer instrument frame
        rect.set(6f, 6f, 274f, 150f)
        fillPaint.shader = null
        fillPaint.color = p.surface
        canvas.drawRoundRect(rect, 20f, 20f, fillPaint)

        strokePaint.pathEffect = null
        strokePaint.color = p.border
        strokePaint.strokeWidth = 1.2f
        canvas.drawRoundRect(rect, 20f, 20f, strokePaint)

        // Red danger zone band above threshold y = 46
        pillRect.set(26f, 20f, 254f, 46f)
        fillPaint.color = AppTheme.alpha(p.danger, if (p.dark) 0x1E else 0x12)
        canvas.drawRoundRect(pillRect, 8f, 8f, fillPaint)

        // Calibration vertical grid + Y-axis ticks
        strokePaint.color = AppTheme.alpha(p.border, if (p.dark) 0xB0 else 0xD0)
        strokePaint.strokeWidth = 0.9f
        for (x in 68..238 step 42) {
            canvas.drawLine(x.toFloat(), 26f, x.toFloat(), 134f, strokePaint)
        }
        for (y in 74..134 step 30) {
            canvas.drawLine(28f, y.toFloat(), 252f, y.toFloat(), strokePaint)
        }

        // Corner architectural reticle brackets
        strokePaint.color = AppTheme.alpha(p.borderStrong, 0xCC)
        strokePaint.strokeWidth = 1.3f
        strokePaint.strokeCap = Paint.Cap.SQUARE
        canvas.drawPath(cornerTicks, strokePaint)

        // Safe zone area gradient beneath curve
        fillPaint.shader = areaShader
        canvas.drawPath(coverArea, fillPaint)
        fillPaint.shader = null

        // Dashed trigger redline at y = 46
        strokePaint.color = AppTheme.alpha(p.danger, 0xD8)
        strokePaint.strokeWidth = 1.8f
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.pathEffect = dashEffect
        canvas.drawLine(28f, 46f, 252f, 46f, strokePaint)

        // Projected continuation toward threshold
        strokePaint.color = AppTheme.alpha(p.accent, 0x99)
        strokePaint.strokeWidth = 2f
        strokePaint.pathEffect = projDashEffect
        canvas.drawLine(202f, 58f, 238f, 46f, strokePaint)
        strokePaint.pathEffect = null

        // Main price curve
        strokePaint.color = p.accent
        strokePaint.strokeWidth = 3f
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(coverCurve, strokePaint)

        // Key inflection + current safe ceiling point
        fillPaint.color = AppTheme.alpha(p.safe, 0x33)
        canvas.drawCircle(202f, 58f, 11f, fillPaint)
        fillPaint.color = p.surface
        canvas.drawCircle(202f, 58f, 5.5f, fillPaint)
        fillPaint.color = p.safe
        canvas.drawCircle(202f, 58f, 3.6f, fillPaint)

        fillPaint.color = p.accent
        canvas.drawCircle(138f, 68f, 3.2f, fillPaint)

        // Compact callout pills: 触线红线 (top-left of band) & 安全上限 (bottom-right)
        textPaint.textSize = 9.5f
        pillRect.set(32f, 25f, 88f, 41f)
        fillPaint.color = AppTheme.alpha(p.danger, if (p.dark) 0x38 else 0x20)
        canvas.drawRoundRect(pillRect, 6f, 6f, fillPaint)
        textPaint.color = p.danger
        canvas.drawText("触线红线", pillRect.centerX(), pillRect.centerY() + 3.4f, textPaint)

        pillRect.set(192f, 108f, 248f, 125f)
        fillPaint.color = AppTheme.alpha(p.safe, if (p.dark) 0x35 else 0x1E)
        canvas.drawRoundRect(pillRect, 6f, 6f, fillPaint)
        textPaint.color = p.safe
        canvas.drawText("安全上限", pillRect.centerX(), pillRect.centerY() + 3.4f, textPaint)

        canvas.restore()
    }
}
