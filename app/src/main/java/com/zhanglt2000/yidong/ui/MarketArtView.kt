package com.zhanglt2000.yidong.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import com.zhanglt2000.yidong.R

/** Theme-aware vector illustration, scaled without bitmap assets. */
class MarketArtView @JvmOverloads constructor(context: Context, private val logo: Boolean = false) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trend = Path().apply { moveTo(40f,116f);lineTo(75f,86f);lineTo(105f,99f);lineTo(147f,59f);lineTo(176f,77f);lineTo(218f,68f) }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save()
        canvas.scale(width / 256f, height / 156f)
        paint.style = Paint.Style.FILL
        paint.color = AppTheme.color(context, if (logo) R.color.yidong_button else R.color.yidong_surface_raised)
        canvas.drawRoundRect(10f, 8f, 246f, 148f, 20f, 20f, paint)
        if (!logo) {
            paint.color = AppTheme.color(context, R.color.yidong_stroke)
            paint.strokeWidth = 0.8f
            for (x in 38..218 step 36) canvas.drawLine(x.toFloat(), 28f, x.toFloat(), 130f, paint)
            for (y in 28..130 step 34) canvas.drawLine(38f, y.toFloat(), 218f, y.toFloat(), paint)
            paint.color = AppTheme.color(context, R.color.yidong_accent_soft)
            paint.strokeWidth = 1f
            canvas.drawLine(38f, 48f, 218f, 48f, paint)
            paint.alpha = 32
            canvas.drawCircle(147f, 59f, 18f, paint)
            paint.alpha = 255
        }
        paint.color = AppTheme.color(context, if (logo) R.color.yidong_hero_text else R.color.yidong_button)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = if (logo) 7f else 2.7f
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(trend,paint)
        paint.style = Paint.Style.FILL
        canvas.drawCircle(147f,59f,if(logo) 8f else 4f,paint)
        canvas.restore()
    }
}
