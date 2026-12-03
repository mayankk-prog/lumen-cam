package com.sachin.lumina.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

const val ACCENT = 0xFFFFC83D.toInt()
const val PANEL_BG = 0x99000000.toInt()
const val CHIP_BG = 0x55000000.toInt()

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

fun roundBg(color: Int, radiusPx: Float, strokeColor: Int = 0, strokePx: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusPx
        if (strokePx > 0) setStroke(strokePx, strokeColor)
    }

fun Context.chip(text: String, selected: Boolean = false, sizeSp: Float = 13f): TextView =
    TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(6), dp(12), dp(6))
        minHeight = dp(32)
        styleChip(this, selected)
    }

fun styleChip(tv: TextView, selected: Boolean) {
    val ctx = tv.context
    tv.setTextColor(if (selected) Color.BLACK else Color.WHITE)
    tv.background = roundBg(if (selected) ACCENT else CHIP_BG, ctx.dp(18).toFloat())
}

fun Context.hScroll(content: LinearLayout): HorizontalScrollView =
    HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

fun Context.row(): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

fun lp(w: Int, h: Int, weight: Float = 0f): LinearLayout.LayoutParams = LinearLayout.LayoutParams(w, h, weight)

/** Big round shutter button. White ring + white disc for photo, red disc for video, red square while recording. */
class ShutterView(ctx: Context) : View(ctx) {
    var video = false
        set(v) { field = v; invalidate() }
    var recording = false
        set(v) { field = v; invalidate() }
    var busy = false
        set(v) { field = v; invalidate() }
    var shaky = false
        set(v) { if (field != v) { field = v; invalidate() } }

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = ctx.dp(4).toFloat()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy) - ring.strokeWidth
        ring.color = if (shaky && !recording && !video) 0xFFFF8A65.toInt() else Color.WHITE
        c.drawCircle(cx, cy, r, ring)
        fill.color = when {
            busy -> 0xFF888888.toInt()
            video -> 0xFFE53935.toInt()
            else -> Color.WHITE
        }
        if (recording) {
            val s = r * 0.5f
            rect.set(cx - s, cy - s, cx + s, cy + s)
            c.drawRoundRect(rect, s * 0.25f, s * 0.25f, fill)
        } else {
            c.drawCircle(cx, cy, r - context.dp(7), fill)
        }
    }
}

/** Rule-of-thirds grid. */
class GridView(ctx: Context) : View(ctx) {
    private val p = Paint().apply { color = 0x66FFFFFF; strokeWidth = 2f }
    override fun onDraw(c: Canvas) {
        for (i in 1..2) {
            c.drawLine(width * i / 3f, 0f, width * i / 3f, height.toFloat(), p)
            c.drawLine(0f, height * i / 3f, width.toFloat(), height * i / 3f, p)
        }
    }
}

/**
 * One tab per parameter + one slider (or a row of choices) for the selected parameter.
 * Used for the Tune panel and for Pro manual controls.
 */
class SliderPanel(ctx: Context) : LinearLayout(ctx) {

    class Param(
        val key: String,
        val label: String,
        val min: Float,
        val max: Float,
        val def: Float,
        var value: Float = def,
        val steps: Int = 0,                         // >0: discrete positions (min..max in 'steps' increments of 1)
        val fmt: (Float) -> String = { "%.2f".format(it) },
        val supportsAuto: Boolean = false,
        var auto: Boolean = supportsAuto,
        val choices: List<String>? = null,
    )

    var onChange: (Param) -> Unit = {}

    private var params: List<Param> = emptyList()
    private var sel = 0
    private val tabRow = ctx.row()
    private val valueText = TextView(ctx)
    private val seek = SeekBar(ctx)
    private val autoChip = ctx.chip("AUTO", true, 12f)
    private val resetChip = ctx.chip("RESET", false, 12f)
    private val choiceRow = ctx.row()
    private val choiceScroll = ctx.hScroll(choiceRow)
    private var updating = false

    init {
        orientation = VERTICAL
        addView(ctx.hScroll(tabRow), lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val sliderLine = ctx.row()
        valueText.setTextColor(Color.WHITE)
        valueText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        valueText.minWidth = ctx.dp(64)
        valueText.gravity = Gravity.CENTER
        seek.progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
        seek.thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
        sliderLine.addView(valueText, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        sliderLine.addView(seek, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sliderLine.addView(autoChip, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = ctx.dp(6) })
        sliderLine.addView(resetChip)
        addView(sliderLine, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.topMargin = ctx.dp(6) })
        addView(choiceScroll, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.topMargin = ctx.dp(6) })

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, progress: Int, fromUser: Boolean) {
                if (updating || !fromUser) return
                val p = params.getOrNull(sel) ?: return
                p.value = if (p.steps > 0) p.min + progress else p.min + (p.max - p.min) * progress / 1000f
                if (p.supportsAuto) p.auto = false
                refreshValue(p)
                onChange(p)
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        autoChip.setOnClickListener {
            val p = params.getOrNull(sel) ?: return@setOnClickListener
            p.auto = !p.auto
            refresh()
            onChange(p)
        }
        resetChip.setOnClickListener {
            val p = params.getOrNull(sel) ?: return@setOnClickListener
            p.value = p.def
            if (p.supportsAuto) p.auto = true
            refresh()
            onChange(p)
        }
    }

    fun setParams(list: List<Param>, select: Int = 0) {
        params = list
        sel = select.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        rebuildTabs()
        refresh()
    }

    fun find(key: String): Param? = params.firstOrNull { it.key == key }

    private fun rebuildTabs() {
        tabRow.removeAllViews()
        params.forEachIndexed { i, p ->
            val c = context.chip(p.label, i == sel, 12f)
            c.setOnClickListener { sel = i; rebuildTabs(); refresh() }
            tabRow.addView(c, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = context.dp(6) })
        }
    }

    fun refresh() {
        val p = params.getOrNull(sel) ?: return
        val isChoice = p.choices != null
        seek.visibility = if (isChoice) GONE else VISIBLE
        valueText.visibility = if (isChoice) GONE else VISIBLE
        choiceScroll.visibility = if (isChoice) VISIBLE else GONE
        autoChip.visibility = if (p.supportsAuto && !isChoice) VISIBLE else GONE
        resetChip.visibility = if (isChoice) GONE else VISIBLE
        if (isChoice) {
            choiceRow.removeAllViews()
            p.choices!!.forEachIndexed { i, name ->
                val c = context.chip(name, i == p.value.roundToInt(), 12f)
                c.setOnClickListener { p.value = i.toFloat(); refresh(); onChange(p) }
                choiceRow.addView(c, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = context.dp(6) })
            }
            return
        }
        updating = true
        if (p.steps > 0) {
            seek.max = p.steps
            seek.progress = (p.value - p.min).roundToInt()
        } else {
            seek.max = 1000
            seek.progress = ((p.value - p.min) / (p.max - p.min) * 1000f).roundToInt()
        }
        updating = false
        styleChip(autoChip, p.auto)
        seek.alpha = if (p.supportsAuto && p.auto) 0.45f else 1f
        refreshValue(p)
    }

    private fun refreshValue(p: Param) {
        valueText.text = if (p.supportsAuto && p.auto) "Auto" else p.fmt(p.value)
    }
}

/** Horizon line: appears when the phone is nearly level and turns yellow when it is. */
class LevelView(ctx: Context) : View(ctx) {
    var roll = 0f
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = ctx.dp(2).toFloat(); strokeCap = Paint.Cap.ROUND }

    override fun onDraw(c: Canvas) {
        val a = Math.abs(roll)
        if (a > 12f) return
        val level = a < 1.2f
        p.color = if (level) ACCENT else 0x99FFFFFF.toInt()
        val half = context.dp(if (level) 70 else 46).toFloat()
        c.save()
        c.rotate(-roll, width / 2f, height / 2f)
        c.drawLine(width / 2f - half, height / 2f, width / 2f + half, height / 2f, p)
        c.restore()
        if (level) {
            val y = height / 2f
            c.drawLine(width / 2f - half - context.dp(14), y, width / 2f - half - context.dp(4), y, p)
            c.drawLine(width / 2f + half + context.dp(4), y, width / 2f + half + context.dp(14), y, p)
        }
    }
}
