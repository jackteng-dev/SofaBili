package com.sofabili.tv

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ImageSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.imageLoader
import coil.load
import coil.request.ImageRequest
import coil.transform.CircleCropTransformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The comments of a video, in a column beside the picture. OK on a comment opens its replies. Always dark, like the player. */
class CommentsView(c: Context, private val scope: CoroutineScope, private val onClosed: () -> Unit) : LinearLayout(c) {
    private companion object {
        const val TEXT = 0xFFE9EAED.toInt()
        const val SOFT = 0xFF9095A0.toInt()
        const val BOX = 0xFF24262B.toInt()
    }
    private val title = c.label(16f, TEXT).apply { typeface = Typeface.DEFAULT_BOLD }
    private val sorts = listOf("熱門" to 3, "最新" to 2)
    private val chips: List<TextView> = sorts.mapIndexed { i, (name, _) ->
        chip(c, name).apply {
            setOnFocusChangeListener { _, _ -> paintChips() }
            setOnClickListener { if (sort != i) { sort = i; load() } }
        }
    }
    private val write = chip(c, "寫留言").apply {
        setOnFocusChangeListener { _, _ -> paintChips() }
        setOnClickListener { root.let { if (it == null) writeComment() else writeReply(it) } }
    }
    private val note = c.label(14f, SOFT, 4).apply { gravity = Gravity.CENTER }
    private val rows = Rows()
    private val list = RecyclerView(c).apply {
        layoutManager = LinearLayoutManager(c); adapter = rows; itemAnimator = null; isFocusable = false
        clipToPadding = false
        setPadding(c.dp(10), 0, c.dp(10), c.dp(20))
    }

    private var bvid = ""
    private var sort = 0
    private var total = 0
    private val comments = ArrayList<Comment>()
    /** The comment whose replies are on screen, followed by them in [replies]. */
    private var root: Comment? = null
    private val replies = ArrayList<Comment>()
    private var next: String? = null
    private var replyPage = 0
    private var moreReplies = false
    private var job: Job? = null
    private var focusFirst = false
    val isOpen get() = visibility == View.VISIBLE

    init {
        orientation = VERTICAL
        setBackgroundColor(0xFF16171A.toInt())
        visibility = View.GONE
        addView(LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(c.dp(18), c.dp(14), c.dp(10), c.dp(8))
            addView(title, LayoutParams(0, -2, 1f))
            chips.forEach { addView(it, LayoutParams(-2, c.dp(28))) }
            addView(write, LayoutParams(-2, c.dp(28)))
        }, LayoutParams(-1, -2))
        addView(FrameLayout(c).apply {
            addView(list, FrameLayout.LayoutParams(-1, -1))
            addView(note, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        }, LayoutParams(-1, 0, 1f))
    }

    fun open(video: String) {
        visibility = View.VISIBLE
        if (video != bvid) { bvid = video; sort = 0; focusFirst = true; load() } else if (!focusAt(0)) chips[sort].requestFocus()
    }

    /** Another video started while this was open. */
    fun follow(video: String) { if (isOpen && video != bvid) open(video) }

    fun back() {
        val r = root
        if (r == null) { visibility = View.GONE; onClosed(); return }
        root = null; job?.cancel(); replies.clear()
        show()
        focusAt(comments.indexOf(r).coerceAtLeast(0))
    }

    private fun load() {
        job?.cancel()
        root = null; comments.clear(); next = ""; total = 0
        show()
        chips[sort].requestFocus()
        more()
    }

    private fun openReplies(c: Comment) {
        job?.cancel()
        root = c; replies.clear(); replyPage = 0; moreReplies = c.replies > 0
        show()
        focusAt(0)
        more()
    }

    private fun show() {
        val r = root
        chips.forEach { it.visibility = if (r == null) View.VISIBLE else View.GONE }
        title.text = if (r != null) "回覆 ${count(r.replies.toLong())}" else if (total > 0) "留言 ${count(total.toLong())}" else "留言"
        note.text = if (r == null && comments.isEmpty()) "載入中…" else ""
        write.text = if (r == null) "寫留言" else "寫回覆"
        write.visibility = if (Api.loggedIn) View.VISIBLE else View.GONE
        paintChips()
        rows.notifyDataSetChanged()
    }

    private fun paintChips(): Unit = (chips + write).forEachIndexed { i, v ->
        v.setTextColor(if (v.isFocused) Color.WHITE else if (i == sort) PINK else SOFT)
        v.background = if (v.isFocused) rounded(PINK, context.dp(14).toFloat()) else null
    }

    private fun writeComment() {
        val video = bvid
        WriteDialog(context as ComponentActivity, "comment $video", "留言", "說點什麼吧", 1000) { text ->
            val mine = Api.sendComment(video, text)
            if (video != bvid) return@WriteDialog
            comments.add(0, mine); total++
            if (root == null) { show(); focusAt(0) }
        }.show()
    }

    /** Answers the comment on top of the open replies, or one of the replies under it. */
    private fun writeReply(to: Comment) {
        val r = root ?: return
        if (!Api.loggedIn) return
        WriteDialog(context as ComponentActivity, "reply ${to.id}", "回覆", "回覆 ${to.name}", 1000) { text ->
            // Bilibili marks whom a reply under a reply is for in the text itself.
            val mine = Api.sendComment(bvid, if (to === r) text else "回复 @${to.name} :$text", r.id, to.id)
            r.replies++
            if (root !== r) return@WriteDialog
            replies.add(0, mine)
            show(); focusAt(1)
        }.show()
    }

    private fun focusAt(n: Int): Boolean {
        if (rows.itemCount <= n) return false
        list.scrollToPosition(n)
        list.post { list.findViewHolderForAdapterPosition(n)?.itemView?.requestFocus() }
        return true
    }

    private fun more() {
        if (job?.isActive == true) return
        val r = root
        if (if (r == null) next == null else !moreReplies) return
        job = scope.launch {
            try {
                val before = rows.itemCount
                if (r == null) {
                    val p = Api.comments(bvid, sorts[sort].second, next!!)
                    next = p.next
                    if (p.total > 0) total = p.total
                    val seen = comments.mapTo(HashSet()) { it.id }
                    comments += p.items.filter { seen.add(it.id) }
                    title.text = if (total > 0) "留言 ${count(total.toLong())}" else "留言"
                    note.text = if (comments.isEmpty()) "還沒有留言" else ""
                } else {
                    val p = Api.replies(bvid, r.id, ++replyPage)
                    moreReplies = p.next != null
                    val seen = replies.mapTo(HashSet()) { it.id }
                    replies += p.items.filter { seen.add(it.id) }
                }
                rows.notifyItemRangeInserted(before, rows.itemCount - before)
                if (focusFirst && comments.isNotEmpty()) { focusFirst = false; if (chips.any { it.isFocused }) focusAt(0) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                if (r == null) next = null else moreReplies = false
                if (r == null && comments.isEmpty()) note.text =
                    if (e is ApiException && e.code in setOf(12002, 12061)) "這支影片沒有開放留言" else explain(e)
                else android.widget.Toast.makeText(context, explain(e), android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Keys that need more than moving the focus. */
    fun key(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        if (e.keyCode == KeyEvent.KEYCODE_BACK) { if (down && e.repeatCount == 0) back(); return true }
        val v = list.focusedChild ?: return false
        if (!down) return false
        // A comment taller than the column is read bit by bit before moving on.
        val step = context.dp(140)
        if (e.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (v.bottom > list.height) { list.smoothScrollBy(0, minOf(step, v.bottom - list.height + context.dp(8))); return true }
            // Nothing below yet: wait here for the next page.
            if (list.getChildAdapterPosition(v) == rows.itemCount - 1) { more(); return true }
        }
        if (e.keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (v.top < 0) { list.smoothScrollBy(0, maxOf(-step, v.top - context.dp(8))); return true }
            if (list.getChildAdapterPosition(v) == 0) { (if (root == null) chips[sort] else write).requestFocus(); return true }
        }
        return e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
    }

    private inner class Row(val box: LinearLayout) : RecyclerView.ViewHolder(box) {
        val face = ImageView(context)
        val name = context.label(12f, SOFT)
        val text = context.label(14f, TEXT, 6).apply { setLineSpacing(0f, 1.2f) }
        val pictures = LinearLayout(context)
        val foot = context.label(11f, SOFT)
    }

    private inner class Rows : RecyclerView.Adapter<Row>() {
        override fun getItemCount() = if (root == null) comments.size else replies.size + 1
        private fun at(n: Int) = root.let { r -> if (r == null) comments[n] else if (n == 0) r else replies[n - 1] }

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Row {
            val c = context
            val h = Row(LinearLayout(c).apply {
                isFocusable = true; isClickable = true
                setPadding(c.dp(10), c.dp(10), c.dp(10), c.dp(10))
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { bottomMargin = c.dp(4) }
            })
            h.box.addView(h.face, LayoutParams(c.dp(30), c.dp(30)))
            h.box.addView(LinearLayout(c).apply {
                orientation = VERTICAL
                addView(h.name)
                addView(h.text, LayoutParams(-1, -2).apply { topMargin = c.dp(5) })
                addView(h.pictures, LayoutParams(-1, -2).apply { topMargin = c.dp(6) })
                addView(h.foot, LayoutParams(-1, -2).apply { topMargin = c.dp(6) })
            }, LayoutParams(0, -2, 1f).apply { marginStart = c.dp(10) })
            h.box.setOnFocusChangeListener { v, f -> v.background = if (f) rounded(BOX, c.dp(6).toFloat(), c.dp(2), PINK) else null }
            h.box.setOnClickListener { val n = h.bindingAdapterPosition; if (n >= 0) { if (root == null) openReplies(comments[n]) else writeReply(at(n)) } }
            return h
        }

        override fun onBindViewHolder(h: Row, position: Int) {
            val v = at(position)
            val whole = root != null
            h.face.load(v.face + "@96w_96h_1c.webp") { transformations(CircleCropTransformation()) }
            h.name.text = v.name + (if (v.byOwner) "　UP主" else "") + (if (v.pinned && !whole) "　置頂" else "")
            h.name.setTextColor(if (v.byOwner) PINK else SOFT)
            h.text.maxLines = if (whole) Int.MAX_VALUE else 6
            showText(h.text, v)
            h.pictures.visibility = if (v.pictures.isEmpty()) View.GONE else View.VISIBLE
            for (i in 0 until h.pictures.childCount) (h.pictures.getChildAt(i) as ImageView).dispose()
            h.pictures.removeAllViews()
            val size = context.dp(if (whole && v.pictures.size == 1) 200 else 76)
            v.pictures.take(3).forEach { url ->
                h.pictures.addView(ImageView(context).apply {
                    scaleType = if (whole && v.pictures.size == 1) ImageView.ScaleType.FIT_START else ImageView.ScaleType.CENTER_CROP
                    load("$url@600w_600h.webp")
                }, LayoutParams(if (whole && v.pictures.size == 1) -1 else size, size).apply { marginEnd = context.dp(6) })
            }
            h.foot.text = listOf(v.time, if (v.likes > 0) "${count(v.likes)} 讚" else "",
                if (v.pictures.size > 3) "共 ${v.pictures.size} 張圖" else "",
                if (whole) "" else if (v.replies > 0) "${count(v.replies.toLong())} 則回覆 ›" else if (v.long) "看全文 ›" else if (Api.loggedIn) "回覆 ›" else "").filter { it.isNotEmpty() }.joinToString("　")
            if (position >= itemCount - 5) list.post { more() }
        }

        /** Shows the text at once and swaps in the emotes, written like [doge], as their pictures arrive. */
        private fun showText(view: TextView, v: Comment) {
            val s = SpannableStringBuilder(v.text)
            view.tag = s
            view.text = s
            v.emotes.forEach { (word, emote) ->
                val px = context.dp(if (emote.second) 44 else 20)
                context.imageLoader.enqueue(ImageRequest.Builder(context).data(emote.first).size(px).allowHardware(false).target { d ->
                    if (view.tag !== s) return@target
                    d.setBounds(0, 0, px, px)
                    var i = s.indexOf(word)
                    while (i >= 0) { s.setSpan(ImageSpan(d), i, i + word.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); i = s.indexOf(word, i + word.length) }
                    view.text = s
                }.build())
            }
        }
    }
}
