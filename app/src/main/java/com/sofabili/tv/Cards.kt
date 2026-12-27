package com.sofabili.tv

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import java.util.Locale

fun Context.dp(v: Number) = (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()
fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
    setColor(color); cornerRadius = radius; if (stroke > 0) setStroke(stroke, strokeColor)
}
fun Context.label(size: Float, color: Int, lines: Int = 1) = TextView(this).apply {
    textSize = size; setTextColor(color); maxLines = lines; ellipsize = TextUtils.TruncateAt.END; includeFontPadding = false
}
fun count(n: Long): String = when {
    n >= 100_000_000 -> String.format(Locale.US, "%.1f億", n / 1e8)
    n >= 10_000 -> String.format(Locale.US, "%.1f萬", n / 1e4)
    else -> n.toString()
}
fun clock(s: Int): String =
    if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    else String.format(Locale.US, "%d:%02d", s / 60, s % 60)

/** One video card, laid out like the phone app: cover with counters, title, like tag and uploader. */
class VideoCard(context: Context, private val big: Boolean = false) : LinearLayout(context) {
    private val cover = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(EMPTY) }
    private val views = counter(R.drawable.ic_play)
    private val danmaku = counter(R.drawable.ic_danmaku)
    private val time = context.label(10f, Color.WHITE)
    private val title = context.label(if (big) 15f else 12f, INK, if (big) 1 else 2)
    private val likes = context.label(9f, TAG)
    private val owner = context.label(10f, LIGHT)
    private val progress = View(context).apply { setBackgroundColor(PINK); pivotX = 0f }
    var video: Video? = null
        private set

    init {
        orientation = VERTICAL
        isFocusable = true
        isClickable = true
        val radius = context.dp(5).toFloat()
        background = rounded(CARD, radius)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, radius)
        }
        clipToOutline = true

        val shade = LinearLayout(context).apply {
            gravity = Gravity.BOTTOM
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xB0000000.toInt(), 0))
            setPadding(context.dp(7), 0, context.dp(7), context.dp(5))
            addView(views); addView(danmaku)
            addView(View(context), LayoutParams(0, 1, 1f))
            addView(time)
        }
        val frame = FrameLayout(context).apply {
            addView(cover, FrameLayout.LayoutParams(-1, -1))
            addView(shade, FrameLayout.LayoutParams(-1, context.dp(40), Gravity.BOTTOM))
            addView(progress, FrameLayout.LayoutParams(-1, context.dp(3), Gravity.BOTTOM))
        }
        addView(frame, LayoutParams(-1, if (big) 0 else context.dp(119), if (big) 1f else 0f))
        title.setLineSpacing(0f, 1.1f)
        if (!big) {
            // Chinese lines are taller than empty ones, so reserve the height of two real ones.
            title.maxLines = 2
            title.text = "國\n國"
            title.measure(0, 0)
            title.minHeight = title.measuredHeight
        }
        addView(title, LayoutParams(-1, -2).apply { setMargins(context.dp(8), context.dp(7), context.dp(8), context.dp(5)) })
        likes.background = rounded(TAG_BACK, context.dp(2).toFloat())
        likes.setPadding(context.dp(4), context.dp(2), context.dp(4), context.dp(2))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(likes, LayoutParams(-2, -2).apply { marginEnd = context.dp(5) })
            addView(owner, LayoutParams(0, -2, 1f))
        }, LayoutParams(-1, context.dp(17)).apply { setMargins(context.dp(8), 0, context.dp(8), context.dp(7)) })

        setOnFocusChangeListener { v, f ->
            val s = if (f) (if (big) 1.02f else 1.05f) else 1f
            v.animate().scaleX(s).scaleY(s).setDuration(120).start()
            v.translationZ = if (f) context.dp(6).toFloat() else 0f
            foreground = if (f) rounded(0, radius, context.dp(3), PINK) else null
        }
        setOnClickListener { video?.let { if (it.room != 0L) LiveActivity.open(context, it) else if (it.season != 0L) SeasonActivity.open(context, it.season) else PlayerActivity.open(context, it, (context as? MainActivity)?.queueFrom(it)) } }
    }

    init {
        // Holding OK offers to save the video or to go to its uploader.
        setOnLongClickListener { video?.let { cardMenu(context as ComponentActivity, it) } ?: false }
    }

    private fun counter(icon: Int) = context.label(10f, Color.WHITE).apply {
        val d = context.getDrawable(icon)!!.mutate()
        d.setBounds(0, 0, context.dp(13), context.dp(13))
        setCompoundDrawablesRelative(d, null, null, null)
        compoundDrawablePadding = context.dp(3)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, context.dp(9), 0)
    }

    fun bind(v: Video?) {
        video = v
        visibility = if (v == null) INVISIBLE else VISIBLE
        if (v == null) { cover.dispose(); return }
        cover.load(v.cover + if (big) "@960w_720h_1c.webp" else "@480w_300h_1c.webp")
        views.text = count(v.views); danmaku.text = count(v.danmaku); time.text = when (v.watched) {
            null -> v.note.ifEmpty { clock(v.duration) }
            -1 -> "已看完"
            else -> "${clock(v.watched)} / ${clock(v.duration)}"
        }
        // The history list comes without counts.
        views.visibility = if (v.watched == null && (v.season == 0L || v.views > 0)) VISIBLE else INVISIBLE
        danmaku.visibility = if (v.room != 0L || v.danmaku < 0) INVISIBLE else views.visibility
        progress.scaleX = when (v.watched) { null -> 0f; -1 -> 1f; else -> (v.watched.toFloat() / maxOf(1, v.duration)).coerceIn(0f, 1f) }
        title.text = v.title; owner.text = v.owner
        likes.visibility = if (v.likes >= 1000 || v.badge.isNotEmpty()) VISIBLE else GONE
        likes.text = if (v.badge.isNotEmpty()) v.badge else if (v.likes >= 10_000) "${v.likes / 10_000}萬點讚" else "${v.likes / 1000}千點讚"
    }
}

/** First row: one big card beside four small ones. Every later row: four small cards. */
class VideoAdapter(private val loadMore: () -> Unit) : RecyclerView.Adapter<VideoAdapter.Row>() {
    class Row(root: ViewGroup, val cards: List<VideoCard>) : RecyclerView.ViewHolder(root)
    private val items = ArrayList<Video>()

    fun clear() { items.clear(); notifyDataSetChanged() }
    fun add(more: List<Video>) {
        val before = itemCount
        val seen = items.mapTo(HashSet()) { it.bvid + it.season + it.room }
        items += more.filter { seen.add(it.bvid + it.season + it.room) }
        if (before > 0) notifyItemChanged(before - 1, Unit)
        notifyItemRangeInserted(before, itemCount - before)
    }
    val videos: List<Video> get() = items

    /** Takes videos out and moves the rest up, leaving the selection where it is. */
    fun keep(wanted: (Video) -> Boolean) {
        val before = itemCount
        if (!items.retainAll(wanted)) return
        val now = itemCount
        if (now < before) notifyItemRangeRemoved(now, before - now)
        notifyItemRangeChanged(0, now, Unit)
    }
    override fun getItemCount() = if (items.isEmpty()) 0 else 1 + (maxOf(0, items.size - 5) + 3) / 4
    override fun getItemViewType(position: Int) = if (position == 0) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, type: Int): Row {
        val c = parent.context
        val gap = c.dp(5)
        val row = LinearLayout(c).apply {
            clipChildren = false
            layoutParams = RecyclerView.LayoutParams(-1, -2)
        }
        fun small() = VideoCard(c)
        fun cell(w: Float = 1f) = LinearLayout.LayoutParams(0, -2, w).apply { setMargins(gap, gap, gap, gap) }
        if (type == 1) {
            val cards = List(4) { small() }
            cards.forEach { row.addView(it, cell()) }
            return Row(row, cards)
        }
        val big = VideoCard(c, true)
        row.addView(big, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(gap, gap, gap, gap) })
        val cards = List(4) { small() }
        row.addView(LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            cards.chunked(2).forEach { pair ->
                addView(LinearLayout(c).apply { clipChildren = false; pair.forEach { addView(it, cell()) } })
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        return Row(row, listOf(big) + cards)
    }

    override fun onBindViewHolder(h: Row, position: Int) {
        val start = if (position == 0) 0 else 5 + (position - 1) * 4
        h.cards.forEachIndexed { i, card ->
            val v = items.getOrNull(start + i)
            if (card.video !== v || v == null) card.bind(v)
        }
        if (position >= itemCount - 3) h.itemView.post(loadMore)
    }
}

fun chip(c: Context, text: String, bold: Boolean = false) = c.label(14f, GRAY).apply {
    this.text = text
    if (bold) typeface = Typeface.DEFAULT_BOLD
    gravity = Gravity.CENTER
    isFocusable = true; isClickable = true
    setPadding(c.dp(14), 0, c.dp(14), 0)
}
