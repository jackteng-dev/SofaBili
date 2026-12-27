package com.sofabili.tv

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class App : Application() {
    override fun onCreate() { super.onCreate(); Theme.init(this); Region.init(this); Api.init(this) }
}

class MainActivity : ComponentActivity() {
    private enum class Nav(val text: String, val icon: Int) {
        HOME("首頁", R.drawable.ic_home), FOLLOW("關注", R.drawable.ic_follow), FAV("收藏", R.drawable.ic_star),
        MESSAGE("訊息", R.drawable.ic_message), ME("我的", R.drawable.ic_me),
        REGION("跨區", R.drawable.ic_globe)
    }
    /** A tab loads pages of videos, shows something else, or has a second row of tabs; with none of these it is not built yet. */
    private class Tab(val title: String, val member: Boolean = false, val show: (() -> Unit)? = null, val children: List<Tab>? = null, val notices: (suspend (Int) -> NoticePage)? = null, val load: (suspend (Int) -> Page)? = null)
    private val searchOrders = listOf("綜合" to "totalrank", "最多播放" to "click", "最新發布" to "pubdate")

    private val homeTabs = listOf(Tab("直播", children = listOf(Tab("推薦") { Api.liveRooms(0, it) }, Tab("我的關注", member = true, load = Api::followedRooms)) +
        listOf("網遊" to 2, "手遊" to 3, "單機遊戲" to 6, "虛擬主播" to 9, "娛樂" to 1, "生活" to 10, "知識" to 11, "賽事" to 13)
            .map { (name, area) -> Tab(name) { Api.liveRooms(area, it) } }), Tab("推薦", load = Api::recommended), Tab("熱門", load = Api::popular),
        Tab("追番", children = listOf(Tab(MY_ANIME, member = true) { Api.followedSeasons(1, it) }, Tab("港澳台") { Api.regional(false, it) }, Tab("番劇") { Api.seasons(1, it) }, Tab("國創") { Api.seasons(4, it) })),
        Tab("影視", children = listOf(Tab(MY_SERIES, member = true) { Api.followedSeasons(2, it) }, Tab("港澳台") { Api.regional(true, it) }, Tab("電影") { Api.seasons(2, it) }, Tab("電視劇") { Api.seasons(5, it) },
            Tab("紀錄片") { Api.seasons(3, it) }, Tab("綜藝") { Api.seasons(7, it) })))

    private lateinit var avatar: ImageView
    private lateinit var search: EditText
    private lateinit var mic: ImageView
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) speak() else Toast.makeText(this, "要允許使用麥克風才能語音搜尋\n也可以到電視的設定裡，在應用程式的權限打開", Toast.LENGTH_LONG).show()
    }
    private lateinit var tabRow: LinearLayout
    private lateinit var subRow: LinearLayout
    private lateinit var grid: RecyclerView
    private lateinit var info: LinearLayout
    private lateinit var notices: NoticeList
    private val navViews = LinkedHashMap<Nav, LinearLayout>()
    private val adapter = VideoAdapter { loadMore() }
    private var nav = Nav.HOME
    private var searching = false
    private var recolouring = false
    private var focusFirstVideo = false
    private var tabs = emptyList<Tab>()
    private var tab = 0
    private var sub = 0
    /** The tab whose list is on screen. */
    private var current: Tab? = null
    private var page = 0
    private var hasMore = false
    private var pageJob: Job? = null
    private var moreJob: Job? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(buildUi())
        lifecycleScope.launch {
            try { Api.refreshMe() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
            showAvatar()
        }
        if (state?.getBoolean("look") == true) {
            // Just rebuilt in the other colours: go back to the switch.
            select(Nav.ME)
            val at = tabs.indexOfFirst { it.title == "外觀" }
            if (at >= 0) { openTab(at); info.getChildAt(1)?.requestFocus(); return }
        }
        select(Nav.HOME)
        navViews[Nav.HOME]!!.requestFocus()
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putBoolean("look", recolouring)
    }

    // ---- layout ----

    private fun buildUi(): View {
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(BAR)
            setPadding(0, dp(18), 0, dp(12))
        }
        avatar = ImageView(this).apply { setImageResource(R.drawable.ic_me); setColorFilter(LIGHT) }
        side.addView(avatar, LinearLayout.LayoutParams(dp(42), dp(42)).apply { bottomMargin = dp(22) })
        Nav.entries.forEach { n ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isFocusable = true; isClickable = true
                addView(ImageView(context).apply { setImageResource(n.icon) }, LinearLayout.LayoutParams(dp(25), dp(25)))
                addView(label(11f, GRAY).apply { text = n.text }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
                setOnClickListener { select(n) }
                setOnFocusChangeListener { _, _ -> paintNav() }
            }
            navViews[n] = item
            side.addView(item, LinearLayout.LayoutParams(dp(66), dp(62)).apply { bottomMargin = dp(8) })
        }

        search = EditText(this).apply {
            textSize = 13f; setTextColor(INK); setHintTextColor(LIGHT)
            hint = "搜尋影片、UP 主"
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            val d = getDrawable(R.drawable.ic_search)!!.mutate().apply { setTint(GRAY); setBounds(0, 0, dp(18), dp(18)) }
            setCompoundDrawablesRelative(d, null, null, null)
            compoundDrawablePadding = dp(8)
            fun paint(f: Boolean) {
                background = rounded(CARD, dp(18).toFloat(), dp(if (f) 3 else 1), if (f) PINK else LINE)
                setPadding(dp(14), 0, dp(14), 0)
            }
            paint(false)
            setOnFocusChangeListener { _, f -> paint(f) }
            setOnClickListener {
                if (!searching) hotSearches()
                // A field with a click listener does not open the keyboard by itself for the remote's OK key.
                getSystemService(InputMethodManager::class.java).showSoftInput(this, 0)
            }
            setOnEditorActionListener { _, _, _ -> runSearch(text.toString()); true }
        }
        mic = ImageView(this).apply {
            setImageResource(R.drawable.ic_mic)
            contentDescription = "語音搜尋"
            isFocusable = true; isClickable = true
            setPadding(dp(8), dp(8), dp(8), dp(8))
            fun paint(f: Boolean) { background = rounded(if (f) PINK else CARD, dp(17).toFloat(), dp(1), if (f) PINK else LINE); setColorFilter(if (f) Color.WHITE else GRAY) }
            paint(false)
            setOnFocusChangeListener { _, f -> paint(f) }
            setOnClickListener { speak() }
        }
        tabRow = LinearLayout(this)
        subRow = LinearLayout(this).apply { visibility = View.GONE }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BAR)
            addView(LinearLayout(context).apply {
                addView(search, LinearLayout.LayoutParams(0, dp(34), 1f))
                addView(mic, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginStart = dp(10) })
            }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(14), dp(14), dp(24), dp(4)) })
            addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false; isFocusable = false; addView(tabRow)
            }, LinearLayout.LayoutParams(-1, dp(38)))
            addView(subRow, LinearLayout.LayoutParams(-1, dp(38)))
        }
        grid = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@MainActivity.adapter
            itemAnimator = null
            isFocusable = false
            clipToPadding = false; clipChildren = false
            setPadding(dp(9), dp(8), dp(19), dp(24))
        }
        notices = NoticeList(this) { loadMore() }
        info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        val body = FrameLayout(this).apply {
            addView(grid, FrameLayout.LayoutParams(-1, -1)); addView(notices, FrameLayout.LayoutParams(-1, -1)); addView(info, FrameLayout.LayoutParams(-1, -1))
        }
        val main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header); addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        return LinearLayout(this).apply { setBackgroundColor(PAGE); addView(side, LinearLayout.LayoutParams(dp(84), -1)); addView(main, LinearLayout.LayoutParams(0, -1, 1f)) }
    }

    private fun paintNav() = navViews.forEach { (n, v) ->
        val on = n == nav && !searching
        val color = if (v.isFocused) Color.WHITE else if (on) PINK else GRAY
        v.background = if (v.isFocused) rounded(PINK, dp(10).toFloat()) else null
        (v.getChildAt(0) as ImageView).setColorFilter(color)
        (v.getChildAt(1) as TextView).setTextColor(color)
    }

    private fun paintTabs() { paint(tabRow, tab); paint(subRow, sub) }
    private fun paint(row: LinearLayout, on: Int) {
        for (i in 0 until row.childCount) (row.getChildAt(i) as TextView).apply {
            setTextColor(if (isFocused) Color.WHITE else if (i == on) PINK else GRAY)
            typeface = if (i == on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            background = if (isFocused) rounded(PINK, dp(14).toFloat()) else null
        }
    }

    private fun showAvatar() {
        val me = Api.me
        if (me == null) { avatar.setImageResource(R.drawable.ic_me); avatar.setColorFilter(LIGHT) }
        else { avatar.clearColorFilter(); avatar.load(me.face + "@128w_128h_1c.webp") { transformations(CircleCropTransformation()) } }
    }

    // ---- pages ----

    private fun select(n: Nav) {
        nav = n
        searching = false
        search.setText("")
        reset()
        when (n) {
            Nav.HOME -> { setTabs(homeTabs, 1); openTab(1) }
            Nav.FAV -> membersOnly(n) {
                val list = Api.folders()
                if (list.isEmpty()) message("還沒有收藏夾")
                else {
                    setTabs(list.map { f -> Tab(f.title) { Api.favorites(f.id, it) } }, 0); openTab(0)
                    fun here() = nav == Nav.FAV && !searching
                    // Holding OK on a folder deletes it.
                    list.forEachIndexed { i, f ->
                        tabRow.getChildAt(i).setOnLongClickListener {
                            askDeleteFolder(this@MainActivity, f.id, ::here) { if (here()) { navViews[Nav.FAV]?.requestFocus(); select(Nav.FAV) } }
                            true
                        }
                    }
                }
            }
            Nav.FOLLOW -> membersOnly(n) { setTabs(listOf(Tab("最新影片", load = Api::following), Tab("UP 主", notices = Api::followedOwners, load = null)), 0); openTab(0) }
            Nav.ME -> if (!Api.loggedIn) guest() else membersOnly(n) {
                setTabs(listOf(Tab("觀看紀錄", load = Api::history), Tab(LATER, load = Api::watchLater), Tab("帳號", show = ::account, load = null), Tab("外觀", show = ::look, load = null)), 0)
                openTab(0)
            }
            Nav.REGION -> { setTabs(listOf(Tab("跨區設定", show = { region() }, load = null)), 0); openTab(0) }
            Nav.MESSAGE -> membersOnly(n) {
                val unread = try { Api.unread() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyMap() }
                setTabs(listOf("reply" to "回覆我的", "at" to "@我的", "like" to "收到的讚", "system" to "系統通知").map { (kind, title) ->
                    Tab(title + (unread[kind]?.takeIf { it > 0 }?.let { " $it" } ?: ""), notices = { Api.notices(kind, it) }, load = null)
                }, 0)
                openTab(0)
            }
        }
    }

    private fun reset() {
        paintNav()
        pageJob?.cancel(); moreJob?.cancel()
        adapter.clear(); notices.clear(); hasMore = false; focusFirstVideo = false
        setTabs(emptyList(), 0)
    }

    /** Runs [show] once logged in, asking for a login first when needed. */
    private fun membersOnly(n: Nav, show: suspend () -> Unit) {
        message("載入中…")
        pageJob = lifecycleScope.launch {
            try {
                if (Api.me == null) Api.refreshMe()
                if (Api.me != null) show()
                else if (n == Nav.ME) guest()
                else login { select(n) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                message(explain(e), "再試一次") { select(n) }
            }
        }
    }

    /** Without an account there is still the choice of colours. */
    private fun guest() {
        setTabs(listOf(Tab("登入", show = ::askLogin, load = null), Tab("外觀", show = ::look, load = null)), 0)
        openTab(0)
    }

    private fun askLogin() {
        message("載入中…")
        pageJob = lifecycleScope.launch {
            try { login { select(Nav.ME) } } catch (e: CancellationException) { throw e } catch (e: Exception) { message(explain(e), "再試一次") { askLogin() } }
        }
    }

    private fun hotSearches() {
        searching = true
        reset()
        message("輸入關鍵字，或收起鍵盤選擇上方的熱門搜尋")
        pageJob = lifecycleScope.launch {
            val words = try { Api.hotWords() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            words.forEach { w ->
                tabRow.addView(chip(this@MainActivity, w).apply {
                    setOnClickListener { runSearch(w) }
                    setOnFocusChangeListener { _, f -> setTextColor(if (f) Color.WHITE else GRAY); background = if (f) rounded(PINK, dp(14).toFloat()) else null }
                }, tabLayout())
            }
        }
    }

    private fun speak() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { askMic.launch(Manifest.permission.RECORD_AUDIO); return }
        VoiceDialog(this) { runSearch(it) }.show()
    }

    private fun runSearch(text: String) {
        val word = text.trim()
        if (word.isEmpty()) return
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(search.windowToken, 0)
        search.requestFocus() // the chip that was pressed is about to disappear
        if (search.text.toString() != word) search.setText(word)
        search.setSelection(search.length())
        searching = true
        reset()
        setTabs(searchOrders.map { (title, order) -> Tab(title) { Api.search(word, order, it) } } +
            Tab("番劇") { Api.searchSeasons(false, word, it) } + Tab("影視") { Api.searchSeasons(true, word, it) } +
            Tab("UP 主", notices = { Api.searchOwners(word, it) }, load = null), 0)
        openTab(0)
        focusFirstVideo = true
    }

    private fun tabLayout() = LinearLayout.LayoutParams(-2, dp(28)).apply { setMargins(dp(4), dp(4), dp(4), dp(6)) }

    /** The first video or notice in sight. */
    private fun firstCard(): View? {
        if (notices.size > 0) return notices.first()
        val row = (grid.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
        return (grid.findViewHolderForAdapterPosition(row) as? VideoAdapter.Row)?.cards?.first()
    }

    private fun setTabs(list: List<Tab>, selected: Int) {
        tabs = list; tab = selected; current = null
        fill(tabRow, list, ::openTab)
        subRow.removeAllViews(); subRow.visibility = View.GONE
        paintTabs()
    }

    private fun fill(row: LinearLayout, list: List<Tab>, open: (Int) -> Unit) {
        row.removeAllViews()
        list.forEachIndexed { i, t ->
            row.addView(chip(this, t.title).apply {
                setOnClickListener { open(i) }
                setOnFocusChangeListener { _, _ -> paintTabs() }
            }, tabLayout())
        }
    }

    private fun openTab(i: Int) {
        tab = i
        val children = tabs[i].children ?: emptyList()
        sub = children.indexOfFirst { Api.loggedIn || !it.member }.coerceAtLeast(0)
        fill(subRow, children) { n -> sub = n; paintTabs(); openList(children[n]) }
        subRow.visibility = if (children.isEmpty()) View.GONE else View.VISIBLE
        paintTabs()
        openList(children.getOrNull(sub) ?: tabs[i])
    }

    /** Only lists the user made are played through, not whatever the front page happens to show. */
    fun queueFrom(v: Video): Queue? {
        val load = current?.load ?: return null
        if (searching || nav != Nav.FAV && current?.title != LATER) return null
        return Queue(adapter.videos, v, page, hasMore, load)
    }

    override fun onResume() { super.onResume(); syncLater() }

    /** Drops what was just taken out of the open watch later list or list of followed seasons. */
    fun syncLater() {
        val wanted: (Video) -> Boolean = when (current?.title) {
            LATER -> { v -> Api.inLater(v.bvid) }
            MY_ANIME, MY_SERIES -> { v -> v.season !in Api.leftSeasons }
            else -> return
        }
        if (adapter.itemCount == 0) return
        val inside = grid.hasFocus()
        adapter.keep(wanted)
        if (adapter.itemCount == 0) message("這裡還沒有影片")
        if (inside) grid.post { if (!grid.hasFocus()) (firstCard() ?: tabRow.getChildAt(tab))?.requestFocus() }
    }

    private fun openList(t: Tab) {
        current = t
        moreJob?.cancel()
        pageJob?.cancel()
        adapter.clear(); notices.clear(); page = 0
        t.show?.let { hasMore = false; it(); return }
        if (t.load == null && t.notices == null) { hasMore = false; message("「${t.title}」還在製作中"); return }
        hasMore = true
        message("載入中…")
        loadMore()
    }

    private fun loadMore() {
        if (!hasMore || moreJob?.isActive == true) return
        val from = current ?: return
        moreJob = lifecycleScope.launch {
            try {
                if (from.notices != null) {
                    val p = from.notices.invoke(page + 1)
                    page++; hasMore = p.hasMore
                    notices.add(p.items)
                    // Seen now, so the unread count goes.
                    if (page == 1 && nav == Nav.MESSAGE && !searching) (tabRow.getChildAt(tab) as? TextView)?.text = from.title.substringBefore(' ')
                } else {
                    val p = from.load!!(page + 1)
                    page++; hasMore = p.hasMore
                    adapter.add(p.items)
                }
                if (adapter.itemCount + notices.size > 0) {
                    hideInfo()
                    if (focusFirstVideo) { focusFirstVideo = false; grid.post { firstCard()?.requestFocus() } }
                } else if (!hasMore) message(if (from.title == "UP 主") (if (searching) "找不到相關的 UP 主" else "你還沒有關注任何 UP 主") else if (searching) "找不到相關影片" else if (from.title == "我的關注") "你關注的主播現在都沒有開播" else if (from.notices != null) "目前沒有訊息" else "這裡還沒有影片")
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                hasMore = false
                if (adapter.itemCount + notices.size == 0) {
                    if (e is ApiException && e.code == -101) message("登入後才能看「${from.title}」", "去登入") { navViews[Nav.ME]!!.requestFocus(); select(Nav.ME) }
                    else message(explain(e), "再試一次") { openList(from) }
                }
                else Toast.makeText(this@MainActivity, explain(e), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun account() =
        message("已登入：${Api.me?.name}", "登出") { Api.logout(); showAvatar(); select(Nav.ME) }

    /** The switch for watching what is only for mainland China. Turning it on also tries the way there. */
    private fun region(focus: Boolean = false) {
        pageJob?.cancel()
        if (!Region.available) { message("這個安裝檔沒有設定跨區線路\n編譯前在 local.properties 填入 region.proxy 就能使用", "知道了") { navViews[nav]?.requestFocus() }; return }
        fun show(state: String) {
            val inside = focus || info.hasFocus()
            message((if (Region.on) "跨區已打開\n$state" else "跨區已關閉\n只限大陸的番劇和影視現在不能看"), if (Region.on) "關閉跨區" else "打開跨區") { Region.on = !Region.on; region(true) }
            if (inside) info.getChildAt(1)?.requestFocus()
        }
        if (!Region.on) { show(""); return }
        show("正在測試線路…")
        pageJob = lifecycleScope.launch {
            val start = System.currentTimeMillis()
            val state = try { "線路正常：${Api.mainlandPlace()}（${"%.1f".format((System.currentTimeMillis() - start) / 1000f)} 秒）\n大陸版和港澳台版都可以看" }
                catch (e: CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("SofaBili", "region check: $e"); "線路現在連不上，只限大陸的內容暫時不能看，其他不受影響" }
            show(state)
        }
    }

    private fun look() =
        message(if (Theme.dark) "目前是深色" else "目前是淺色", if (Theme.dark) "改成淺色" else "改成深色") {
            Theme.set(this, !Theme.dark); recolouring = true; recreate()
        }

    private suspend fun login(done: () -> Unit) {
        while (true) {
            val (url, key) = Api.newQr()
            info.removeAllViews(); info.visibility = View.VISIBLE
            info.addView(ImageView(this).apply { setImageBitmap(qr(url)) }, LinearLayout.LayoutParams(dp(200), dp(200)))
            val hint = label(15f, INK, 2).apply { text = "用手機 B 站 App 掃碼登入"; gravity = Gravity.CENTER }
            info.addView(hint, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14) })
            while (true) {
                delay(2000)
                when (Api.pollQr(key)) {
                    0 -> { Api.refreshMe(); showAvatar(); done(); return }
                    86090 -> hint.text = "已掃碼，請在手機上按確認"
                    86038 -> break
                }
            }
        }
    }

    private fun qr(text: String): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 400, 400, mapOf(EncodeHintType.MARGIN to 2))
        val px = IntArray(400 * 400) { if (m.get(it % 400, it / 400)) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, 400, 400, Bitmap.Config.RGB_565)
    }

    // ---- messages ----

    private fun hideInfo() { info.removeAllViews(); info.visibility = View.GONE }

    private fun message(text: String, button: String? = null, action: () -> Unit = {}) {
        info.removeAllViews(); info.visibility = View.VISIBLE
        info.addView(label(16f, GRAY, 4).apply { this.text = text; gravity = Gravity.CENTER })
        if (button != null) info.addView(chip(this, button).apply {
            fun paint(f: Boolean) { setTextColor(if (f) Color.WHITE else PINK); background = rounded(if (f) PINK else CARD, dp(17).toFloat(), dp(1), PINK) }
            paint(false)
            setOnFocusChangeListener { _, f -> paint(f) }
            setOnClickListener { action() }
        }, LinearLayout.LayoutParams(-2, dp(34)).apply { topMargin = dp(16) })
    }

    /** Back: from the videos to the tabs, then to the side menu, then out of the app. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val f = currentFocus
            if (f is VideoCard || f?.parent === notices) { grid.scrollToPosition(0); notices.scrollToPosition(0); (subRow.getChildAt(sub) ?: tabRow.getChildAt(tab))?.requestFocus(); return true }
            if (f != null && f !in navViews.values) { navViews[nav]!!.requestFocus(); return true }
        }
        // Right from the side menu goes straight to the videos (or the tabs when there are none).
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && event.action == KeyEvent.ACTION_DOWN && currentFocus in navViews.values) {
            if ((firstCard() ?: (if (nav == Nav.REGION && !searching) info.getChildAt(1) else null) ?: tabRow.getChildAt(tab))?.requestFocus() == true) return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) currentFocus?.let { f ->
            val inTabs = f.parent === tabRow || f.parent === subRow
            // Between the two rows, and from them down to the videos, always land on the selected or first item.
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && f.parent === subRow) return tabRow.getChildAt(tab)?.requestFocus() == true
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && inTabs) {
                val down = (if (f.parent === tabRow) subRow.getChildAt(sub) else null) ?: firstCard() ?: info.getChildAt(1)
                // With nothing below, stay here instead of jumping to the side menu.
                down?.requestFocus()
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && f.parent === notices && notices.down(f)) return true
            // Up from the button of a message goes back to the tabs.
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && f.parent === info &&
                (subRow.getChildAt(sub) ?: tabRow.getChildAt(tab))?.requestFocus() == true) return true
            // Entering the tabs lands on the selected one, not on whichever happens to be nearest.
            val way = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
                KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
                else -> 0
            }
            if (way != 0 && !inTabs && f !in navViews.values) {
                val row = f.focusSearch(way)?.parent
                if (row === tabRow) return tabRow.getChildAt(tab)?.requestFocus() == true
                if (row === subRow) return subRow.getChildAt(sub)?.requestFocus() == true
            }
            // Right on the last tab stays there instead of dropping into the videos.
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && inTabs && (f.parent as LinearLayout).run { f === getChildAt(childCount - 1) }) return true
        }
        return super.dispatchKeyEvent(event)
    }
}

fun explain(e: Throwable): String = when {
    e is ApiException && e.code in setOf(-351, -352, -412, 412) -> if (Api.loggedIn) "B 站暫時限制了這台裝置（${e.code}），請過一陣子再試" else "B 站限制了沒有登入的裝置（${e.code}）\n請到「我的」登入，或過一陣子再試"
    e is ApiException && e.code == -101 -> "還沒登入或登入已過期，請到「我的」登入"
    e is ApiException && "地区" in e.message.orEmpty() -> if (Region.on) "這個版本在你所在的地區不能看，跨區也沒有用\n可以到「港澳台」分頁找找看有沒有別的版本" else "這個版本在你所在的地區不能看" + if (Region.available) "\n可以到左側的「跨區」打開跨區" else ""
    e is ApiException && e.code == Api.NO_WAY -> "這個版本只限大陸，而跨區的線路現在連不上，請稍後再試"
    e is ApiException && e.code == -10403 && "会员" in e.message.orEmpty() -> "這一集需要大會員才能看"
    e is ApiException && e.code in setOf(-404, 62002, 62004) -> "這部影片已經不在了，可能被刪除或下架"
    e is ApiException -> "${e.message}（${e.code}）"
    else -> "連不上 B 站，請檢查網路"
}

private const val LATER = "稍後再看"
private const val MY_ANIME = "我的追番"
private const val MY_SERIES = "我的追劇"
