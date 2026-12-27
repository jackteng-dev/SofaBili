package com.sofabili.tv

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.widget.ProgressBar
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Tries each server that hosts the same file until one accepts the request. */
@UnstableApi
class FallbackDataSource(private val urls: List<String>, private val inner: DataSource, private val state: IntArray) : DataSource {
    override fun open(spec: DataSpec): Long {
        var last: HttpDataSource.HttpDataSourceException? = null
        // The video servers answer 403/567 to any request without a Range, and the player sends none when
        // it reads a whole file from the start.
        val whole = spec.position == 0L && spec.length == C.LENGTH_UNSET.toLong()
        val ranged = if (whole) spec.withAdditionalHeaders(mapOf("Range" to "bytes=0-")) else spec
        for (i in urls.indices) {
            val n = (state[0] + i) % urls.size
            try {
                val length = inner.open(ranged.buildUpon().setUri(urls[n]).build())
                state[0] = n
                return length
            } catch (e: HttpDataSource.HttpDataSourceException) {
                if (e is HttpDataSource.InvalidResponseCodeException && e.responseCode == 416) throw e
                Log.w("SofaBili", "server ${Uri.parse(urls[n]).host} refused: ${e.message}")
                inner.close()
                last = e
            }
        }
        throw last!!
    }
    override fun read(b: ByteArray, offset: Int, length: Int) = inner.read(b, offset, length)
    override fun getUri(): Uri? = inner.uri
    override fun getResponseHeaders() = inner.responseHeaders
    override fun close() = inner.close()
    override fun addTransferListener(l: TransferListener) = inner.addTransferListener(l)
}

@UnstableApi
fun progressive(urls: List<String>, referer: String): ProgressiveMediaSource {
    val http = OkHttpDataSource.Factory(Api.media).setUserAgent(Api.UA).setDefaultRequestProperties(mapOf("Referer" to referer))
    val state = IntArray(1)
    return ProgressiveMediaSource.Factory { FallbackDataSource(urls, http.createDataSource(), state) }.createMediaSource(MediaItem.fromUri(urls[0]))
}

@UnstableApi
class PlayerActivity : ComponentActivity(), Player.Listener {
    companion object {
        private const val SEGMENT = 360_000L
        private const val COMMENTS = 370
        /** Handed to the player being opened; too big for an intent, and not worth keeping if the app is closed. */
        private var handover: Queue? = null
        fun open(c: Context, v: Video, queue: Queue? = null) {
            handover = queue
            c.startActivity(Intent(c, PlayerActivity::class.java).putExtra("bvid", v.bvid).putExtra("title", v.title))
        }
        fun open(c: Context, s: Season, ep: Long) = c.startActivity(Intent(c, PlayerActivity::class.java)
            .putExtra("season", s.id).putExtra("ep", ep).putExtra("title", s.title))
    }
    private lateinit var player: ExoPlayer
    /** The title above and the controls below come and go together; see [showPanel] and [hidePanel]. */
    private lateinit var head: LinearLayout
    private lateinit var panel: Controls
    private val title by lazy { label(24f, Color.WHITE, 2).apply { typeface = Typeface.DEFAULT_BOLD; setLineSpacing(0f, 1.15f) } }
    private val subline by lazy { label(14f, 0xFFD0D3D8.toInt()) }
    private val status by lazy { label(18f, Color.WHITE, 4).apply { gravity = Gravity.CENTER } }
    private lateinit var spinner: ProgressBar
    private var parts = emptyList<Part>()
    private var season: Season? = null
    private var about: About? = null
    /** What this account did with the video; null until known. */
    private var mine: Mine? = null
    private var liking = false
    private var index = 0
    private var hideAt = 0L
    private var target = C.TIME_UNSET
    private var seekJob: Job? = null
    private var failed = false
    private var playJob: Job? = null
    /** Whether the current part has actually played, so there is a position worth saving. */
    private var started = false
    private var startedAt = 0L
    private var savedSecond = -2
    private var savedAt = 0L
    private var lookedUp = false
    private var resumeText = ""
    private var resumeUntil = 0L
    /** Where the up key goes back to until then. */
    private var resumeTo = 0L
    private var streams: Streams? = null
    private var quality: Quality? = null
    private val prefs by lazy { getSharedPreferences("player", MODE_PRIVATE) }
    private lateinit var danmaku: DanmakuView
    private val segments = HashMap<Int, List<Danmaku>>()
    private val segmentTriedAt = HashMap<Int, Long>()
    private lateinit var subtitle: SubtitleView
    /** The languages of the current part; null until known. */
    private var subtitles: List<Subtitle>? = null
    private var subtitleOn: Subtitle? = null
    /** A generated language picked in the menu. It lasts until the player is left, as most videos do better without. */
    private var generated: String? = null
    private var subtitleJob: Job? = null
    private val skips = Skips()
    private var marks = emptyList<Mark>()
    private var marksJob: Job? = null
    /** The opening or ending being played, and until when skipping it is offered. */
    private var mark: Mark? = null
    private var offerUntil = 0L
    private val skipButton by lazy { label(16f, Color.WHITE).apply { background = rounded(PINK, dp(22).toFloat()); setPadding(dp(20), dp(10), dp(20), dp(10)); visibility = View.GONE } }
    private lateinit var menu: SidePanel
    /** The button that opened what is on the right, to return to. */
    private var cameFrom: String? = null
    private lateinit var comments: CommentsView
    private lateinit var related: RelatedView
    private lateinit var episodes: PartsView
    private lateinit var picture: FrameLayout
    private lateinit var preview: SeekPreview
    /** Playback is over and only the comments or the related videos keep the screen open. */
    private var over = false
    private var queue: Queue? = null
    /** The video is over and the next one is about to start; see [countDown]. */
    private var pending = false
    private var countJob: Job? = null
    /** The comments were already beside the picture when the video ended, so they do not hold up the next one. */
    private var endedReading = false
    private val nextIn by lazy { label(14f, 0xFFB0B4BA.toInt()) }
    private val nextName by lazy { label(18f, Color.WHITE, 2).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f) } }
    private lateinit var nextCard: LinearLayout

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        queue = handover; handover = null
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val surface = android.view.SurfaceView(this)
        val frame = androidx.media3.ui.AspectRatioFrameLayout(this).apply { addView(surface, FrameLayout.LayoutParams(-1, -1)) }
        panel = Controls(this)
        head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xC0000000.toInt(), 0))
            setPadding(dp(36), dp(28), dp(150), dp(50))
            addView(title); addView(subline, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        spinner = ProgressBar(this)
        danmaku = DanmakuView(this, { player.currentPosition }, { player.isPlaying })
        subtitle = SubtitleView(this)
        menu = SidePanel(this) { returned() }
        comments = CommentsView(this, lifecycleScope) { returned() }
        related = RelatedView(this, lifecycleScope) { returned() }
        episodes = PartsView(this, { returned() }) { choose(it) }
        preview = SeekPreview(this, lifecycleScope)
        nextCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = rounded(0xF01E2024.toInt(), dp(10).toFloat())
            setPadding(dp(28), dp(20), dp(28), dp(20))
            visibility = View.GONE
            addView(nextIn, LinearLayout.LayoutParams(-2, -2))
            addView(nextName, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10); bottomMargin = dp(14) })
            addView(label(12f, 0xFFB0B4BA.toInt()).apply { text = "按確認鍵馬上播放，按返回鍵取消" }, LinearLayout.LayoutParams(-2, -2))
        }
        picture = FrameLayout(this).apply {
            addView(frame, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            addView(danmaku, FrameLayout.LayoutParams(-1, -1))
            addView(subtitle, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { setMargins(dp(40), 0, dp(40), dp(28)) })
            addView(spinner, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
            addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(skipButton, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(36), dp(172)) })
            addView(nextCard, FrameLayout.LayoutParams(dp(400), -2, Gravity.CENTER))
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(picture, FrameLayout.LayoutParams(-1, -1))
            addView(comments, FrameLayout.LayoutParams(dp(COMMENTS), -1, Gravity.END))
            addView(head, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            addView(preview, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(160) })
            addView(menu, FrameLayout.LayoutParams(dp(SIDE), -1, Gravity.END))
            addView(related, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            addView(episodes, FrameLayout.LayoutParams(dp(SIDE), -1, Gravity.END))
        })
        title.text = intent.getStringExtra("title")
        player = ExoPlayer.Builder(this).build()
        player.setVideoSurfaceView(surface)
        danmaku.restore(prefs)
        player.addListener(this)
        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(s: androidx.media3.common.VideoSize) {
                if (s.height > 0) frame.setAspectRatio(s.width * s.pixelWidthHeightRatio / s.height)
            }
        })
        lifecycleScope.launch { while (true) { tick(); delay(500) } }
        lifecycleScope.launch {
            while (true) {
                subtitle.at(player.currentPosition)
                // Above the progress bar while that is on screen.
                subtitle.translationY = if (panel.visibility == View.VISIBLE) -(panel.height - dp(60)).coerceAtLeast(0).toFloat() else 0f
                // And the passing comments below the title.
                danmaku.headroom = if (head.visibility == View.VISIBLE) (head.height - dp(40)).coerceAtLeast(0).toFloat() else 0f
                danmaku.footroom = if (panel.visibility == View.VISIBLE) (panel.height - dp(60)).coerceAtLeast(0).toFloat() else 0f
                delay(100)
            }
        }
        play()
    }

    /** Plays the current part. With [keep] it reuses the addresses already loaded, for a change of quality. */
    private fun play(from: Long = 0, keep: Boolean = false) {
        failed = false; status.text = ""; target = C.TIME_UNSET
        stopCount(); pending = false
        spinner.visibility = View.VISIBLE
        showPanel()
        seekJob?.cancel(); playJob?.cancel()
        val resume = !keep || player.playWhenReady
        if (!keep) { marksJob?.cancel(); marks = emptyList(); mark = null; skipButton.visibility = View.GONE; streams = null; started = false; savedSecond = -2 }
        playJob = lifecycleScope.launch {
            try {
                if (parts.isEmpty()) {
                    val id = intent.getLongExtra("season", 0)
                    if (id == 0L) parts = Api.parts(intent.getStringExtra("bvid")!!)
                    else {
                        val s = Api.season(id, cached = true)
                        index = s.episodes.indexOfFirst { it.ep == intent.getLongExtra("ep", 0) }.coerceAtLeast(0)
                        season = s; parts = s.episodes
                    }
                }
                if (season == null && about == null) loadAbout()
                var start = from
                if (!lookedUp && Api.loggedIn) { lookedUp = true; start = resumePoint() }
                val part = parts[index]
                showTitle()
                if (!keep) loadSubtitles(part)
                val s = streams ?: (if (season != null) Api.episodeStreams(part) else Api.streams(part.bvid, part.cid)).also { streams = it }
                if (s.preview) showTitle()
                if (!keep) { loadMarks(s); preview.load(part) { player.currentPosition } }
                val wanted = prefs.getInt("quality", 80)
                val q = s.video.firstOrNull { it.id <= wanted } ?: s.video.last()
                quality = q
                val sources = listOf(q.urls, s.audio).filter { it.isNotEmpty() }.map { progressive(it, Api.REFERER) }
                player.setMediaSource(MergingMediaSource(*sources.toTypedArray()), start)
                player.prepare()
                // Not when another screen was opened meanwhile.
                player.playWhenReady = resume && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { fail(explain(e)) }
        }
    }

    // ---- openings and endings ----

    private fun loadMarks(s: Streams) {
        marks = s.marks
        if (season == null || !prefs.getBoolean("skips", true)) return
        if (s.marks.isNotEmpty()) { Log.i("SofaBili", "skips given: $marks"); return }
        val n = index
        marksJob?.cancel()
        marksJob = lifecycleScope.launch {
            try { marks = skips.find(parts, n); Log.i("SofaBili", "skips found: $marks") } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("SofaBili", "no skips: $e") }
        }
    }

    /** Offers to skip for ten seconds, after which the confirm key pauses again. */
    private fun offerSkip() {
        val at = player.currentPosition
        val now = if (pending || failed || !started || !prefs.getBoolean("skips", true)) null
            else marks.firstOrNull { at >= it.from && at < it.to - 5000 && it.from < player.duration }
        if (now != mark) { mark = now; offerUntil = System.currentTimeMillis() + 10_000; if (now != null) skipButton.text = if (now.ending) "跳過片尾　按確認鍵" else "跳過片頭　按確認鍵" }
        val show = now != null && System.currentTimeMillis() < offerUntil && player.playWhenReady && target == C.TIME_UNSET &&
            panel.at == null && !menu.isOpen && !comments.isOpen && !related.isOpen && !episodes.isOpen
        skipButton.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun skip(m: Mark) {
        resumeTo = player.currentPosition
        // Playing the last moment lets the next episode follow as usual.
        player.seekTo(m.to.coerceAtMost(maxOf(0, player.duration - 1000)))
        offerUntil = 0; skipButton.visibility = View.GONE
        resumeText = "跳過了${if (m.ending) "片尾" else "片頭"}，按上鍵回去"
        resumeUntil = System.currentTimeMillis() + 10_000
        showPanel()
    }

    /** Playback does not wait for the subtitles. */
    private fun loadSubtitles(part: Part) {
        subtitleJob?.cancel()
        subtitles = null; subtitleOn = null; subtitle.set(emptyList())
        subtitleJob = lifecycleScope.launch {
            try {
                val all = Api.subtitles(part)
                subtitles = all
                Log.i("SofaBili", "subtitles: ${all.joinToString { "${it.lang} ${it.name}" }}")
                val s = all.firstOrNull { it.lang == generated } ?: if (prefs.getBoolean("subtitles", true)) all.preferred(prefs.getString("subtitle", null)) else null
                subtitleOn = s
                if (s != null) subtitle.set(Api.cues(s))
            } catch (e: CancellationException) { throw e } catch (e: Exception) { subtitleOn = null; Log.w("SofaBili", "no subtitles: $e") }
        }
    }

    private fun pickSubtitle(s: Subtitle?) {
        generated = s?.takeIf { it.made }?.lang
        // Turning off a generated one says nothing about the others.
        if (s == null && subtitleOn?.made == true) Unit
        else if (s == null) prefs.edit().putBoolean("subtitles", false).apply()
        else if (!s!!.made) prefs.edit().putBoolean("subtitles", true).putString("subtitle", s.lang).apply()
        subtitleJob?.cancel()
        subtitleOn = s; subtitle.set(emptyList())
        if (s != null) subtitleJob = lifecycleScope.launch {
            try { subtitle.set(Api.cues(s)) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                subtitleOn = null
                Toast.makeText(this@PlayerActivity, "讀不到字幕：${explain(e)}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showTitle() {
        val name = intent.getStringExtra("title").orEmpty().ifEmpty { about?.title.orEmpty() }
        val part = parts.getOrNull(index)
        title.text = name
        subline.text = listOf(if (part == null) "" else if (season != null) part.title else if (parts.size > 1) "P${index + 1}/${parts.size} ${part.title}" else "",
            if (season == null) about?.owner.orEmpty() else "", if (streams?.preview == true) "試看片段，完整內容需要大會員" else "").filter { it.isNotEmpty() }.joinToString("　·　")
        subline.visibility = if (subline.text.isEmpty()) View.GONE else View.VISIBLE
    }

    /** The uploader, for the menu, and the name of the video when it was opened without one. Playback does not wait for it. */
    private fun loadAbout() {
        val id = parts[index].bvid
        lifecycleScope.launch {
            try { val a = Api.about(id); if (id == nowPlaying()) { about = a; showTitle() } } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("SofaBili", "no details: $e") }
        }
        loadMine(id)
    }

    /** Picks the part and position last watched on any device; a finished part leads to the next one. */
    private suspend fun resumePoint(): Long {
        val s = season
        val (cid, at) = try {
            if (s == null) Api.lastPlayed(parts[index].bvid, parts[index].cid)
            // Episodes have their own record: the last one watched and the second reached in it.
            else Api.seasonProgress(s.id).let { p -> (if (p?.first == parts[index].ep) parts[index].cid else 0L) to (p?.second ?: 0) * 1000L }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            Log.w("SofaBili", "no resume point: $e"); return 0
        }
        val n = parts.indexOfFirst { it.cid == cid }
        if (n < 0 || season != null && n != index) return 0
        index = n
        if (season != null && (at < 0 || at > parts[n].duration * 1000L - 10_000)) return 0
        if (at < 0 || at > parts[n].duration * 1000L - 10_000) { if (n + 1 < parts.size) index++ else index = 0; return 0 }
        if (at < 5000) return 0
        resumeText = "從 ${clock((at / 1000).toInt())} 接著播，按上鍵從頭開始"
        resumeTo = 0; resumeUntil = System.currentTimeMillis() + 10_000
        hideAt = resumeUntil
        return at
    }

    /** Saves the position to the account; does nothing when logged out or when it has not moved. */
    private fun save(finished: Boolean = false) {
        if (!started) return
        val second = if (finished) -1 else (player.currentPosition / 1000).toInt()
        if (second == savedSecond) return
        savedSecond = second; savedAt = System.currentTimeMillis()
        Api.reportProgress(parts[index], season, second, startedAt)
    }

    private fun fail(text: String) {
        failed = true
        spinner.visibility = View.GONE
        status.text = "$text\n\n按確認鍵重試，" + (if (parts.size > 1) "按下鍵選別集，" else "") + "按返回鍵離開"
    }

    override fun onPlayerError(e: PlaybackException) {
        Log.w("SofaBili", "playback failed: ${e.errorCodeName}", e)
        fail("影片播放失敗（${e.errorCodeName}）")
    }
    override fun onPlaybackStateChanged(state: Int) {
        spinner.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
        endPreview()
        if (state == Player.STATE_READY && !started) { started = true; startedAt = System.currentTimeMillis() / 1000; savedAt = System.currentTimeMillis() }
        if (state == Player.STATE_ENDED) {
            // The end of a preview is not the end of the episode.
            if (streams?.preview == true) { save(); started = false; leave(); return }
            save(finished = true); started = false
            if (!autoplay || index + 1 >= parts.size && queue == null) { leave(); return }
            menu.close(); hidePanel(); fit()
            endedReading = comments.isOpen
            pending = true
            tick()
        }
    }

    // ---- the next video ----

    private val autoplay get() = prefs.getBoolean("autoplay", true)
    private fun nowPlaying() = parts.getOrNull(index)?.bvid

    /** Shows what comes next for five seconds and then plays it. [tick] starts this again after anything that held it up. */
    private fun countDown() {
        countJob = lifecycleScope.launch {
            val part = parts.getOrNull(index + 1)
            val video = if (part != null) null else try { queue?.next() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("SofaBili", "no next video: $e"); null }
            if (part == null && video == null) { pending = false; leave(); return@launch }
            nextName.text = if (part == null) video!!.title else if (season != null) part.title else "P${index + 2} ${part.title}"
            nextCard.visibility = View.VISIBLE
            for (n in 5 downTo 1) { nextIn.text = "$n 秒後播放"; delay(1000) }
            playNext()
        }
    }

    private fun stopCount() { countJob?.cancel(); nextCard.visibility = View.GONE }

    private fun playNext() {
        lifecycleScope.launch {
            if (!pending) return@launch
            if (index + 1 < parts.size) index++
            else {
                val v = try { queue?.next() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                if (!pending) return@launch
                if (v == null) { stopCount(); pending = false; leave(); return@launch }
                queue!!.advance()
                intent.putExtra("bvid", v.bvid).putExtra("title", v.title)
                parts = emptyList(); index = 0; about = null; mine = null; lookedUp = false; resumeUntil = 0
            }
            forget()
            comments.follow(nowPlaying() ?: intent.getStringExtra("bvid")!!)
            play()
        }
    }

    /** Drops everything that belongs to the part played so far. */
    private fun forget() {
        segments.clear(); segmentTriedAt.clear(); danmaku.clear(); preview.clear()
        subtitleJob?.cancel(); subtitles = null; subtitleOn = null; subtitle.set(emptyList())
        // Otherwise a retry would start from the end of the previous one.
        player.stop(); player.clearMediaItems()
    }

    /** Changes to another episode or part from the list. */
    private fun choose(n: Int) {
        episodes.close(); fit()
        if (n == index && !pending && !over && !failed) { showPanel(); return }
        save(); started = false
        over = false; index = n; resumeUntil = 0
        forget()
        play()
    }

    /** The remote while the next video is being announced. */
    private fun pendingKey(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (down) playNext()
            KeyEvent.KEYCODE_BACK -> if (down) { stopCount(); pending = false; leave() }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> if (down) { stopCount(); openSettings() }
            // Back into the end of this one.
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> if (down) {
                stopCount(); pending = false
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.playWhenReady = true
                seek(-1, 0)
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> Unit
            else -> return super.dispatchKeyEvent(e)
        }
        return true
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        danmaku.kick()
        if (!isPlaying && !player.playWhenReady) save()
    }
    override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) = danmaku.kick()

    /** Loads the comments around the current position, and the next batch shortly before it is needed. */
    private fun loadDanmaku() {
        if (!danmaku.on || player.duration <= 0) return
        val cid = parts.getOrNull(index)?.cid ?: return
        val at = player.currentPosition
        for (n in setOf(at / SEGMENT + 1, minOf(at + 30_000, player.duration) / SEGMENT + 1).map { it.toInt() }) {
            val now = System.currentTimeMillis()
            if (n in segments || now - (segmentTriedAt[n] ?: 0) < 30_000) continue
            segmentTriedAt[n] = now
            lifecycleScope.launch {
                try {
                    val list = Api.danmaku(cid, n)
                    if (parts[index].cid != cid) return@launch
                    segments[n] = list
                    danmaku.set(segments.values.flatten())
                } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("SofaBili", "comments $n failed: $e") }
            }
        }
    }

    /** Goes back when the video is over, but not while someone is reading the comments or choosing the next one. */
    private fun leave() { if (comments.isOpen || related.isOpen || episodes.isOpen) over = true else finish() }

    /** Makes room beside the picture for what is open there, or gives it the whole screen again. */
    private fun fit() {
        val taken = if (comments.isOpen) COMMENTS else if (menu.isOpen || episodes.isOpen) SIDE else 0
        picture.layoutParams = (picture.layoutParams as FrameLayout.LayoutParams).apply { marginEnd = dp(taken) }
    }

    /** What was opened from the buttons is closed again. */
    private fun returned() {
        fit()
        if (over) { finish(); return }
        if (pending) return
        val from = cameFrom; cameFrom = null
        showPanel()
        if (from != null && panel.has(from)) { panel.at = from; showPanel() }
    }

    /** Gets the controls out of the way of what [open] shows. */
    private fun aside(open: () -> Unit) { cameFrom = panel.at; hidePanel(); open(); fit() }

    private fun openComments() { val part = parts.getOrNull(index) ?: return; aside { comments.open(part.bvid) } }
    private fun openParts() = aside { episodes.open(parts, index, season == null) }
    /** What the down key leads to from the buttons. */
    private fun openMore() {
        if (season != null || parts.size > 1) { if (parts.size > 1) openParts() }
        else parts.getOrNull(index)?.let { aside { related.open(it.bvid) } }
    }

    // ---- menu ----

    private fun loadMine(id: String) {
        if (!Api.loggedIn) return
        lifecycleScope.launch {
            try { val m = Api.mine(id); if (id == nowPlaying()) { mine = m; draw() } } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("SofaBili", "no likes: $e") }
        }
        lifecycleScope.launch {
            try { Api.loadLater(); draw() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("SofaBili", "no watch later: $e") }
        }
    }

    private fun later() { parts.getOrNull(index)?.let { toggleLater(this, it.bvid) { draw() } } }

    /** The buttons for what is playing. */
    private fun draw() {
        if (panel.visibility != View.VISIBLE) return
        val part = parts.getOrNull(index)
        val own = season == null && Api.loggedIn && part != null
        panel.set(buildList {
            if (parts.size > 1) add(Control("parts", 0, "選集", 0))
            if (season == null && part != null) add(Control("related", 0, "相關影片", 0))
            about?.takeIf { season == null && it.mid != 0L }?.let { add(Control("owner", 0, it.owner, 0)) }
            if (parts.size > 1) add(Control("prev", R.drawable.ic_prev, "上一集", 1))
            add(if (player.playWhenReady) Control("play", R.drawable.ic_pause, "暫停", 1) else Control("play", R.drawable.ic_start, "播放", 1))
            if (parts.size > 1 || queue != null) add(Control("next", R.drawable.ic_next, if (parts.size > 1 && index + 1 < parts.size) "下一集" else "下一部", 1))
            if (own) {
                val m = mine
                val coins = m?.coins ?: 0
                add(Control("like", R.drawable.ic_like, if (m?.liked == true) "已點讚" else "點讚", 2, m?.liked == true))
                add(Control("coin", R.drawable.ic_coin, if (coins > 0) "已投 $coins 枚" else "投幣", 2, coins > 0))
                add(Control("keep", R.drawable.ic_star, if (m?.kept == true) "已收藏" else "收藏", 2, m?.kept == true))
                val later = Api.inLater(part!!.bvid)
                add(Control("later", R.drawable.ic_later, if (later) "已加入稍後再看" else "稍後再看", 2, later))
            }
            add(Control("comments", R.drawable.ic_message, "留言", 2))
            add(Control("subtitle", if (subtitleOn != null) R.drawable.ic_subtitle else R.drawable.ic_subtitle_off, if (subtitleOn != null) "字幕：開" else if (!Api.loggedIn) "字幕：要登入" else if (subtitles?.isEmpty() == true) "沒有字幕" else "字幕：關", 2, subtitleOn != null))
            add(Control("danmaku", 0, if (danmaku.on) "彈幕：開" else "彈幕：關", 2, danmaku.on, "彈"))
            add(Control("settings", R.drawable.ic_settings, "設定", 2))
        })
        panel.more.text = if (panel.at == null) "按下鍵使用按鈕" else if (season == null && parts.size == 1) "再按下鍵看相關影片" else if (parts.size > 1) "再按下鍵選集" else ""
    }

    private fun press(id: String) {
        when (id) {
            "parts" -> openParts()
            "related" -> parts.getOrNull(index)?.let { aside { related.open(it.bvid) } }
            "owner" -> about?.let { OwnerActivity.open(this, it.mid) }
            "prev" -> if (index > 0) choose(index - 1) else toast("這是第一集")
            "play" -> player.playWhenReady = !player.playWhenReady
            "next" -> if (index + 1 < parts.size) choose(index + 1) else if (queue != null) skipAhead() else toast("這是最後一集")
            "like" -> like()
            "coin" -> coin()
            "keep" -> keep()
            "later" -> later()
            "comments" -> openComments()
            "subtitle" -> toggleSubtitle()
            "danmaku" -> { danmaku.on = !danmaku.on; prefs.edit().putBoolean("danmaku", danmaku.on).apply(); danmaku.kick(); loadDanmaku() }
            "settings" -> openSettings()
        }
        showPanel()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    /** Leaves this video for the next one of the list it was opened from. */
    private fun skipAhead() {
        lifecycleScope.launch {
            val v = try { queue?.next() } catch (e: CancellationException) { throw e } catch (e: Exception) { toast(explain(e)); return@launch }
            if (v == null) { toast("後面沒有影片了"); return@launch }
            save(); started = false; pending = true
            playNext()
        }
    }

    private fun toggleSubtitle() {
        val all = subtitles
        if (subtitleOn != null) pickSubtitle(null)
        else if (!Api.loggedIn) toast("登入後才能看字幕")
        else if (all == null) { toast("字幕還沒讀到，再試一次"); parts.getOrNull(index)?.let { loadSubtitles(it) } }
        else if (all.isEmpty()) toast("這部沒有字幕")
        else pickSubtitle(all.preferred(prefs.getString("subtitle", null)) ?: all.first())
    }

    private fun like() {
        val id = parts.getOrNull(index)?.bvid ?: return
        val now = mine
        if (liking || now == null) { if (now == null) { loadMine(id); Toast.makeText(this, "還在讀取，請稍後再按", Toast.LENGTH_SHORT).show() }; return }
        liking = true
        lifecycleScope.launch {
            try {
                Api.like(id, !now.liked)
                if (id == nowPlaying()) { mine = (mine ?: now).copy(liked = !now.liked); draw() }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                Toast.makeText(this@PlayerActivity, "沒有成功：${explain(e)}", Toast.LENGTH_LONG).show()
            } finally { liking = false }
        }
    }

    private fun keep() {
        val id = parts.getOrNull(index)?.bvid ?: return
        FolderDialog(this, id) { kept -> if (id == nowPlaying()) { mine = (mine ?: Mine(false, false, 0)).copy(kept = kept); draw() } }.show()
    }

    private fun coin() {
        val id = parts.getOrNull(index)?.bvid ?: return
        askCoins(this, id, { id == nowPlaying() }) { n -> if (id == nowPlaying()) { mine = (mine ?: Mine(false, false, 0)).copy(coins = n); draw() } }
    }

    private fun openSettings() {
        val s = streams ?: return
        preview.hide(); subtitle.alpha = 1f
        aside { menu.open("設定") { settings(s) } }
    }

    private fun settings(s: Streams) = buildList {
        add(menu.choice("畫質", s.video.map { it.name to it.id }, quality?.id) { id ->
            prefs.edit().putInt("quality", id!!).apply()
            play(player.currentPosition, keep = true)
        })
        // Lasts until the player is left, like the phone app.
        add(menu.choice("倍速", listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).map { speedName(it) to it }, player.playbackParameters.speed) { player.setPlaybackSpeed(it); danmaku.speed = it })
        val all = subtitles.orEmpty()
        if (all.isEmpty()) add(Row("字幕", if (!Api.loggedIn) "登入後才能看字幕" else if (subtitles == null) "還沒讀到，按一下重試" else "這部沒有字幕") {
            if (subtitles == null) parts.getOrNull(index)?.let { loadSubtitles(it) }
        }) else add(menu.choice("字幕", listOf<Pair<String, Subtitle?>>("關" to null) + all.map { "\u2068${it.name}\u2069" + (if (it.made) "（自動產生）" else "") to it }, subtitleOn) { pickSubtitle(it) })
        add(Row("彈幕", if (danmaku.on) "開" else "關", "›") { menu.push("彈幕") {
            menu.danmakuRows(danmaku, prefs) { loadDanmaku() } + (if (Api.loggedIn) listOf(Row("寫一則彈幕") { writeDanmaku() }) else emptyList())
        } })
        add(menu.switch("自動連播", autoplay) { on ->
            prefs.edit().putBoolean("autoplay", on).apply()
            if (!on && pending) { stopCount(); pending = false; leave() }
        })
        if (season != null) add(menu.switch("片頭片尾跳過按鈕", prefs.getBoolean("skips", true)) { on ->
            prefs.edit().putBoolean("skips", on).apply()
            if (on && marks.isEmpty()) loadMarks(s)
        })
    }

    /** The comment belongs to the moment the button was pressed, so the picture waits there. */
    private fun writeDanmaku() {
        val part = parts.getOrNull(index) ?: return
        val at = player.currentPosition
        val resume = player.playWhenReady && !pending
        menu.close(); fit()
        if (resume) player.pause()
        WriteDialog(this, "danmaku ${part.cid}", "彈幕", "彈幕會出現在 ${clock((at / 1000).toInt())}", 100) { text ->
            Api.sendDanmaku(part, at, text)
            if (danmaku.on) danmaku.push(Danmaku(at.toInt(), 1, Color.WHITE, text))
            else Toast.makeText(this, "你的彈幕顯示是關的，要打開才看得到", Toast.LENGTH_LONG).show()
        }.apply {
            setOnDismissListener { if (resume && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) player.play() }
        }.show()
    }

    private fun speedName(x: Float) = (if (x % 1f == 0f) x.toInt().toString() else x.toString()) + " 倍"

    // ---- remote control ----

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (menu.isOpen && e.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return menu.key(e) || super.dispatchKeyEvent(e)
        if (comments.isOpen && e.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return comments.key(e) || super.dispatchKeyEvent(e)
        if (related.isOpen && e.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return related.key(e) || super.dispatchKeyEvent(e)
        if (episodes.isOpen && e.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return episodes.key(e) || super.dispatchKeyEvent(e)
        if (pending) return pendingKey(e)
        val down = e.action == KeyEvent.ACTION_DOWN
        if (panel.visibility == View.VISIBLE && panel.at != null && !failed) {
            when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (down) { panel.move(-1); showPanel() }
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) { panel.move(1); showPanel() }
                KeyEvent.KEYCODE_DPAD_UP -> if (down) { panel.at = null; showPanel() }
                KeyEvent.KEYCODE_DPAD_DOWN -> if (down && e.repeatCount == 0) openMore()
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (down && e.repeatCount == 0) panel.at?.let { press(it) }
                KeyEvent.KEYCODE_BACK -> if (down && e.repeatCount == 0) hidePanel()
                KeyEvent.KEYCODE_MENU -> if (down && e.repeatCount == 0) openSettings()
                else -> return super.dispatchKeyEvent(e)
            }
            return true
        }
        // Back first clears the screen, then leaves.
        if (e.keyCode == KeyEvent.KEYCODE_BACK && panel.visibility == View.VISIBLE && started && !failed) { if (down && e.repeatCount == 0) hidePanel(); return true }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (down && e.repeatCount == 0) {
                    val m = mark
                    if (failed) play(player.currentPosition)
                    else if (m != null && skipButton.visibility == View.VISIBLE && e.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) skip(m)
                    else { player.playWhenReady = !player.playWhenReady; showPanel() }
                }
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> if (down) seek(-1, e.repeatCount)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> if (down) seek(1, e.repeatCount)
            KeyEvent.KEYCODE_DPAD_UP -> if (down) {
                if (System.currentTimeMillis() < resumeUntil) { resumeUntil = 0; hideAt = 0; player.seekTo(resumeTo) }
                showPanel()
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> if (down && e.repeatCount == 0) {
                // This one cannot be played, but maybe another can.
                if (failed) { if (parts.size > 1) openParts() } else { showPanel(); panel.at = "play"; showPanel() }
            }
            KeyEvent.KEYCODE_MENU -> if (down && e.repeatCount == 0) openSettings()
            else -> return super.dispatchKeyEvent(e)
        }
        return true
    }

    /** Moves the marker right away and seeks once the presses stop; holding the key speeds up. */
    private fun seek(direction: Int, repeats: Int) {
        val length = player.duration
        if (failed || length <= 0) return
        val step = if (repeats > 20) 30_000 else 10_000
        val from = if (target == C.TIME_UNSET) player.currentPosition else target
        target = (from + direction * step).coerceIn(0, maxOf(0, length - 1000))
        showPanel()
        if (panel.visibility == View.VISIBLE) { panel.at = null; panel.winding = true; head.visibility = View.GONE; preview.show(target); subtitle.alpha = 0f }
        seekJob?.cancel()
        // Long enough to look at the pictures and press again.
        seekJob = lifecycleScope.launch { delay(700); player.seekTo(target); target = C.TIME_UNSET }
    }

    /** The preview stays until the picture itself is there. */
    private fun endPreview() {
        if (target != C.TIME_UNSET || player.playbackState == Player.STATE_BUFFERING) return
        preview.hide(); subtitle.alpha = 1f
        if (panel.winding) { panel.winding = false; if (panel.visibility == View.VISIBLE) head.visibility = View.VISIBLE }
    }

    private fun hidePanel() { panel.visibility = View.GONE; head.visibility = View.GONE; panel.at = null }

    private fun showPanel() {
        if (menu.isOpen || comments.isOpen || related.isOpen || episodes.isOpen) return
        panel.visibility = View.VISIBLE; if (!panel.winding) head.visibility = View.VISIBLE
        hideAt = maxOf(System.currentTimeMillis() + if (panel.at == null) 4000 else 7000, resumeUntil); tick()
    }

    private fun tick() {
        offerSkip(); endPreview()
        if (pending) {
            val busy = menu.isOpen || related.isOpen || episodes.isOpen || comments.isOpen && !endedReading || !hasWindowFocus() || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (busy) stopCount() else if (countJob?.isActive != true) countDown()
            return
        }
        loadDanmaku()
        if (player.isPlaying && System.currentTimeMillis() - savedAt > 15_000) save()
        if (player.isPlaying && System.currentTimeMillis() > hideAt && hasWindowFocus()) hidePanel()
        if (panel.visibility != View.VISIBLE) return
        val length = player.duration.coerceAtLeast(0)
        val at = if (target == C.TIME_UNSET) player.currentPosition else target
        panel.bar.run { setDuration(length); setPosition(at); setBufferedPosition(player.bufferedPosition) }
        panel.time.text = clock((at / 1000).toInt()) + if (player.playbackState == Player.STATE_READY && !player.playWhenReady) "　已暫停" else ""
        panel.note.text = if (System.currentTimeMillis() < resumeUntil) resumeText else ""
        val speed = player.playbackParameters.speed
        panel.length.text = listOfNotNull(speedName(speed).takeIf { speed != 1f }, quality?.name, clock((length / 1000).toInt())).joinToString("　·　")
        draw()
    }

    // Another video may be opened from here, so let go of the decoder meanwhile; the position stays.
    override fun onStop() { super.onStop(); player.pause(); save(); player.stop() }
    override fun onStart() {
        super.onStart()
        if (!pending && !failed && player.mediaItemCount > 0 && player.playbackState == Player.STATE_IDLE) { player.prepare(); showPanel() }
    }
    override fun onDestroy() { player.release(); super.onDestroy() }
}
