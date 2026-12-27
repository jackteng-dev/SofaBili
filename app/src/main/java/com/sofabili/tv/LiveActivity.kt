package com.sofabili.tv

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@UnstableApi
class LiveActivity : ComponentActivity(), Player.Listener {
    companion object {
        fun open(c: Context, v: Video) = c.startActivity(Intent(c, LiveActivity::class.java)
            .putExtra("room", v.room).putExtra("title", v.title).putExtra("line", listOf(v.owner, v.note).filter { it.isNotEmpty() }.joinToString("　")))
    }
    private val room by lazy { intent.getLongExtra("room", 0) }
    private val prefs by lazy { getSharedPreferences("player", MODE_PRIVATE) }
    private val status by lazy { label(18f, Color.WHITE, 4).apply { gravity = Gravity.CENTER } }
    private val line by lazy { label(14f, Color.WHITE).apply { maxWidth = dp(320) } }
    private val hint by lazy { label(14f, Color.WHITE) }
    private val sharpness by lazy { label(14f, Color.WHITE) }
    private lateinit var player: ExoPlayer
    private lateinit var frame: AspectRatioFrameLayout
    private lateinit var danmaku: DanmakuView
    private lateinit var spinner: ProgressBar
    private lateinit var panel: LinearLayout
    private lateinit var menu: SidePanel
    private var stream: LiveStream? = null
    private var playJob: Job? = null
    private var chatJob: Job? = null
    private var hideJob: Job? = null
    private var paused = false
    private var failed = false
    private var retries = 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val surface = SurfaceView(this)
        frame = AspectRatioFrameLayout(this).apply { addView(surface, FrameLayout.LayoutParams(-1, -1)) }
        val zero = SystemClock.uptimeMillis()
        danmaku = DanmakuView(this, { SystemClock.uptimeMillis() - zero }, { !paused && !failed })
        danmaku.restore(prefs)
        spinner = ProgressBar(this)
        menu = SidePanel(this) { showPanel() }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xD0000000.toInt(), 0))
            setPadding(dp(32), dp(40), dp(32), dp(22))
            addView(label(18f, Color.WHITE).apply { text = intent.getStringExtra("title") })
            addView(threeParts(line, hint, sharpness),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(frame, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            addView(danmaku, FrameLayout.LayoutParams(-1, -1))
            addView(spinner, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
            addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            addView(menu, FrameLayout.LayoutParams(dp(SIDE), -1, Gravity.END))
        })
        player = ExoPlayer.Builder(this).build()
        player.setVideoSurfaceView(surface)
        player.addListener(this)
    }

    override fun onStart() { super.onStart(); paused = false; play() }
    override fun onStop() { super.onStop(); halt() }
    override fun onDestroy() { player.release(); super.onDestroy() }

    /** Always joins at the present moment: a live stream cannot be resumed where it was left. */
    private fun play() {
        failed = false; status.text = ""
        spinner.visibility = View.VISIBLE
        showPanel()
        playJob?.cancel()
        playJob = lifecycleScope.launch {
            try {
                val s = Api.liveStream(room, prefs.getInt("live_quality", 400))
                stream = s
                showPanel()
                player.setMediaSource(progressive(s.urls, Api.LIVE_REFERER))
                player.prepare()
                player.playWhenReady = true
            } catch (e: CancellationException) { throw e } catch (e: Exception) { fail(explain(e)) }
        }
        if (chatJob?.isActive != true) chatJob = lifecycleScope.launch {
            LiveChat(room, { d -> danmaku.post { danmaku.push(d) } }, { runOnUiThread { ended() } }).run()
        }
        danmaku.kick()
    }

    private fun halt() { playJob?.cancel(); chatJob?.cancel(); player.stop() }

    private fun ended() { halt(); fail("直播結束了") }

    private fun fail(text: String) {
        failed = true
        spinner.visibility = View.GONE
        status.text = "$text\n\n按確認鍵重試，按返回鍵離開"
    }

    /** The stream address expires or the streamer reconnects now and then, so ask for a new one a few times first. */
    private fun again(why: String) {
        if (failed || paused) return
        Log.w("SofaBili", "live stream stopped: $why")
        if (retries++ < 3) { playJob?.cancel(); playJob = lifecycleScope.launch { spinner.visibility = View.VISIBLE; delay(1500); play() } }
        else { retries = 0; fail("直播中斷了") }
    }

    override fun onPlayerError(e: PlaybackException) = again(e.errorCodeName)
    override fun onPlaybackStateChanged(state: Int) {
        spinner.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
        if (state == Player.STATE_READY) retries = 0
        if (state == Player.STATE_ENDED) again("ended")
    }
    override fun onVideoSizeChanged(s: VideoSize) { if (s.height > 0) frame.setAspectRatio(s.width * s.pixelWidthHeightRatio / s.height) }

    private fun showPanel() {
        if (menu.isOpen) return
        line.text = listOf(intent.getStringExtra("line") ?: "", if (paused) "已暫停" else "").filter { it.isNotEmpty() }.joinToString("　")
        hint.text = "按下鍵選畫質與彈幕"
        sharpness.text = stream?.name ?: ""
        panel.visibility = View.VISIBLE
        hideJob?.cancel()
        hideJob = lifecycleScope.launch { delay(5000); if (!paused && !failed) panel.visibility = View.GONE }
    }

    private fun openMenu() {
        val s = stream ?: return
        var wanted: Int? = null
        panel.visibility = View.GONE
        menu.open("設定") {
            // The stream may have been opened again since, in another quality.
            listOf(menu.choice("畫質", s.options.map { (id, name) -> name to id }, wanted ?: s.quality) { wanted = it; prefs.edit().putInt("live_quality", it).apply(); play() }) + menu.danmakuRows(danmaku, prefs)
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (menu.isOpen && e.keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return menu.key(e) || super.dispatchKeyEvent(e)
        val down = e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (down) {
                if (failed || paused) { paused = false; retries = 0; play() } else { paused = true; halt(); spinner.visibility = View.GONE; showPanel() }
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) showPanel()
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> if (down) openMenu()
            else -> return super.dispatchKeyEvent(e)
        }
        return true
    }
}
