package com.sofabili.tv

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.DefaultTimeBar

/** The colours of a button or row the remote is on, in the player. */
const val FOCUS = 0xFFF1F1F1.toInt()
const val ON_FOCUS = 0xFF101114.toInt()

/** A button of the player. Without an [icon] it has the character [sign], or its name written on it. [group] is 0 for left, 1 for middle, 2 for right. */
data class Control(val id: String, val icon: Int, val name: String, val group: Int, val on: Boolean = false, val sign: String = "")

/** The bottom of the player: the progress bar with one row of buttons under it. Keys are handled by the player. */
@UnstableApi
class Controls(c: Context) : LinearLayout(c) {
    private var items = emptyList<Control>()
    private var views = emptyList<View>()
    val bar = DefaultTimeBar(c).apply { setPlayedColor(PINK); setScrubberColor(Color.WHITE); setUnplayedColor(0x59FFFFFF); setBufferedColor(0x80FFFFFF.toInt()); isFocusable = false }
    val time = c.label(14f, Color.WHITE)
    val note = c.label(14f, Color.WHITE)
    val length = c.label(14f, 0xFFE3E5E7.toInt())
    private val groups = listOf(Gravity.START, Gravity.CENTER_HORIZONTAL, Gravity.END).map { it to LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; isBaselineAligned = false } }
    private val row = FrameLayout(c).apply { groups.forEach { (side, g) -> addView(g, FrameLayout.LayoutParams(-2, -1, side)) } }
    /** The name of the button the remote is on. */
    private val name = c.label(13f, Color.WHITE)
    private val names = FrameLayout(c).apply { addView(name, FrameLayout.LayoutParams(-2, -2)) }
    val more = c.label(12f, 0xFFB0B4BA.toInt()).apply { gravity = Gravity.CENTER }

    /** The button the remote is on, or null while it is on the progress bar. */
    var at: String? = null
        set(v) { if (field != v) { field = v; paint() } }

    /** While winding only the bar stays. */
    var winding = false
        set(v) { field = v; for (x in listOf(row, names, more)) x.visibility = if (v) INVISIBLE else VISIBLE }

    init {
        orientation = VERTICAL
        background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xE6000000.toInt(), 0xA0000000.toInt(), 0))
        setPadding(c.dp(36), c.dp(40), c.dp(36), c.dp(12))
        addView(c.threeParts(time, note, length), LayoutParams(-1, -2))
        // The bar keeps room for its marker at both ends.
        addView(bar, LayoutParams(-1, c.dp(26)).apply { marginStart = -c.dp(6); marginEnd = -c.dp(6) })
        addView(row, LayoutParams(-1, c.dp(44)).apply { topMargin = c.dp(2) })
        addView(names, LayoutParams(-1, c.dp(21)).apply { topMargin = c.dp(5) })
        addView(more, LayoutParams(-1, -2))
    }

    fun set(list: List<Control>) {
        if (list == items) return
        val same = list.map { it.id to it.name } == items.map { it.id to it.name }
        items = list
        if (at != null && list.none { it.id == at }) at = "play"
        if (!same) {
            groups.forEach { it.second.removeAllViews() }
            views = list.map { v ->
                val size = context.dp(if (v.id == "play") 44 else 36)
                val view = if (v.sign.isNotEmpty()) context.label(16f, Color.WHITE).apply { text = v.sign; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER }
                    else if (v.icon == 0) context.label(14f, Color.WHITE).apply { text = v.name; gravity = Gravity.CENTER; maxWidth = context.dp(150); setPadding(context.dp(16), 0, context.dp(16), 0) }
                    else ImageView(context).apply { val p = context.dp(if (v.id == "play") 10 else 8); setPadding(p, p, p, p) }
                view.contentDescription = v.name
                val g = groups[v.group].second
                g.addView(view, LayoutParams(if (v.icon == 0 && v.sign.isEmpty()) -2 else size, size).apply { if (g.childCount > 0) marginStart = context.dp(8) })
                view
            }
        }
        paint()
    }

    fun has(id: String) = items.any { it.id == id }

    fun move(by: Int) {
        val n = items.indexOfFirst { it.id == at }
        at = items[(n + by).coerceIn(items.indices)].id
    }

    private fun paint() {
        if (at == null) bar.showScrubber() else bar.hideScrubber(false)
        name.text = ""
        items.forEachIndexed { i, v ->
            val view = views[i]
            val f = v.id == at
            view.background = rounded(if (f) FOCUS else 0x40FFFFFF, context.dp(22).toFloat())
            val ink = if (v.on) (if (f) 0xFFE0446F.toInt() else PINK) else if (f) ON_FOCUS else Color.WHITE
            if (view is TextView) view.setTextColor(ink) else (view as ImageView).run { setImageResource(v.icon); setColorFilter(ink) }
            if (f && (v.icon != 0 || v.sign.isNotEmpty())) {
                name.text = v.name
                name.post { place(view) }
            }
        }
    }

    /** Under the middle of its button, as far as the edges allow. */
    private fun place(view: View) {
        val wide = name.paint.measureText(name.text.toString())
        val middle = (view.parent as View).left + view.left + view.width / 2f
        name.translationX = (middle - wide / 2).coerceIn(0f, maxOf(0f, names.width - wide))
    }
}

/** One line with something on the left, in the middle and on the right. */
fun Context.threeParts(left: TextView, middle: TextView, right: TextView) = LinearLayout(this).apply {
    addView(left, LinearLayout.LayoutParams(0, -2, 1f))
    addView(middle, LinearLayout.LayoutParams(-2, -2))
    addView(right.apply { gravity = Gravity.END }, LinearLayout.LayoutParams(0, -2, 1f))
}
