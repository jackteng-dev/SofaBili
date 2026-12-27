package com.sofabili.tv

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Details and episode list of one anime, film or series. */
@androidx.media3.common.util.UnstableApi
class SeasonActivity : ComponentActivity() {
    companion object {
        fun open(c: Context, season: Long) = c.startActivity(Intent(c, SeasonActivity::class.java).putExtra("season", season))
    }
    private var seasonId = 0L
    private var season: Season? = null
    private var current = -1
    private var job: Job? = null
    private lateinit var poster: ImageView
    private lateinit var title: TextView
    private lateinit var meta: TextView
    private lateinit var about: TextView
    private lateinit var play: TextView
    private lateinit var follow: TextView
    private var followed = false
    private var changing = false
    private lateinit var siblings: LinearLayout
    private lateinit var heading: TextView
    private lateinit var grid: RecyclerView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        seasonId = intent.getLongExtra("season", 0)
        poster = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(EMPTY) }
        title = label(22f, INK).apply { typeface = Typeface.DEFAULT_BOLD; text = "載入中…" }
        meta = label(12f, GRAY)
        about = label(12f, GRAY, 3).apply { setLineSpacing(0f, 1.25f) }
        play = chip(this, "", bold = true).apply {
            visibility = View.GONE
            setOnFocusChangeListener { _, _ -> paintPlay() }
            setOnClickListener { val s = season; if (s == null) load() else if (s.episodes.isNotEmpty()) start(maxOf(0, current)) }
        }
        follow = chip(this, "", bold = true).apply {
            visibility = View.GONE
            setOnFocusChangeListener { _, _ -> paintFollow() }
            setOnClickListener {
                if (!followed) setFollowed(true)
                else confirm(this@SeasonActivity, "要取消$word「${title.text}」嗎？", "", "取消$word") { setFollowed(false) }
            }
        }
        siblings = LinearLayout(this)
        heading = label(14f, INK).apply { typeface = Typeface.DEFAULT_BOLD }
        grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(context, 4)
            adapter = Episodes()
            itemAnimator = null
            isFocusable = false
            clipToPadding = false
            setPadding(0, 0, 0, dp(20))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(PAGE)
            setPadding(dp(40), dp(24), dp(36), 0)
            addView(LinearLayout(context).apply {
                addView(poster, LinearLayout.LayoutParams(dp(126), dp(168)))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(title)
                    addView(meta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                    addView(about, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })
                    addView(LinearLayout(context).apply {
                        addView(play, LinearLayout.LayoutParams(-2, -1).apply { marginEnd = dp(12) })
                        addView(follow, LinearLayout.LayoutParams(-2, -1))
                    }, LinearLayout.LayoutParams(-1, dp(34)))
                }, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(20) })
            }, LinearLayout.LayoutParams(-1, dp(168)))
            addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; isFocusable = false; addView(siblings) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            addView(heading, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(4), dp(8), 0, dp(6)) })
            addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        })
    }

    override fun onResume() { super.onResume(); if (season == null) load() else refreshProgress() }

    private fun load() {
        job?.cancel()
        follow.visibility = View.GONE
        title.text = "載入中…"
        job = lifecycleScope.launch {
            try { show(Api.season(seasonId)) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                title.text = explain(e); play.text = "再試一次"; play.visibility = View.VISIBLE; paintPlay(); play.requestFocus()
            }
        }
    }

    private suspend fun show(s: Season) {
        season = s
        title.text = s.title; meta.text = s.meta; about.text = s.about
        poster.load(s.cover + "@360w_480h_1c.webp")
        heading.text = if (s.episodes.isEmpty()) "還沒有可以播放的內容" else "選集（${s.episodes.size}）"
        siblings.removeAllViews()
        if (s.siblings.size > 1) s.siblings.forEach { (other, name) ->
            siblings.addView(chip(this, name).apply {
                fun paint(f: Boolean) {
                    setTextColor(if (f) Color.WHITE else if (other == s.id) PINK else GRAY)
                    background = if (f) rounded(PINK, dp(14).toFloat()) else null
                }
                paint(false)
                setOnFocusChangeListener { _, f -> paint(f) }
                setOnClickListener { if (other != seasonId) { seasonId = other; season = null; current = -1; play.requestFocus(); load() } }
            }, LinearLayout.LayoutParams(-2, dp(28)))
        }
        current = findCurrent(s)
        showPlay()
        grid.adapter!!.notifyDataSetChanged()
        if (current > 0) grid.scrollToPosition(current)
        if (s.episodes.isNotEmpty()) play.requestFocus()
        if (!Api.loggedIn) return
        try { followed = Api.seasonFollowed(s.id) } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("SofaBili", "no follow state: $e"); return }
        follow.visibility = View.VISIBLE
        paintFollow()
        if (s.episodes.isEmpty()) follow.requestFocus()
    }

    /** Bilibili has one word for following animation and another for films and series. */
    private val word get() = if (season?.type == 1 || season?.type == 4) "追番" else "追劇"

    private fun paintFollow() {
        val f = follow.isFocused
        follow.text = if (followed) "已$word" else "＋ $word"
        follow.setTextColor(if (f) Color.WHITE else if (followed) GRAY else PINK)
        follow.background = rounded(if (f) PINK else CARD, dp(17).toFloat(), dp(1), if (f || !followed) PINK else LINE)
    }

    private fun setFollowed(on: Boolean) {
        val s = season ?: return
        if (changing) return
        changing = true
        lifecycleScope.launch {
            try {
                Api.followSeason(s.id, on)
                if (season === s) { followed = on; paintFollow() }
                Toast.makeText(this@SeasonActivity, if (on) "已$word「${s.title}」" else "已取消$word", Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                Toast.makeText(this@SeasonActivity, "沒有成功：${explain(e)}", Toast.LENGTH_LONG).show()
            } finally { changing = false }
        }
    }

    /** The episode to continue with, or -1 when this season has not been watched. */
    private suspend fun findCurrent(s: Season): Int {
        if (!Api.loggedIn) return -1
        return try {
            val (ep, second) = Api.seasonProgress(s.id) ?: return -1
            val n = s.episodes.indexOfFirst { it.ep == ep }
            val done = n >= 0 && (second < 0 || second > s.episodes[n].duration - 10)
            if (done && n + 1 < s.episodes.size) n + 1 else n
        } catch (e: CancellationException) { throw e } catch (_: Exception) { -1 }
    }

    private fun refreshProgress() {
        val s = season ?: return
        lifecycleScope.launch {
            val n = findCurrent(s)
            if (n < 0 || n == current || season !== s) return@launch
            val old = current
            current = n
            showPlay()
            if (old >= 0) grid.adapter!!.notifyItemChanged(old, Unit)
            grid.adapter!!.notifyItemChanged(n, Unit)
        }
    }

    private fun showPlay() {
        val s = season ?: return
        play.visibility = if (s.episodes.isEmpty()) View.GONE else View.VISIBLE
        play.text = if (current < 0) "開始播放" else "繼續看　${s.episodes[current].title}"
        paintPlay()
    }
    private fun paintPlay() {
        play.setTextColor(if (play.isFocused) Color.WHITE else PINK)
        play.background = if (play.isFocused) rounded(PINK, dp(17).toFloat()) else rounded(CARD, dp(17).toFloat(), dp(1), PINK)
    }

    private fun start(n: Int) { season?.let { PlayerActivity.open(this, it, it.episodes[n].ep) } }

    private inner class Episodes : RecyclerView.Adapter<Episodes.Cell>() {
        inner class Cell(val root: LinearLayout, val name: TextView, val badge: TextView) : RecyclerView.ViewHolder(root)
        override fun getItemCount() = season?.episodes?.size ?: 0
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Cell {
            val name = label(12f, INK, 2)
            val badge = label(9f, PINK)
            val root = LinearLayout(this@SeasonActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true; isClickable = true
                setPadding(dp(12), 0, dp(10), 0)
                addView(name, LinearLayout.LayoutParams(0, -2, 1f)); addView(badge, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
                layoutParams = RecyclerView.LayoutParams(-1, dp(46)).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
            }
            val cell = Cell(root, name, badge)
            root.setOnFocusChangeListener { _, _ -> paint(cell) }
            root.setOnClickListener { cell.bindingAdapterPosition.let { if (it >= 0) start(it) } }
            return cell
        }
        override fun onBindViewHolder(h: Cell, position: Int) {
            val e = season!!.episodes[position]
            h.name.text = e.title; h.badge.text = e.badge
            h.badge.visibility = if (e.badge.isEmpty()) View.GONE else View.VISIBLE
            paint(h)
        }
        private fun paint(h: Cell) {
            val f = h.root.isFocused
            h.root.background = rounded(if (f) PINK else CARD, dp(6).toFloat())
            h.name.setTextColor(if (f) Color.WHITE else if (h.bindingAdapterPosition == current && current >= 0) PINK else INK)
            h.badge.setTextColor(if (f) Color.WHITE else PINK)
        }
    }
}
