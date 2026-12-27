package com.sofabili.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View

class Danmaku(val time: Int, val mode: Int, val color: Int, val text: String)

/** Reads the protobuf list served by /x/v2/dm/web/seg.so; only the fields needed for drawing. */
fun parseDanmaku(bytes: ByteArray): List<Danmaku> {
    var i = 0
    fun varint(): Long {
        var r = 0L; var shift = 0
        while (true) {
            val b = bytes[i++].toInt()
            r = r or ((b and 127).toLong() shl shift)
            if (b >= 0) return r
            shift += 7
        }
    }
    fun skip(wire: Int) { when (wire) { 0 -> varint(); 1 -> i += 8; 2 -> { val n = varint().toInt(); i += n }; 5 -> i += 4 } }
    val out = ArrayList<Danmaku>()
    while (i < bytes.size) {
        val tag = varint().toInt()
        if (tag != 10) { skip(tag and 7); continue }
        val size = varint().toInt()
        val end = i + size
        var time = 0; var mode = 1; var color = 0; var text = ""
        while (i < end) {
            val t = varint().toInt()
            when (t) {
                2 shl 3 -> time = varint().toInt()
                3 shl 3 -> mode = varint().toInt()
                5 shl 3 -> color = varint().toInt()
                (7 shl 3) or 2 -> { val n = varint().toInt(); text = String(bytes, i, n, Charsets.UTF_8); i += n }
                else -> skip(t and 7)
            }
        }
        // 1-3 and 6 scroll, 4 sits at the bottom, 5 at the top; 7 and up are scripted effects.
        if (mode in 1..6 && text.isNotBlank()) out += Danmaku(time, mode, color or Color.BLACK, text.replace('\n', ' ').take(60))
    }
    return out
}

/** Draws comments over the video. It keeps its own smooth clock and corrects it from the player's. */
class DanmakuView(c: Context, private val position: () -> Long, private val playing: () -> Boolean) : View(c) {
    private class Item(val bitmap: Bitmap, val start: Double, val lane: Int, val mode: Int)

    var on = true
        set(v) { field = v; reset() }
    /** Part of the screen height that comments may cover. */
    var area = 0.5f
        set(v) { field = v; reset() }
    /** Space to leave free above the comments. The view itself must not be moved for this: the system goes on
     *  treating the place it was moved away from as empty and shows only the video there. */
    var headroom = 0f
        set(v) { if (field != v) { field = v; postInvalidateOnAnimation() } }
    /** The same below, for the comments that stand at the bottom. */
    var footroom = 0f
        set(v) { if (field != v) { field = v; postInvalidateOnAnimation() } }
    var textSize = 18f
        set(v) { field = v; reset() }

    private var all = emptyList<Danmaku>()
    private var next = 0
    private val incoming = ArrayDeque<Danmaku>()
    private var now = 0.0
    private var lastFrame = 0L
    private val active = ArrayList<Item>()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    private val edge = Paint(fill).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val plain = Paint().apply { alpha = 225 }

    fun set(list: List<Danmaku>) { all = list.sortedBy { it.time }; next = firstAfter(now); kick() }
    /** Shows a comment right away, for live rooms. */
    fun push(d: Danmaku) { if (on && incoming.size < 100) { incoming += d; postInvalidateOnAnimation() } }
    fun clear() { all = emptyList(); reset() }
    /** Call when playback starts, stops or jumps. */
    /** Playback speed. Comments appear at their moment in the video but cross the screen at the usual pace. */
    var speed = 1f
        set(v) { if (field != v) { field = v; active.clear() } }
    private val scroll get() = SCROLL * speed

    fun kick() { lastFrame = 0; postInvalidateOnAnimation() }

    private fun reset() { active.clear(); incoming.clear(); now = position().toDouble(); next = firstAfter(now); kick() }
    private fun firstAfter(t: Double): Int {
        var lo = 0; var hi = all.size
        while (lo < hi) { val m = (lo + hi) / 2; if (all[m].time < t) lo = m + 1 else hi = m }
        return lo
    }

    override fun onDraw(canvas: Canvas) {
        if (!on || width == 0) return
        val run = playing()
        val frame = drawingTime
        if (run && lastFrame != 0L) now += (frame - lastFrame) * speed
        lastFrame = if (run) frame else 0
        val drift = position() - now
        if (Math.abs(drift) > 1500) { active.clear(); now += drift; next = firstAfter(now) }
        else if (run && Math.abs(drift) > 60) now += drift * 0.05

        active.removeAll { now - it.start > life(it.mode) }
        fill.textSize = textSize * resources.displayMetrics.scaledDensity
        edge.textSize = fill.textSize
        edge.strokeWidth = fill.textSize / 9
        val row = fill.textSize * 1.35f
        val lanes = maxOf(1, (height * area / row).toInt())
        while (next < all.size && all[next].time <= now) add(all[next++], lanes)
        while (run && incoming.isNotEmpty()) add(incoming.removeFirst(), lanes)
        for (it in active) {
            val w = it.bitmap.width
            val x = if (fixed(it.mode)) (width - w) / 2f else width - ((now - it.start) / scroll * (width + w)).toFloat()
            val y = if (it.mode == 4) minOf(height * 0.88f, height - footroom) - (it.lane + 1) * row else headroom + it.lane * row + row / 4
            canvas.drawBitmap(it.bitmap, x, y, plain)
        }
        if (!run) return
        if (active.isNotEmpty()) postInvalidateOnAnimation()
        else postInvalidateDelayed(if (next < all.size) (all[next].time - now).toLong().coerceIn(16, 500) else 500)
    }

    private fun add(d: Danmaku, lanes: Int) {
        val w = fill.measureText(d.text) + edge.strokeWidth * 2
        val lane = (0 until lanes).firstOrNull { n -> active.none { it.lane == n && blocks(it, d.mode, w) } } ?: return // full: drop it
        val m = fill.fontMetrics
        val b = Bitmap.createBitmap(w.toInt() + 1, (m.descent - m.ascent + edge.strokeWidth).toInt() + 1, Bitmap.Config.ARGB_8888)
        val dark = Color.luminance(d.color) < 0.05f
        fill.color = d.color
        edge.color = if (dark) 0xB0FFFFFF.toInt() else 0xC0000000.toInt()
        Canvas(b).apply {
            val y = edge.strokeWidth / 2 - m.ascent
            drawText(d.text, edge.strokeWidth, y, edge)
            drawText(d.text, edge.strokeWidth, y, fill)
        }
        active += Item(b, now, lane, d.mode)
    }

    /** Whether a comment already in a lane would collide with a new one of this mode and width. */
    private fun blocks(old: Item, mode: Int, w: Float): Boolean {
        if (fixed(old.mode) || fixed(mode)) return old.mode == mode
        val age = now - old.start
        val tail = width - age / scroll * (width + old.bitmap.width) + old.bitmap.width
        return tail > width - textSize || scroll - age > scroll * width / (width + w)
    }

    private fun fixed(mode: Int) = mode == 4 || mode == 5
    private fun life(mode: Int) = if (fixed(mode)) 4000.0 else scroll
    private companion object { const val SCROLL = 9000.0 }
}
