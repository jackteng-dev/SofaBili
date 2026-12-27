package com.sofabili.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Color
import android.graphics.Rect
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Small pictures of a video, a hundred to a sheet; [times] is the second each one was taken. */
class Shots(val sheets: List<String>, val times: List<Int>, val columns: Int, val rows: Int)

/** The pictures above the progress bar while winding: the moment to go to in the middle, with what comes before and after beside it. */
class SeekPreview(c: Context, private val scope: CoroutineScope) : LinearLayout(c) {
    private val cells = (-SIDES..SIDES).map { k ->
        ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(0xFF1E2024.toInt(), c.dp(6).toFloat()); clipToOutline = true
            alpha = if (k == 0) 1f else 0.75f
            translationX = c.dp(if (k == 0) 0 else (BIG / 2 + GAP + SMALL / 2 + (abs(k) - 1) * (SMALL + GAP)) * k.sign).toFloat()
        }
    }
    private val time = c.label(18f, Color.WHITE).apply { gravity = Gravity.CENTER; setShadowLayer(c.dp(3).toFloat(), 0f, 0f, Color.BLACK) }
    private var shots: Shots? = null
    private var loadJob: Job? = null
    private var drawJob: Job? = null
    /** Sheets as downloaded. Unpacked one takes tens of megabytes, so only the pictures needed are. */
    private val packed = object : LinkedHashMap<Int, ByteArray>(8, 0.75f, true) {
        override fun removeEldestEntry(e: Map.Entry<Int, ByteArray>) = size > 4
    }
    private val pictures = object : LinkedHashMap<Int, Bitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(e: Map.Entry<Int, Bitmap>) = size > 40
    }
    private var open: Pair<ByteArray, BitmapRegionDecoder>? = null
    private var wanted = -1
    private var drawn = -1

    init {
        orientation = VERTICAL
        clipChildren = false
        addView(FrameLayout(c).apply {
            clipChildren = false
            cells.forEachIndexed { i, v -> val w = if (i == SIDES) BIG else SMALL; addView(v, FrameLayout.LayoutParams(c.dp(w), c.dp(w * 9 / 16), Gravity.CENTER)) }
        }, LayoutParams(-1, c.dp(BIG * 9 / 16)))
        addView(time, LayoutParams(-1, -2).apply { topMargin = c.dp(8) })
        visibility = View.GONE
    }

    /** Playback comes first: this waits a little, and does without when there are no pictures. */
    fun load(part: Part, position: () -> Long) {
        clear()
        loadJob = scope.launch {
            delay(2500)
            try {
                val s = Api.shots(part)
                shots = s
                if (s != null) sheet(s, at(s, position()) / (s.columns * s.rows))
            } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("SofaBili", "no preview pictures: $e") }
        }
    }

    fun clear() {
        loadJob?.cancel(); drawJob?.cancel(); drawJob = null
        shots = null; packed.clear(); pictures.clear(); open = null; wanted = -1; drawn = -1
        cells.forEach { it.setImageDrawable(null) }; visibility = View.GONE
    }

    fun hide() { visibility = View.GONE }

    fun show(ms: Long) {
        val s = shots ?: return
        time.text = clock((ms / 1000).toInt())
        visibility = View.VISIBLE
        wanted = at(s, ms)
        if (drawJob?.isActive != true) drawJob = scope.launch { draw(s) }
    }

    private fun at(s: Shots, ms: Long) = s.times.binarySearch((ms / 1000).toInt()).let { if (it >= 0) it else -it - 2 }.coerceIn(s.times.indices)

    /** Holding the key asks for pictures faster than they can be made, so always go for the latest ones, the middle first. */
    private suspend fun draw(s: Shots) {
        val per = s.columns * s.rows
        // One press of the key moves about one picture along.
        val step = (10f * (s.times.size - 1) / maxOf(1, s.times.last() - s.times.first())).roundToInt().coerceAtLeast(1)
        while (wanted != drawn) {
            val n = wanted
            fun shot(k: Int) = (n + k * step).takeIf { it in s.times.indices }
            for (k in -SIDES..SIDES) cells[k + SIDES].run { val i = shot(k); setImageBitmap(i?.let { pictures[it] }); visibility = if (i == null) INVISIBLE else VISIBLE }
            for (k in (-SIDES..SIDES).filter { shot(it) != null }.sortedBy { abs(it) + if (shot(it)!! / per == n / per) 0 else 10 }) {
                if (k != 0 && wanted != n) break
                val i = shot(k)!!
                if (i in pictures) continue
                try { cut(s, sheet(s, i / per), i).also { pictures[i] = it; if (wanted == n || k == 0) cells[k + SIDES].setImageBitmap(it) } }
                catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("SofaBili", "no preview picture $i: $e") }
            }
            if (wanted == n) drawn = n
        }
    }

    private suspend fun sheet(s: Shots, n: Int): ByteArray = packed[n] ?: Api.picture(s.sheets[n]).also { packed[n] = it }

    private suspend fun cut(s: Shots, bytes: ByteArray, n: Int): Bitmap = withContext(Dispatchers.Default) {
        val per = s.columns * s.rows
        @Suppress("DEPRECATION")
        val d = open?.takeIf { it.first === bytes }?.second ?: BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)!!.also { open = bytes to it }
        val w = d.width / s.columns; val h = d.height / s.rows
        val x = n % per % s.columns * w; val y = n % per / s.columns * h
        d.decodeRegion(Rect(x, y, x + w, y + h), BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })
    }

    private companion object { const val SIDES = 3; const val BIG = 232; const val SMALL = 164; const val GAP = 6 }
}
