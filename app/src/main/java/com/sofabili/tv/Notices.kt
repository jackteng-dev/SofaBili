package com.sofabili.tv

import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import coil.transform.CircleCropTransformation

/** Replies, mentions, likes and system notices, one per row, or uploaders, three per row. OK opens the uploader, the video it is about, or the whole text. */
class NoticeList(c: Context, private val loadMore: () -> Unit) : RecyclerView(c) {
    private val items = ArrayList<Notice>()
    private val opened = HashSet<Long>()
    val size get() = items.size
    private val people get() = items.firstOrNull()?.mid ?: 0L != 0L

    init {
        layoutManager = GridLayoutManager(c, COLUMNS).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (people) 1 else COLUMNS
            }
        }
        adapter = Rows()
        itemAnimator = null
        isFocusable = false
        clipToPadding = false
        setPadding(c.dp(14), c.dp(10), c.dp(16), c.dp(24))
    }

    fun clear() { items.clear(); opened.clear(); adapter!!.notifyDataSetChanged() }
    fun add(more: List<Notice>) {
        val seen = items.mapTo(HashSet()) { it.id }
        val new = more.filter { seen.add(it.id) }
        items += new
        adapter!!.notifyItemRangeInserted(items.size - new.size, new.size)
    }
    fun first() = (layoutManager as LinearLayoutManager).run { findViewByPosition(findFirstVisibleItemPosition()) }
    /** Handles Down on [v] where nothing is right below it; otherwise returns false. */
    fun down(v: android.view.View): Boolean {
        val n = if (people) COLUMNS else 1
        val at = getChildAdapterPosition(v); val last = items.size - 1
        if (at + n <= last) return false
        // A shorter last row: go to its end. In the last row, wait for more instead of leaving the list.
        if (at / n < last / n) return layoutManager!!.findViewByPosition(last)?.requestFocus() == true
        loadMore()
        return true
    }

    private inner class Row(val box: LinearLayout) : ViewHolder(box) {
        val face = ImageView(context)
        val head = context.label(12f, GRAY)
        val text = context.label(15f, INK).apply { setLineSpacing(0f, 1.15f) }
        val quote = context.label(12f, LIGHT)
        val time = context.label(11f, LIGHT)
        val cover = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    }

    private inner class Rows : Adapter<Row>() {
        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Row {
            val c = context
            val h = Row(LinearLayout(c).apply {
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true; isClickable = true
                setPadding(c.dp(14), c.dp(12), c.dp(14), c.dp(12))
                layoutParams = LayoutParams(-1, -2).apply { bottomMargin = c.dp(8); marginEnd = c.dp(8) }
            })
            h.box.addView(h.face, LinearLayout.LayoutParams(c.dp(38), c.dp(38)).apply { marginEnd = c.dp(12) })
            h.box.addView(LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                addView(h.head)
                fun under(v: android.view.View) = addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = c.dp(6) })
                under(h.text); under(h.quote); under(h.time)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            h.box.addView(h.cover, LinearLayout.LayoutParams(c.dp(96), c.dp(60)).apply { marginStart = c.dp(12) })
            h.box.setOnFocusChangeListener { _, f -> paint(h, f) }
            h.box.setOnClickListener { items.getOrNull(h.bindingAdapterPosition)?.let { open(it, h) } }
            return h
        }

        private fun paint(h: Row, f: Boolean) { h.box.background = rounded(CARD, context.dp(6).toFloat(), if (f) context.dp(3) else 0, PINK) }

        private fun open(n: Notice, h: Row) = when {
            n.mid != 0L -> OwnerActivity.open(context, n.mid)
            n.bvid.isNotEmpty() -> PlayerActivity.open(context, Video(n.bvid, 0, n.title, n.cover, 0, "", 0, 0, 0))
            n.id in opened || h.text.layout?.run { getEllipsisCount(lineCount - 1) > 0 } == true -> {
                if (!opened.remove(n.id)) opened += n.id
                h.text.maxLines = if (n.id in opened) Int.MAX_VALUE else LINES
            }
            else -> if (n.name.isEmpty()) Unit else Toast.makeText(context, "這則不是影片，請在手機上查看", Toast.LENGTH_SHORT).show()
        }

        override fun onBindViewHolder(h: Row, position: Int) {
            val n = items[position]
            fun fill(v: android.widget.TextView, s: String) { v.text = s; v.visibility = if (s.isEmpty()) GONE else VISIBLE }
            paint(h, h.box.isFocused)
            h.face.visibility = if (n.face.isEmpty()) GONE else VISIBLE
            if (n.face.isEmpty()) h.face.dispose() else h.face.load(n.face + "@96w_96h_1c.webp") { transformations(CircleCropTransformation()) }
            fill(h.head, listOf(n.name, n.action).filter { it.isNotEmpty() }.joinToString("　"))
            h.text.maxLines = if (n.mid != 0L) 1 else if (n.id in opened) Int.MAX_VALUE else LINES
            fill(h.text, n.text); fill(h.quote, n.quote); fill(h.time, n.time)
            h.cover.visibility = if (n.cover.isEmpty()) GONE else VISIBLE
            if (n.cover.isEmpty()) h.cover.dispose() else h.cover.load(n.cover + "@240w_150h_1c.webp")
            if (position >= itemCount - 5) post { loadMore() }
        }
    }
    private companion object { const val LINES = 3; const val COLUMNS = 3 }
}
