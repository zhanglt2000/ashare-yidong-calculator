package com.zhanglt2000.yidong.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import com.zhanglt2000.yidong.R

object AppTheme {
    data class Palette(val id: String, val name: String, val colors: List<Int>)
    val palettes = listOf(
        Palette("blue", "云雾蓝", listOf("#F4F7FC", "#FFFFFF", "#E8EFF9", "#20334E", "#60748F", "#DCE5F2", "#285887", "#8DAED1", "#EAF1FA", "#BA4057", "#18775F", "#FFFFFF").map(Color::parseColor)),
        Palette("green", "竹影绿", listOf("#F5F7F2", "#FFFFFF", "#EAF0E4", "#243C32", "#65776D", "#DCE5D7", "#365C49", "#8EA991", "#EBF1E5", "#B74753", "#18755B", "#FFFFFF").map(Color::parseColor)),
        Palette("violet", "暮山紫", listOf("#F7F5FB", "#FFFFFF", "#EEE8F7", "#392E4D", "#7A6B8A", "#E4DDF0", "#6B508A", "#AD99C4", "#EEE8F7", "#B34366", "#237565", "#FFFFFF").map(Color::parseColor)),
        Palette("sand", "暖砂金", listOf("#FBF7EF", "#FFFEFA", "#F3EBDD", "#44392A", "#857359", "#E9DECA", "#866333", "#C5A778", "#F5ECDD", "#B24648", "#327456", "#FFFFFF").map(Color::parseColor)),
        Palette("rose", "玫瑰灰", listOf("#FBF5F6", "#FFFFFF", "#F5E7EB", "#49313A", "#8A6C78", "#EDDDE3", "#93536B", "#C99BA9", "#F7E9EE", "#B43350", "#277561", "#FFFFFF").map(Color::parseColor)),
        Palette("dark", "曜石黑", listOf("#101820", "#1A2632", "#233342", "#ECF2F8", "#A1B3C6", "#324554", "#82C2D5", "#598C9E", "#203344", "#FF91A3", "#71D7B5", "#101820").map(Color::parseColor)),
        Palette("lake", "湖光青", listOf("#EEF6F6", "#FFFFFF", "#E0EFEF", "#173A3C", "#587577", "#D2E4E4", "#1E6F73", "#7FB9B8", "#E2F1F0", "#B8434F", "#16755F", "#FFFFFF").map(Color::parseColor)),
        Palette("night", "星夜金", listOf("#121420", "#1B1E2D", "#252939", "#F2EEE4", "#B1AB9C", "#343849", "#DDBC78", "#8C7A55", "#22263A", "#FF8FA0", "#6FD6B0", "#15161F").map(Color::parseColor)),
    )
    var current = palettes.first()
        private set
    fun load(context: Context) {
        val id = context.getSharedPreferences("yidong_ui_preferences", Context.MODE_PRIVATE).getString("theme", "blue")
        current = palettes.firstOrNull { it.id == id } ?: palettes.first()
    }
    fun select(context: Context, id: String) {
        current = palettes.firstOrNull { it.id == id } ?: return
        context.getSharedPreferences("yidong_ui_preferences", Context.MODE_PRIVATE).edit().putString("theme", id).apply()
    }
    val dark: Boolean get() = current.id == "dark" || current.id == "night"
    fun isDark(palette: Palette) = palette.id == "dark" || palette.id == "night"
    fun alpha(color: Int, alpha: Int) = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    /** Accent tint on the surface: badges, pills and soft highlights. */
    fun tint(context: Context, radius: Int = 10, alpha: Int = 0x1C) = GradientDrawable().apply {
        setColor(AppTheme.alpha(AppTheme.current.colors[6], alpha))
        cornerRadius = radius * context.resources.displayMetrics.density
    }
    /** Diagonal accent gradient for the primary button and price hero. */
    fun accentGradient(context: Context, radius: Int = 16) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(current.colors[6], blend(current.colors[6], current.colors[7], 0.25f)),
    ).apply { cornerRadius = radius * context.resources.displayMetrics.density }
    fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )
    fun color(context: Context, id: Int): Int {
        val c = current.colors
        return when (id) {
            R.color.yidong_background -> c[0]
            R.color.yidong_surface -> c[1]
            R.color.yidong_surface_raised -> c[2]
            R.color.yidong_text_primary -> c[3]
            R.color.yidong_text_secondary, R.color.yidong_text_muted -> c[4]
            R.color.yidong_stroke, R.color.yidong_stroke_strong -> c[5]
            R.color.yidong_button, R.color.yidong_accent_soft, R.color.yidong_badge_bg -> c[6]
            R.color.yidong_danger -> c[9]
            R.color.yidong_safe -> c[10]
            R.color.yidong_warn -> Color.parseColor(if(dark) "#EFC17E" else "#93631D")
            R.color.yidong_hero_text, R.color.yidong_cyan -> c[11]
            R.color.yidong_hero_muted -> alpha(c[11], 0xC2)
            R.color.yidong_hero_up -> Color.parseColor(if(dark) "#AD3450" else "#FFAABD")
            R.color.yidong_hero_down -> Color.parseColor(if(dark) "#0B6453" else "#92E8C4")
            else -> context.getColor(id)
        }
    }
    fun shape(context: Context, fill: Int = R.color.yidong_surface, radius: Int = 16, border: Boolean = true) = GradientDrawable().apply {
        setColor(color(context, fill))
        cornerRadius = radius * context.resources.displayMetrics.density
        if(border) setStroke(context.resources.displayMetrics.density.toInt().coerceAtLeast(1), color(context, R.color.yidong_stroke))
    }
}
