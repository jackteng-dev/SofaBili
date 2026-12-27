package com.sofabili.tv

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Videos like the one playing, in one row over the bottom of the picture. */
class RelatedView(c: Context, private val scope: CoroutineScope, private val closed: () -> Unit) : LinearLayout(c) {
    private companion object { const val CARD_WIDTH = 212 }
    private var items = emptyList<Video>()
    private var loaded = ""
    private var job: Job? = null
    private val title = c.label(14f, 0xFFE3E5E7.toInt(), 2)
    private val list = RecyclerView(c)
    /** The selected card. Kept here because holding a key outruns the list, which then loses its focus. */
    private var at = 0
    private var movedAt = 0L
    val isOpen get() = visibility == View.VISIBLE

    init {
        orientation = VERTICAL
        setBackgroundColor(0xE6101114.toInt())
        clipChildren = false
        visibility = View.GONE
        addView(title, LayoutParams(-1, -2).apply { setMargins(c.dp(32), c.dp(14), c.dp(32), c.dp(2)) })
        list.apply {
            layoutManager = LinearLayoutManager(c, RecyclerView.HORIZONTAL, false)
            adapter = Cards()
            itemAnimator = null
            isFocusable = false
            clipToPadding = false; clipChildren = false
            setPadding(c.dp(27), c.dp(8), c.dp(27), c.dp(14))
        }
        addView(list, LayoutParams(-1, c.dp(222)))
    }

    fun open(bvid: String) {
        visibility = View.VISIBLE
        if (loaded == bvid) { focusFirst(); return }
        items = emptyList(); list.adapter!!.notifyDataSetChanged()
        load(bvid)
    }

    private fun load(bvid: String) {
        title.text = "載入中…"
        job?.cancel()
        job = scope.launch {
            try {
                items = Api.related(bvid); loaded = bvid
                title.text = if (items.isEmpty()) "這部影片沒有相關影片" else "相關影片"
                list.adapter!!.notifyDataSetChanged(); list.scrollToPosition(0)
                focusFirst()
            } catch (e: CancellationException) { throw e } catch (e: Exception) { title.text = "${explain(e)}，請按返回後再試一次" }
        }
    }

    private fun focusFirst() = list.post {
        val n = (list.layoutManager as LinearLayoutManager).findFirstCompletelyVisibleItemPosition()
        if (isOpen && n >= 0) focus(n)
    }

    private fun card(n: Int) = list.findViewHolderForAdapterPosition(n)?.itemView

    private fun focus(n: Int) {
        if (card(n) == null) {
            // Not drawn yet: move the row there at once instead of waiting for the animation.
            list.stopScroll()
            val step = context.dp(CARD_WIDTH + 10) * if (n < (list.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()) -1 else 1
            var tries = items.size
            while (card(n) == null && tries-- > 0) list.scrollBy(step, 0)
        }
        if (card(n)?.requestFocus() == true) at = n
    }

    /** One card to the side; a held key moves at a pace the eye and the list can follow. */
    private fun move(by: Int, e: KeyEvent) {
        if (items.isEmpty() || e.repeatCount > 0 && e.eventTime - movedAt < 100) return
        movedAt = e.eventTime
        focus((at + by).coerceIn(items.indices))
    }

    private fun close() { job?.cancel(); visibility = View.GONE; closed() }

    /** Returns false for keys the cards deal with themselves. */
    fun key(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MENU -> if (down && e.repeatCount == 0) close()
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> Unit
            KeyEvent.KEYCODE_DPAD_LEFT -> if (down) move(-1, e)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) move(1, e)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> return list.focusedChild == null
            else -> return false
        }
        return true
    }

    private inner class Cards : RecyclerView.Adapter<Cards.Cell>() {
        inner class Cell(val card: VideoCard) : RecyclerView.ViewHolder(card)
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = Cell(VideoCard(context).apply {
            layoutParams = RecyclerView.LayoutParams(context.dp(CARD_WIDTH), -2).apply { setMargins(context.dp(5), context.dp(5), context.dp(5), context.dp(5)) }
        })
        override fun onBindViewHolder(h: Cell, position: Int) = h.card.bind(items[position])
    }
}
