package com.yidong.calc.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import com.yidong.calc.R

object AppTheme {
    data class Palette(
        val id: String,
        val name: String,
        val dark: Boolean,
        val bg: Int,
        val surface: Int,
        val raised: Int,
        val heroStart: Int,
        val heroEnd: Int,
        val text: Int,
        val secondary: Int,
        val muted: Int,
        val border: Int,
        val borderStrong: Int,
        val accent: Int,
        val accentSoft: Int,
        val onAccent: Int,
        val danger: Int,
        val safe: Int,
        val warn: Int,
    )

    private fun p(
        id: String,
        name: String,
        dark: Boolean,
        bg: String,
        surface: String,
        raised: String,
        heroStart: String,
        heroEnd: String,
        text: String,
        secondary: String,
        muted: String,
        border: String,
        borderStrong: String,
        accent: String,
        accentSoft: String,
        onAccent: String,
        danger: String,
        safe: String,
        warn: String,
    ) = Palette(
        id = id,
        name = name,
        dark = dark,
        bg = Color.parseColor(bg),
        surface = Color.parseColor(surface),
        raised = Color.parseColor(raised),
        heroStart = Color.parseColor(heroStart),
        heroEnd = Color.parseColor(heroEnd),
        text = Color.parseColor(text),
        secondary = Color.parseColor(secondary),
        muted = Color.parseColor(muted),
        border = Color.parseColor(border),
        borderStrong = Color.parseColor(borderStrong),
        accent = Color.parseColor(accent),
        accentSoft = Color.parseColor(accentSoft),
        onAccent = Color.parseColor(onAccent),
        danger = Color.parseColor(danger),
        safe = Color.parseColor(safe),
        warn = Color.parseColor(warn),
    )

    val palettes = listOf(
        // ---- 浅色风格 (Light) ----
        p(
            id = "blue", name = "霜蓝终端", dark = false,
            bg = "#F1F5FA", surface = "#FAFBFD", raised = "#EAEFF7",
            heroStart = "#FCFDFE", heroEnd = "#EFF4FB",
            text = "#1A2B42", secondary = "#425874", muted = "#6A7E97",
            border = "#DCE5F0", borderStrong = "#CCD9E9",
            accent = "#25548A", accentSoft = "#4A7EB6", onAccent = "#FFFFFF",
            danger = "#C84658", safe = "#1F7E62", warn = "#B06E18",
        ),
        p(
            id = "lake", name = "湖光青瓷", dark = false,
            bg = "#EEF4F3", surface = "#F9FCFB", raised = "#E4EEED",
            heroStart = "#FBFDFD", heroEnd = "#E8F3F2",
            text = "#18393B", secondary = "#3B6062", muted = "#628082",
            border = "#D4E4E3", borderStrong = "#C0D7D6",
            accent = "#1E6B6F", accentSoft = "#469497", onAccent = "#FFFFFF",
            danger = "#C64858", safe = "#1E7B61", warn = "#AA6C1C",
        ),
        p(
            id = "green", name = "竹影晴雪", dark = false,
            bg = "#F1F5EF", surface = "#FAFBF9", raised = "#E7EEE4",
            heroStart = "#FCFDFB", heroEnd = "#ECF2E9",
            text = "#21382E", secondary = "#425D50", muted = "#667D70",
            border = "#D8E4D3", borderStrong = "#C6D7C0",
            accent = "#2C5E46", accentSoft = "#578B70", onAccent = "#FFFFFF",
            danger = "#C44854", safe = "#227A5C", warn = "#A86C1E",
        ),
        p(
            id = "sand", name = "云笺暖砂", dark = false,
            bg = "#F6F1E7", surface = "#FCF9F4", raised = "#EFE8DA",
            heroStart = "#FEFDF9", heroEnd = "#F4ECE0",
            text = "#32281B", secondary = "#5A4A37", muted = "#80705B",
            border = "#E6DCC9", borderStrong = "#D8CBB2",
            accent = "#865B28", accentSoft = "#B0844B", onAccent = "#FFFFFF",
            danger = "#C2484A", safe = "#287859", warn = "#A66518",
        ),
        p(
            id = "violet", name = "暮山烟紫", dark = false,
            bg = "#F3F1F8", surface = "#FBF9FE", raised = "#EBE7F5",
            heroStart = "#FDFCFE", heroEnd = "#F0EBF9",
            text = "#302544", secondary = "#544770", muted = "#766991",
            border = "#E1D9EF", borderStrong = "#D0C5E5",
            accent = "#604589", accentSoft = "#8A6EB6", onAccent = "#FFFFFF",
            danger = "#C24668", safe = "#227A69", warn = "#A6681E",
        ),
        p(
            id = "rose", name = "绛纱浅绯", dark = false,
            bg = "#F8F2F3", surface = "#FCF9FA", raised = "#F2E7EA",
            heroStart = "#FEFCFD", heroEnd = "#F6EBEF",
            text = "#3D242E", secondary = "#664551", muted = "#876975",
            border = "#ECDCE1", borderStrong = "#DEC7CE",
            accent = "#8C4862", accentSoft = "#B5718B", onAccent = "#FFFFFF",
            danger = "#C2405A", safe = "#247962", warn = "#A8661E",
        ),
        // ---- 深色风格 (Dark) ----
        p(
            id = "dark", name = "曜石暗盘", dark = true,
            bg = "#10151C", surface = "#171E28", raised = "#1F2835",
            heroStart = "#1A2535", heroEnd = "#151C26",
            text = "#E6EDF5", secondary = "#B8C7D6", muted = "#8798AC",
            border = "#283445", borderStrong = "#35455A",
            accent = "#62C2DE", accentSoft = "#7FD0E8", onAccent = "#0C151F",
            danger = "#F07A8E", safe = "#48CE9E", warn = "#EBB96E",
        ),
        p(
            id = "night", name = "黑金席位", dark = true,
            bg = "#12131B", surface = "#1A1C27", raised = "#232635",
            heroStart = "#22202E", heroEnd = "#181A25",
            text = "#EFEBE2", secondary = "#D0C9BB", muted = "#9E978A",
            border = "#303344", borderStrong = "#41455B",
            accent = "#DFBC74", accentSoft = "#E9CB8C", onAccent = "#16140F",
            danger = "#F28092", safe = "#52CF9F", warn = "#EBB96E",
        ),
        p(
            id = "jade", name = "翡翠极夜", dark = true,
            bg = "#0D1614", surface = "#14201D", raised = "#1B2C28",
            heroStart = "#162A25", heroEnd = "#111E1B",
            text = "#E4F0EC", secondary = "#B4CEC6", muted = "#80A198",
            border = "#243B35", borderStrong = "#314F47",
            accent = "#4CCE9F", accentSoft = "#6EDBB3", onAccent = "#091813",
            danger = "#F07C8E", safe = "#4CCE9F", warn = "#E8BA72",
        ),
        p(
            id = "slate", name = "远山夜幕", dark = true,
            bg = "#11131C", surface = "#181C29", raised = "#212738",
            heroStart = "#1C243A", heroEnd = "#161A28",
            text = "#E8ECFA", secondary = "#BDC5DE", muted = "#8C96B3",
            border = "#2C344A", borderStrong = "#3B4662",
            accent = "#82A8F5", accentSoft = "#9EBCF8", onAccent = "#0E1423",
            danger = "#F07A8E", safe = "#4ACEA0", warn = "#EBB96E",
        ),
    )

    var current = palettes.first()
        private set

    fun load(context: Context) {
        val id = context.getSharedPreferences("yidong_ui_preferences", Context.MODE_PRIVATE)
            .getString("theme", "blue")
        current = palettes.firstOrNull { it.id == id } ?: palettes.first()
    }

    fun select(context: Context, id: String) {
        current = palettes.firstOrNull { it.id == id } ?: return
        context.getSharedPreferences("yidong_ui_preferences", Context.MODE_PRIVATE)
            .edit().putString("theme", id).apply()
    }

    val dark: Boolean get() = current.dark

    fun alpha(color: Int, alpha: Int) =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )

    /** Soft tinted fill using current accent or an explicit semantic color. */
    fun tint(context: Context, radius: Int = 10, alpha: Int = 0x16, baseColor: Int = current.accent) =
        GradientDrawable().apply {
            setColor(alpha(baseColor, alpha))
            cornerRadius = radius * context.resources.displayMetrics.density
        }

    /** Primary action button gradient. */
    fun accentGradient(context: Context, radius: Int = 16) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(current.accent, blend(current.accent, current.accentSoft, 0.42f)),
    ).apply { cornerRadius = radius * context.resources.displayMetrics.density }

    /** Architectural tonal hero card surface with refined hairline edge. */
    fun heroBackground(context: Context, radius: Int = 22): GradientDrawable {
        val c = current
        return GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(c.heroStart, c.heroEnd),
        ).apply {
            cornerRadius = radius * context.resources.displayMetrics.density
            val strokeColor = if (dark) alpha(c.accent, 0x2C) else alpha(c.borderStrong, 0x60)
            setStroke(context.resources.displayMetrics.density.toInt().coerceAtLeast(1), strokeColor)
        }
    }

    fun color(context: Context, id: Int): Int {
        val c = current
        return when (id) {
            R.color.yidong_background -> c.bg
            R.color.yidong_surface -> c.surface
            R.color.yidong_surface_raised -> c.raised
            R.color.yidong_text_primary -> c.text
            R.color.yidong_text_secondary -> c.secondary
            R.color.yidong_text_muted -> c.muted
            R.color.yidong_stroke -> c.border
            R.color.yidong_stroke_strong -> c.borderStrong
            R.color.yidong_button, R.color.yidong_accent_soft, R.color.yidong_badge_bg -> c.accent
            R.color.yidong_danger, R.color.yidong_hero_up -> c.danger
            R.color.yidong_safe, R.color.yidong_hero_down -> c.safe
            R.color.yidong_warn -> c.warn
            R.color.yidong_hero_text -> c.text
            R.color.yidong_hero_muted -> c.muted
            R.color.yidong_cyan -> c.accent
            else -> context.getColor(id)
        }
    }

    fun shape(
        context: Context,
        fill: Int = R.color.yidong_surface,
        radius: Int = 20,
        border: Boolean = true,
        strokeColor: Int? = null,
    ): GradientDrawable {
        val c = current
        return GradientDrawable().apply {
            setColor(color(context, fill))
            cornerRadius = radius * context.resources.displayMetrics.density
            if (border) {
                val sc = strokeColor ?: if (dark) alpha(c.border, 0x80) else alpha(c.border, 0x60)
                setStroke(context.resources.displayMetrics.density.toInt().coerceAtLeast(1), sc)
            }
        }
    }
}
