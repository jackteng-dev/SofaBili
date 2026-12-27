package com.sofabili.tv

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView

const val SIDE = 340
const val SIDE_BACK = 0xFF16171A.toInt()

/** A line of the settings. [mark] is at the right end: an arrow, a tick, or on and off. */
class Row(val name: String, val value: String = "", val mark: String = "", val on: Boolean = false, val press: () -> Unit)

/** The settings of a player, in a column on the right. A line can open another page on top; back returns to the one before. */
class SidePanel(c: Context, private val closed: () -> Unit) : LinearLayout(c) {
    private class Page(val title: String, var at: Int, val rows: () -> List<Row>)
    private val pages = ArrayList<Page>()
    private val title = c.label(18f, Color.WHITE).apply { typeface = Typeface.DEFAULT_BOLD }
    private val box = LinearLayout(c).apply { orientation = VERTICAL; setPadding(c.dp(16), 0, c.dp(16), c.dp(16)) }
    val isOpen get() = visibility == View.VISIBLE

    init {
        orientation = VERTICAL
        setBackgroundColor(SIDE_BACK)
        visibility = View.GONE
        addView(title, LayoutParams(-1, -2).apply { setMargins(c.dp(18), c.dp(22), c.dp(16), c.dp(14)) })
        addView(ScrollView(c).apply { isFocusable = false; isVerticalScrollBarEnabled = false; addView(box) }, LayoutParams(-1, 0, 1f))
    }

    fun open(title: String, rows: () -> List<Row>) { pages.clear(); visibility = View.VISIBLE; push(title, rows = rows) }
    fun push(title: String, at: Int = 0, rows: () -> List<Row>) { pages += Page(title, at, rows); show() }

    /** A line that opens the list of [options]. */
    fun <T> choice(name: String, options: List<Pair<String, T>>, current: T, pick: (T) -> Unit): Row {
        val n = options.indexOfFirst { it.second == current }
        return Row(name, options.getOrNull(n)?.first.orEmpty(), "›") {
            push(name, maxOf(0, n)) { options.mapIndexed { i, (text, value) -> Row(text, mark = if (i == n) "✓" else "") { if (i != n) pick(value); if (isOpen) back() } } }
        }
    }
    fun switch(name: String, on: Boolean, set: (Boolean) -> Unit) = Row(name, mark = if (on) "開" else "關", on = on) { set(!on) }

    fun danmakuRows(view: DanmakuView, prefs: SharedPreferences, changed: () -> Unit = {}) = listOf(
        switch("顯示彈幕", view.on) { view.on = it; prefs.edit().putBoolean("danmaku", it).apply(); changed() },
        choice("彈幕範圍", listOf("上方 1/4" to 0.25f, "半個畫面" to 0.5f, "整個畫面" to 0.85f), view.area) { view.area = it; prefs.edit().putFloat("area", it).apply() },
        choice("彈幕大小", listOf("小" to 14f, "中" to 18f, "大" to 23f), view.textSize) { view.textSize = it; prefs.edit().putFloat("size", it).apply() })

    /** Without telling anyone; the back key goes through [back]. */
    fun close() { visibility = View.GONE }

    private fun back() {
        pages.removeAt(pages.size - 1)
        if (pages.isEmpty()) { close(); closed() } else show()
    }

    private fun show() {
        val c = context
        val page = pages.last()
        title.text = page.title
        box.removeAllViews()
        val rows = page.rows()
        rows.forEachIndexed { i, r ->
            val name = c.label(15f, Color.WHITE).apply { text = r.name }
            val value = c.label(12f, 0xFF9095A0.toInt()).apply { text = r.value; visibility = if (r.value.isEmpty()) View.GONE else View.VISIBLE }
            val mark = c.label(if (r.mark == "›") 20f else 15f, Color.WHITE).apply { text = r.mark }
            box.addView(LinearLayout(c).apply {
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true; isClickable = true
                setPadding(c.dp(16), 0, c.dp(16), 0)
                addView(LinearLayout(c).apply { orientation = VERTICAL; addView(name); addView(value, LayoutParams(-1, -2).apply { topMargin = c.dp(4) }) }, LayoutParams(0, -2, 1f))
                addView(mark, LayoutParams(-2, -2).apply { marginStart = c.dp(10) })
                fun paint(f: Boolean) {
                    background = rounded(if (f) FOCUS else 0xFF27292E.toInt(), c.dp(8).toFloat())
                    name.setTextColor(if (f) ON_FOCUS else Color.WHITE)
                    value.setTextColor(if (f) 0xFF55585E.toInt() else 0xFF9095A0.toInt())
                    mark.setTextColor(if (r.on) (if (f) 0xFFE0446F.toInt() else PINK) else if (f) ON_FOCUS else 0xFFB0B4BA.toInt())
                }
                paint(false)
                setOnFocusChangeListener { _, f -> paint(f) }
                setOnClickListener { page.at = i; r.press(); if (isOpen && pages.lastOrNull() === page) show() }
            }, LayoutParams(-1, c.dp(52)).apply { bottomMargin = c.dp(6) })
        }
        box.getChildAt(page.at.coerceIn(0, rows.size - 1)).requestFocus()
    }

    /** Returns false for keys the lines deal with themselves. */
    fun key(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        val n = box.indexOfChild(box.focusedChild)
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> if (down && n > 0) box.getChildAt(n - 1).requestFocus()
            KeyEvent.KEYCODE_DPAD_DOWN -> if (down && n < box.childCount - 1) box.getChildAt(n + 1).requestFocus()
            KeyEvent.KEYCODE_DPAD_RIGHT -> Unit
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_DPAD_LEFT -> if (down && e.repeatCount == 0) back()
            else -> return false
        }
        return true
    }
}

fun DanmakuView.restore(prefs: SharedPreferences) {
    on = prefs.getBoolean("danmaku", true); area = prefs.getFloat("area", 0.5f); textSize = prefs.getFloat("size", 18f)
}
