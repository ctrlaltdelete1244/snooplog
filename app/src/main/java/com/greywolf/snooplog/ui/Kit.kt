package com.greywolf.snooplog.ui

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import com.greywolf.snooplog.core.Level
import kotlin.math.roundToInt

/** Snooplog's look: true black, one accent (signal green), level colours for log lines. */
object Kit {
    const val BG = 0xFF000000.toInt()
    const val CARD = 0xFF15171A.toInt()
    const val CARD_HI = 0xFF1F2226.toInt()
    const val LINE = 0xFF2A2E33.toInt()
    const val TEXT = 0xFFF1F3F4.toInt()
    const val DIM = 0xFF9AA0A6.toInt()
    const val FAINT = 0xFF5F6368.toInt()
    const val ACCENT = 0xFF3DDC84.toInt()
    const val ACCENT_INK = 0xFF04150B.toInt()
    const val WARN = 0xFFFFC857.toInt()
    const val DANGER = 0xFFFF6B6B.toInt()

    fun levelColor(l: Level?): Int = when (l) {
        Level.V -> 0xFF80868B.toInt()
        Level.D -> 0xFF6CB6FF.toInt()
        Level.I -> 0xFFE8EAED.toInt()
        Level.W -> 0xFFFFC857.toInt()
        Level.E -> 0xFFFF6B6B.toInt()
        Level.F -> 0xFFFF5CD6.toInt()
        null -> 0xFF5F6368.toInt()
    }

    val MONO: Typeface = Typeface.MONOSPACE
    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun dp(ctx: Context, v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).roundToInt()

    fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

    fun pressable(ctx: Context, color: Int, radiusDp: Float = 26f, stroke: Int = 0, strokeColor: Int = 0) =
        RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), rounded(color, dp(ctx, radiusDp).toFloat(), stroke, strokeColor), null)

    fun text(ctx: Context, s: CharSequence, sizeSp: Float = 14f, color: Int = TEXT, bold: Boolean = false,
             center: Boolean = false, mono: Boolean = false): TextView = TextView(ctx).apply {
        text = s; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        typeface = if (mono) MONO else if (bold) MEDIUM else Typeface.DEFAULT
        if (center) gravity = Gravity.CENTER_HORIZONTAL
        includeFontPadding = false
        setLineSpacing(0f, 1.12f)
    }

    fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, top: Int = 0) =
        LinearLayout.LayoutParams(w, h).apply { topMargin = top }
}

/** ScrollView that turns the watch's rotating bezel/crown into scrolling. */
open class WScroll(ctx: Context) : ScrollView(ctx) {
    init { isFocusable = true; isFocusableInTouchMode = true; isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER }
    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_SCROLL && e.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            val d = -e.getAxisValue(MotionEvent.AXIS_SCROLL) * ViewConfiguration.get(context).scaledVerticalScrollFactor
            smoothScrollBy(0, d.roundToInt()); return true
        }
        return super.onGenericMotionEvent(e)
    }
}

/** ListView with rotary scrolling (for long logs: it recycles rows). */
class WList(ctx: Context) : ListView(ctx) {
    var onRotary: (() -> Unit)? = null
    init {
        isFocusable = true; isFocusableInTouchMode = true; isVerticalScrollBarEnabled = true
        divider = null; dividerHeight = 0; selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        overScrollMode = OVER_SCROLL_NEVER; cacheColorHint = Color.TRANSPARENT
    }
    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_SCROLL && e.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            val d = -e.getAxisValue(MotionEvent.AXIS_SCROLL) * ViewConfiguration.get(context).scaledVerticalScrollFactor
            scrollListBy(d.roundToInt()); onRotary?.invoke(); return true
        }
        return super.onGenericMotionEvent(e)
    }
}

/**
 * Base for every screen: a black, round-friendly scrolling column. Subclasses fill [col] in [build] and may call
 * [rebuild] when their data changes.
 */
abstract class Screen : Activity() {
    lateinit var scroll: WScroll
    lateinit var col: LinearLayout
    val ctx: Context get() = this
    fun dp(v: Float) = Kit.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(Kit.BG)
        scroll = WScroll(this)
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(scroll)
        rebuild()
    }

    override fun onResume() { super.onResume(); scroll.requestFocus() }

    abstract fun build()

    fun rebuild() {
        val y = scroll.scrollY
        col.removeAllViews()
        val w = resources.displayMetrics.widthPixels
        // round screen: generous side padding, room to scroll the last item up to the middle
        col.setPadding((w * 0.11f).toInt(), (w * 0.13f).toInt(), (w * 0.11f).toInt(), (w * 0.24f).toInt())
        build()
        scroll.post { scroll.scrollTo(0, y) }
    }

    fun title(s: String, sub: String? = null) {
        col.addView(Kit.text(this, s, 17f, Kit.TEXT, bold = true, center = true), Kit.lp())
        if (sub != null) col.addView(Kit.text(this, sub, 12f, Kit.DIM, center = true), Kit.lp(top = dp(3f)))
    }

    fun label(s: String) {
        col.addView(Kit.text(this, s.uppercase(), 10.5f, Kit.FAINT, bold = true, center = true).apply { letterSpacing = 0.08f }, Kit.lp(top = dp(14f)))
    }

    fun note(s: CharSequence, color: Int = Kit.DIM, center: Boolean = true, size: Float = 12f): TextView =
        Kit.text(this, s, size, color, center = center).also { col.addView(it, Kit.lp(top = dp(8f))) }

    /** Full-width pill button. primary = accent fill. */
    fun button(s: String, primary: Boolean = false, color: Int = Kit.CARD, textColor: Int = Kit.TEXT,
               sub: String? = null, onClick: (View) -> Unit): LinearLayout =
        pillButton(this, s, primary, color, textColor, sub, onClick).also { col.addView(it, Kit.lp(top = dp(8f))) }

    /** A row with a label on the left and an on/off switch drawn on the right. */
    fun toggle(s: String, on: Boolean, sub: String? = null, onChange: (Boolean) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = Kit.pressable(ctx, Kit.CARD); setPadding(dp(16f), dp(10f), dp(12f), dp(10f)); minimumHeight = dp(48f)
            isClickable = true; setOnClickListener { onChange(!on) }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(Kit.text(this, s, 14f, Kit.TEXT, bold = true))
        if (sub != null) texts.addView(Kit.text(this, sub, 11.5f, Kit.DIM), Kit.lp(top = dp(2f)))
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(SwitchGlyph(this, on), LinearLayout.LayoutParams(dp(34f), dp(20f)).apply { leftMargin = dp(8f) })
        col.addView(row, Kit.lp(top = dp(8f)))
    }

    /** A boxed monospace block (commands, codes). */
    fun codeBox(s: String, size: Float = 11.5f, color: Int = Kit.ACCENT): TextView {
        val t = Kit.text(this, s, size, color, mono = true).apply {
            background = Kit.rounded(Kit.CARD, dp(12f).toFloat(), dp(1f), Kit.LINE)
            setPadding(dp(10f), dp(9f), dp(10f), dp(9f)); setTextIsSelectable(false)
        }
        col.addView(t, Kit.lp(top = dp(8f)))
        return t
    }
}

class SwitchGlyph(ctx: Context, private val on: Boolean) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val w = width.toFloat()
        p.color = if (on) Kit.ACCENT else Kit.LINE
        c.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, p)
        p.color = if (on) Kit.ACCENT_INK else Kit.DIM
        val r = h / 2 - Kit.dp(context, 3f)
        c.drawCircle(if (on) w - h / 2 else h / 2, h / 2, r, p)
    }
}

/** A small round dot (status). */
class Dot(ctx: Context, private val color: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) { p.color = color; c.drawCircle(width / 2f, height / 2f, minOf(width, height) / 2f, p) }
}

fun pillButton(ctx: Context, s: String, primary: Boolean = false, color: Int = Kit.CARD, textColor: Int = Kit.TEXT,
               sub: String? = null, onClick: (View) -> Unit): LinearLayout {
    fun dp(v: Float) = Kit.dp(ctx, v)
    val b = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        background = Kit.pressable(ctx, if (primary) Kit.ACCENT else color)
        setPadding(dp(14f), dp(if (sub != null) 9f else 13f), dp(14f), dp(if (sub != null) 9f else 13f))
        minimumHeight = dp(48f)
        isClickable = true; setOnClickListener(onClick)
    }
    b.addView(Kit.text(ctx, s, 14.5f, if (primary) Kit.ACCENT_INK else textColor, bold = true, center = true).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
    if (sub != null) b.addView(Kit.text(ctx, sub, 11.5f, if (primary) 0xCC04150B.toInt() else Kit.DIM, center = true).apply {
        maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, Kit.lp(top = dp(2f)))
    return b
}
