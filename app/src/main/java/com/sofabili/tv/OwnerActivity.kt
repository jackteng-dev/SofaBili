package com.sofabili.tv

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** An uploader: who it is and all their videos. */
class OwnerActivity : ComponentActivity() {
    companion object {
        fun open(c: Context, mid: Long) = c.startActivity(Intent(c, OwnerActivity::class.java).putExtra("mid", mid))
    }
    private val orders = listOf("最新發布" to "pubdate", "最多播放" to "views")
    private val mid by lazy { intent.getLongExtra("mid", 0) }
    private lateinit var face: ImageView
    private lateinit var name: TextView
    private lateinit var numbers: TextView
    private lateinit var sign: TextView
    private lateinit var follow: TextView
    private lateinit var tabRow: LinearLayout
    private lateinit var grid: RecyclerView
    private lateinit var info: TextView
    private val adapter = VideoAdapter { loadMore() }
    private var known = false
    private var followed = false
    private var changing = false
    private var tab = 0
    private var page = 0
    private var hasMore = false
    private var failed = false
    private var job: Job? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        face = ImageView(this).apply { setImageResource(R.drawable.ic_me); setColorFilter(LIGHT) }
        name = label(20f, INK).apply { typeface = Typeface.DEFAULT_BOLD }
        numbers = label(12f, GRAY)
        sign = label(12f, LIGHT)
        follow = chip(this, "", bold = true).apply {
            visibility = View.INVISIBLE
            setOnFocusChangeListener { _, _ -> paintFollow() }
            setOnClickListener { if (followed) confirmUnfollow() else setFollowed(true) }
        }
        tabRow = LinearLayout(this)
        orders.forEachIndexed { i, (title, _) ->
            tabRow.addView(chip(this, title).apply {
                setOnClickListener { openTab(i) }
                setOnFocusChangeListener { _, _ -> paintTabs() }
            }, LinearLayout.LayoutParams(-2, dp(28)).apply { marginEnd = dp(8) })
        }
        grid = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@OwnerActivity.adapter
            itemAnimator = null
            isFocusable = false
            clipToPadding = false; clipChildren = false
            setPadding(dp(27), dp(8), dp(27), dp(24))
        }
        info = label(16f, GRAY, 4).apply { gravity = Gravity.CENTER }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(PAGE)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(BAR)
                setPadding(dp(32), dp(16), dp(32), dp(6))
                clipToPadding = false // the selected tab reaches into the margin
                addView(LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(face, LinearLayout.LayoutParams(dp(58), dp(58)))
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        fun line(v: View, top: Int) = addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })
                        line(name, 0); line(numbers, 7); line(sign, 6)
                    }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(16); marginEnd = dp(16) })
                    addView(follow, LinearLayout.LayoutParams(-2, dp(34)))
                })
                // The words, not their padding, line up with the picture above.
                addView(tabRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); marginStart = -dp(14) })
            })
            addView(FrameLayout(context).apply {
                addView(grid, FrameLayout.LayoutParams(-1, -1)); addView(info, FrameLayout.LayoutParams(-1, -1))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        tabRow.getChildAt(0).requestFocus()
        loadOwner()
        openTab(0)
    }

    private fun loadOwner() {
        lifecycleScope.launch {
            try {
                val o = Api.owner(mid)
                known = true
                name.text = o.name; sign.text = o.sign
                numbers.text = "${count(o.fans)} 粉絲　${count(o.videos)} 部影片"
                followed = o.followed
                if (Api.loggedIn && Api.me?.mid != mid) follow.visibility = View.VISIBLE
                paintFollow()
                face.clearColorFilter()
                face.load(o.face + "@160w_160h_1c.webp") { transformations(CircleCropTransformation()) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                name.text = if (e is ApiException && e.code == -404) "找不到這位 UP 主" else explain(e)
            }
        }
    }

    private fun paintFollow() {
        val f = follow.isFocused
        follow.text = if (followed) "已關注" else "＋ 關注"
        follow.setTextColor(if (f) Color.WHITE else if (followed) GRAY else PINK)
        follow.background = rounded(if (f) PINK else CARD, dp(17).toFloat(), dp(1), if (f || !followed) PINK else LINE)
    }

    private fun setFollowed(on: Boolean) {
        if (changing) return
        changing = true
        lifecycleScope.launch {
            try {
                Api.follow(mid, on)
                followed = on; paintFollow()
                Toast.makeText(this@OwnerActivity, if (on) "已關注 ${name.text}" else "已取消關注", Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                Toast.makeText(this@OwnerActivity, "沒有成功：${explain(e)}", Toast.LENGTH_LONG).show()
            } finally { changing = false }
        }
    }

    private fun confirmUnfollow() = confirm(this, "要取消關注「${name.text}」嗎？", "", "取消關注") { setFollowed(false) }

    private fun openTab(i: Int) {
        tab = i; page = 0; hasMore = true
        paintTabs()
        job?.cancel()
        adapter.clear()
        loadMore()
    }

    private fun loadMore() {
        if (!hasMore || job?.isActive == true) return
        failed = false
        if (adapter.itemCount == 0) say("載入中…")
        job = lifecycleScope.launch {
            try {
                val p = Api.ownerVideos(mid, orders[tab].second, page + 1)
                val first = page == 0
                page++; hasMore = p.hasMore
                adapter.add(p.items)
                if (adapter.itemCount == 0) { if (!hasMore) say("這位 UP 主還沒有公開的影片") }
                else {
                    info.visibility = View.GONE
                    // Straight to the videos, unless the tabs are being moved through.
                    if (first && currentFocus === tabRow.getChildAt(tab)) grid.post { card()?.requestFocus() }
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                if (adapter.itemCount == 0) { failed = true; say("${explain(e)}\n\n按確認鍵重試") }
                else { hasMore = false; Toast.makeText(this@OwnerActivity, explain(e), Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun say(text: String) { info.text = text; info.visibility = View.VISIBLE }

    /** The first video in sight. */
    private fun card(): VideoCard? =
        (grid.findViewHolderForAdapterPosition((grid.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()) as? VideoAdapter.Row)?.cards?.first()

    private fun paintTabs() {
        for (i in 0 until tabRow.childCount) (tabRow.getChildAt(i) as TextView).apply {
            setTextColor(if (isFocused) Color.WHITE else if (i == tab) PINK else GRAY)
            typeface = if (i == tab) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            background = if (isFocused) rounded(PINK, dp(14).toFloat()) else null
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val f = currentFocus
        if (e.action == KeyEvent.ACTION_DOWN && f != null) {
            val inTabs = f.parent === tabRow
            when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (failed && f !== follow && e.repeatCount == 0) { if (!known) loadOwner(); openTab(tab); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (f === follow) return tabRow.getChildAt(tab).requestFocus()
                    if (inTabs) { card()?.requestFocus(); return true }
                }
                // The button is up from the tabs, or right of the last one.
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (f === follow || f === tabRow.getChildAt(tabRow.childCount - 1)) { follow.requestFocus(); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> if (f === follow) return tabRow.getChildAt(tab).requestFocus()
                KeyEvent.KEYCODE_DPAD_UP -> if (f === follow) return true else if (inTabs) { follow.requestFocus(); return true } else if (f.focusSearch(View.FOCUS_UP)?.parent === tabRow) return tabRow.getChildAt(tab).requestFocus()
                // Back from further down returns to the top first.
                KeyEvent.KEYCODE_BACK -> if (e.repeatCount == 0 && (grid.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition() > 0) {
                    grid.scrollToPosition(0); tabRow.getChildAt(tab).requestFocus(); return true
                }
            }
        }
        return super.dispatchKeyEvent(e)
    }
}
