package com.sofabili.tv

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load

/** The episodes of a season or the parts of a video with their pictures, in a column on the right. */
class PartsView(c: Context, private val closed: () -> Unit, private val pick: (Int) -> Unit) : LinearLayout(c) {
    private companion object { const val ROW = 72 }
    private var items = emptyList<Part>()
    private var current = 0
    /** The selected one. Kept here because holding a key outruns the list, which then loses its focus. */
    private var at = 0
    private var numbered = false
    private val title = c.label(18f, Color.WHITE).apply { typeface = Typeface.DEFAULT_BOLD }
    private val lines = LinearLayoutManager(c)
    private val list = RecyclerView(c)
    val isOpen get() = visibility == View.VISIBLE

    init {
        orientation = VERTICAL
        setBackgroundColor(SIDE_BACK)
        visibility = View.GONE
        addView(title, LayoutParams(-1, -2).apply { setMargins(c.dp(18), c.dp(22), c.dp(16), c.dp(14)) })
        list.apply {
            layoutManager = lines
            adapter = Cells()
            itemAnimator = null
            isFocusable = false
            clipToPadding = false
            setPadding(c.dp(16), 0, c.dp(16), c.dp(16))
        }
        addView(list, LayoutParams(-1, 0, 1f))
    }

    /** [numbered] puts P1, P2 … before the names, for the parts of a video. */
    fun open(parts: List<Part>, playing: Int, numbered: Boolean) {
        items = parts; current = playing; at = playing; this.numbered = numbered
        title.text = "選集　${playing + 1}/${parts.size}"
        list.adapter!!.notifyDataSetChanged()
        visibility = View.VISIBLE
        lines.scrollToPositionWithOffset(playing, context.dp(ROW * 2))
        list.post { list.findViewHolderForAdapterPosition(playing)?.itemView?.requestFocus() }
    }

    private fun focus(n: Int) {
        at = n
        val v = list.findViewHolderForAdapterPosition(n)?.itemView
        if (v != null && v.top >= 0 && v.bottom <= list.height) { v.requestFocus(); return }
        lines.scrollToPositionWithOffset(n, if (n > lines.findFirstVisibleItemPosition()) list.height - context.dp(ROW * 2) else context.dp(ROW))
        list.post { list.findViewHolderForAdapterPosition(at)?.itemView?.requestFocus() }
    }

    fun close() { visibility = View.GONE }

    /** Returns false for keys the cells deal with themselves. */
    fun key(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        fun go(n: Int) { if (down && items.isNotEmpty()) focus(n.coerceIn(items.indices)) }
        when (e.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_DPAD_LEFT -> if (down && e.repeatCount == 0) { close(); closed() }
            KeyEvent.KEYCODE_DPAD_UP -> go(at - 1)
            KeyEvent.KEYCODE_DPAD_DOWN -> go(at + 1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> Unit
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> return list.focusedChild == null
            else -> return false
        }
        return true
    }

    private inner class Cell(val root: LinearLayout, val image: ImageView, val name: TextView, val foot: TextView) : RecyclerView.ViewHolder(root)

    private inner class Cells : RecyclerView.Adapter<Cell>() {
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Cell {
            val c = context
            val image = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = rounded(0xFF31343A.toInt(), c.dp(5).toFloat()); clipToOutline = true }
            val name = c.label(14f, Color.WHITE, 2).apply { setLineSpacing(0f, 1.15f) }
            val foot = c.label(12f, 0xFF9095A0.toInt())
            val h = Cell(LinearLayout(c).apply {
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true; isClickable = true
                setPadding(c.dp(6), 0, c.dp(12), 0)
                addView(image, LayoutParams(c.dp(96), c.dp(54)))
                addView(LinearLayout(c).apply { orientation = VERTICAL; addView(name); addView(foot, LayoutParams(-1, -2).apply { topMargin = c.dp(5) }) }, LayoutParams(0, -2, 1f).apply { marginStart = c.dp(12) })
                layoutParams = RecyclerView.LayoutParams(-1, c.dp(ROW - 6)).apply { bottomMargin = c.dp(6) }
            }, image, name, foot)
            h.root.setOnFocusChangeListener { _, _ -> paint(h) }
            h.root.setOnClickListener { val n = h.bindingAdapterPosition; if (n >= 0) pick(n) }
            return h
        }
        override fun onBindViewHolder(h: Cell, position: Int) {
            val p = items[position]
            h.name.text = if (numbered) "P${position + 1}　${p.title}" else p.title
            h.foot.text = listOf(if (position == current) "▶ 播放中" else "", if (p.duration > 0) clock(p.duration) else "", p.badge).filter { it.isNotEmpty() }.joinToString("　")
            // Few videos have pictures of their parts.
            h.image.visibility = if (items.all { it.cover.isEmpty() }) View.GONE else View.VISIBLE
            if (p.cover.isEmpty()) { h.image.dispose(); h.image.setImageDrawable(null) } else h.image.load(p.cover + "@288w_162h_1c.webp")
            paint(h)
        }
        private fun paint(h: Cell) {
            val f = h.root.isFocused
            val playing = h.bindingAdapterPosition == current
            h.root.background = rounded(if (f) FOCUS else if (playing) 0xFF33353B.toInt() else 0, context.dp(8).toFloat())
            h.name.setTextColor(if (f) ON_FOCUS else Color.WHITE)
            h.foot.setTextColor(if (playing) (if (f) 0xFFE0446F.toInt() else PINK) else if (f) 0xFF55585E.toInt() else 0xFF9095A0.toInt())
        }
    }
}
