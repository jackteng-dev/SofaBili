package com.sofabili.tv

import android.os.SystemClock
import android.content.Context
import android.content.SharedPreferences
import android.text.Html
import android.text.format.DateUtils
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class Video(
    val bvid: String, val cid: Long, val title: String, val cover: String, val duration: Int,
    val owner: String, val views: Long, val danmaku: Long, val likes: Long,
    /** Seconds already watched, -1 when finished; null outside the history list. */
    val watched: Int? = null,
    /** Set for an anime, film or series: the card then opens its episode list. */
    val season: Long = 0,
    /** Set for a live room; [views] is then its popularity. */
    val room: Long = 0,
    /** Replace the length and the like count on the card. */
    val note: String = "", val badge: String = "",
    /** The uploader's id, or 0 when there is no page to go to. */
    val mid: Long = 0,
)
data class Season(
    val id: Long, val type: Int, val title: String, val cover: String, val meta: String, val about: String,
    val episodes: List<Part>, val siblings: List<Pair<Long, String>>,
)
data class LiveStream(val urls: List<String>, val quality: Int, val name: String, val options: List<Pair<Int, String>>)
class LiveChatInfo(val url: String, val hello: String)
/** [emotes] maps a word in the text to its picture and whether that is a large one. */
data class Comment(val id: Long, val name: String, val face: String, val text: String, val time: String, val likes: Long, var replies: Int,
    val pictures: List<String>, val emotes: Map<String, Pair<String, Boolean>>, val byOwner: Boolean, val pinned: Boolean) {
    /** Whether the list probably cannot show all of it. */
    val long get() = text.length > 130 || text.count { it == '\n' } > 5 || pictures.isNotEmpty()
}
/** Something others did that concerns the account. [bvid] is empty when it is not about a video. */
data class Notice(val id: Long, val name: String, val face: String, val action: String, val text: String, val quote: String,
    val time: String, val title: String, val cover: String, val bvid: String,
    /** Set when the row stands for an uploader. */
    val mid: Long = 0)
data class Owner(val name: String, val face: String, val sign: String, val fans: Long, val videos: Long, val followed: Boolean)
/** What a video is called and who made it. */
data class About(val title: String, val mid: Long, val owner: String)
/** What this account did with a video; [coins] is how many it gave. */
data class Mine(val liked: Boolean, val kept: Boolean, val coins: Int)
/** Coins given to a video so far, how many it can get from one account, and how many the account has. */
data class Coins(val given: Int, val limit: Int, val balance: Double, val owner: String)
data class NoticePage(val items: List<Notice>, val hasMore: Boolean)
/** [next] is null on the last page. */
data class CommentPage(val items: List<Comment>, val total: Int, val next: String?)
/** [fixed] is the default folder, which cannot be deleted. */
data class Folder(val id: Long, val title: String, val has: Boolean = false, val count: Int = 0, val fixed: Boolean = false)
data class Me(val mid: Long, val name: String, val face: String)
/** One playable file: a part of a video, or an episode ([ep] is then set). */
data class Part(val cid: Long, val title: String, val duration: Int, val bvid: String, val ep: Long = 0, val badge: String = "", val cover: String = "")
data class Quality(val id: Int, val name: String, val urls: List<String>)
/** [marks] is where the opening and ending are, when Bilibili says so. */
data class Streams(val video: List<Quality>, val audio: List<String>, val preview: Boolean = false, val marks: List<Mark> = emptyList())
data class Page(val items: List<Video>, val hasMore: Boolean)

class ApiException(val code: Int, message: String) : IOException(message)

/** Keeps the login cookies in this app's private storage; they are only ever sent to bilibili.com. */
class PersistentCookies(private val prefs: SharedPreferences) : CookieJar {
    private val jar = HashMap<String, Cookie>()
    private val origin = "https://www.bilibili.com/".toHttpUrl()

    init {
        prefs.all.values.forEach { v -> Cookie.parse(origin, v as String)?.let { jar[it.name] = it } }
    }
    @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val e = prefs.edit()
        cookies.forEach { jar[it.name] = it; e.putString(it.name, it.toString()) }
        e.apply()
    }
    @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        return jar.values.filter { it.expiresAt > now && it.matches(url) }
    }
    fun put(name: String, value: String) = saveFromResponse(
        origin,
        listOf(Cookie.Builder().domain("bilibili.com").name(name).value(value)
            .expiresAt(System.currentTimeMillis() + 365L * 86400_000).build()),
    )
    @Synchronized fun has(name: String) = jar.containsKey(name)
    @Synchronized fun value(name: String) = jar[name]?.value
    @Synchronized fun clear() { jar.clear(); prefs.edit().clear().apply() }
}

object Api {
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
    const val REFERER = "https://www.bilibili.com/"
    const val LIVE_REFERER = "https://live.bilibili.com/"
    private const val BASE = "https://api.bilibili.com"
    private const val LIVE = "https://api.live.bilibili.com"
    private const val PASSPORT = "https://passport.bilibili.com/x/passport-login/web/qrcode"
    private val MIX = intArrayOf(46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49,
        33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13)

    private lateinit var cookies: PersistentCookies
    private lateinit var http: OkHttpClient
    /** The same by way of mainland China; see [Region]. */
    private val abroad by lazy { Region.through(http) }
    /** Cookie-free client for the video servers. */
    val media: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()

    private var mixKey = ""
    private var mixKeyAt = 0L
    var me: Me? = null
        private set

    fun init(context: Context) {
        cookies = PersistentCookies(context.getSharedPreferences("cookies", Context.MODE_PRIVATE))
        http = media.newBuilder().cookieJar(cookies).build()
    }

    private suspend fun get(url: String, params: Map<String, Any> = emptyMap(), okCodes: Set<Int> = setOf(0), form: Map<String, Any>? = null, mainland: Boolean = false): JSONObject =
        withContext(Dispatchers.IO) {
            val full = if (params.isEmpty()) url else "$url?${query(params)}"
            val request = Request.Builder().url(full).header("User-Agent", UA).header("Referer", REFERER).apply {
                if (form != null) post(FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v.toString()) } }.build())
            }.build()
            if (mainland) return@withContext ask(abroad, request, okCodes)
            try { ask(http, request, okCodes) } catch (e: ApiException) {
                if (!Region.on || form != null || !refusedHere(e, url)) throw e
                Log.i("SofaBili", "by way of the mainland: ${request.url.encodedPath}")
                try { ask(abroad, request, okCodes) } catch (x: ApiException) { throw x } catch (x: IOException) {
                    Log.w("SofaBili", "no way through the mainland: $x")
                    throw ApiException(NO_WAY, "")
                }
            }
        }

    /** The code for when the server in mainland China cannot be reached. */
    const val NO_WAY = -99001

    /** Seasons not meant for this region do not seem to exist at all. */
    private fun refusedHere(e: ApiException, url: String) = "地区" in e.message.orEmpty() || e.code == -404 && url == "$BASE/pgc/view/web/season"

    private fun ask(client: OkHttpClient, request: Request, okCodes: Set<Int>): JSONObject = client.newCall(request).execute().use { r ->
        if (!r.isSuccessful) throw ApiException(r.code, "伺服器回應 ${r.code}")
        val json = JSONObject(r.body!!.string())
        val code = json.optInt("code")
        if (code !in okCodes) throw ApiException(code, json.optString("message"))
        json
    }

    /** Where Bilibili thinks a visitor by way of the mainland server is. Asked without the login. */
    suspend fun mainlandPlace(): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("$BASE/x/web-interface/zone").header("User-Agent", UA).header("Referer", REFERER).build()
        ask(Region.through(media), request, setOf(0)).getJSONObject("data").run { "${optString("country")} ${optString("province")}".trim() }
    }

    private fun query(p: Map<String, Any>) = p.toSortedMap().entries.joinToString("&") {
        "${it.key}=${URLEncoder.encode(it.value.toString(), "UTF-8").replace("+", "%20")}"
    }

    private suspend fun signed(url: String, params: Map<String, Any>, form: Map<String, Any>? = null, mainland: Boolean = false): JSONObject {
        if (mixKey.isEmpty() || System.currentTimeMillis() - mixKeyAt > 3600_000) refreshMe()
        val q = query(params + ("wts" to System.currentTimeMillis() / 1000))
        val rid = MessageDigest.getInstance("MD5").digest((q + mixKey).toByteArray())
            .joinToString("") { "%02x".format(it) }
        return get("$url?$q&w_rid=$rid", form = form, mainland = mainland)
    }

    /** Loads the current user (null when logged out) and the request-signing key. */
    suspend fun refreshMe(): Me? {
        if (!cookies.has("buvid3")) {
            val d = get("$BASE/x/frontend/finger/spi").getJSONObject("data")
            cookies.put("buvid3", d.getString("b_3")); cookies.put("buvid4", d.getString("b_4"))
        }
        val d = get("$BASE/x/web-interface/nav", okCodes = setOf(0, -101)).getJSONObject("data")
        val w = d.getJSONObject("wbi_img")
        fun key(n: String) = w.getString(n).substringAfterLast('/').substringBefore('.')
        val raw = key("img_url") + key("sub_url")
        mixKey = MIX.map { raw[it] }.joinToString("")
        mixKeyAt = System.currentTimeMillis()
        me = if (d.optBoolean("isLogin")) Me(d.getLong("mid"), d.getString("uname"), https(d.getString("face"))) else null
        return me
    }

    suspend fun recommended(page: Int): Page {
        val a = signed("$BASE/x/web-interface/wbi/index/top/feed/rcmd",
            mapOf("ps" to 13, "fresh_type" to 4, "fresh_idx" to page, "fresh_idx_1h" to page))
            .getJSONObject("data").getJSONArray("item")
        return Page((0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("goto") == "av" }.map(::video), true)
    }

    suspend fun popular(page: Int): Page {
        val d = get("$BASE/x/web-interface/popular", mapOf("ps" to 21, "pn" to page)).getJSONObject("data")
        val a = d.getJSONArray("list")
        return Page((0 until a.length()).map { video(a.getJSONObject(it)) }, !d.optBoolean("no_more"))
    }

    /** Folders deleted just now, in case Bilibili still lists them for a moment. */
    private val gone = HashSet<Long>()

    suspend fun folders(): List<Folder> {
        val mid = me?.mid ?: return emptyList()
        val a = get("$BASE/x/v3/fav/folder/created/list-all", mapOf("up_mid" to mid)).optJSONObject("data")?.optJSONArray("list")
            ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it).run { Folder(getLong("id"), getString("title"), count = optInt("media_count"), fixed = optInt("attr") and 2 == 0) } }.filter { it.id !in gone }
    }

    /** The folders, each saying whether the video is in it. */
    suspend fun foldersFor(bvid: String): List<Folder> {
        val mid = (me ?: refreshMe())?.mid ?: throw ApiException(-101, "")
        val a = get("$BASE/x/v3/fav/folder/created/list-all", mapOf("up_mid" to mid, "type" to 2, "rid" to aid(bvid))).optJSONObject("data")?.optJSONArray("list")
            ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it).run { Folder(getLong("id"), getString("title"), optInt("fav_state") == 1) } }.filter { it.id !in gone }
    }

    suspend fun mine(bvid: String): Mine =
        get("$BASE/x/web-interface/archive/relation", mapOf("bvid" to bvid)).getJSONObject("data").run { Mine(optBoolean("like"), optBoolean("favorite"), optInt("coin")) }

    suspend fun coins(bvid: String): Coins {
        val video = get("$BASE/x/web-interface/view", mapOf("bvid" to bvid)).getJSONObject("data")
        val account = get("$BASE/x/web-interface/nav").getJSONObject("data")
        // Reposted videos (2) take one coin, original ones two.
        return Coins(mine(bvid).coins, if (video.optInt("copyright") == 2) 1 else 2, account.optDouble("money", 0.0), video.optJSONObject("owner")?.optString("name").orEmpty())
    }

    // These change the account, so only call them for a press of the button.
    suspend fun like(bvid: String, on: Boolean) {
        get("$BASE/x/web-interface/archive/like", form = mapOf("aid" to aid(bvid), "like" to if (on) 1 else 2, "csrf" to csrf()))
    }
    /** Coins are gone for good once given. */
    suspend fun giveCoins(bvid: String, count: Int) {
        get("$BASE/x/web-interface/coin/add", form = mapOf("aid" to aid(bvid), "multiply" to count, "select_like" to 0, "cross_domain" to true, "csrf" to csrf()))
    }
    suspend fun favorite(bvid: String, folder: Long, on: Boolean) {
        get("$BASE/x/v3/fav/resource/deal", form = mapOf("rid" to aid(bvid), "type" to 2, (if (on) "add_media_ids" else "del_media_ids") to folder, "csrf" to csrf()))
    }
    /** Makes a favourites folder and returns it. */
    suspend fun newFolder(title: String, secret: Boolean): Folder {
        val d = get("$BASE/x/v3/fav/folder/add", form = mapOf("title" to title, "intro" to "", "privacy" to if (secret) 1 else 0, "csrf" to csrf())).getJSONObject("data")
        return Folder(d.getLong("id"), d.optString("title").ifEmpty { title })
    }
    /** Deletes a folder with everything in it; there is no way back. */
    suspend fun deleteFolder(id: Long) {
        get("$BASE/x/v3/fav/folder/del", form = mapOf("media_ids" to id, "csrf" to csrf()))
        gone += id
    }
    private fun csrf() = cookies.value("bili_jct") ?: throw ApiException(-101, "")

    suspend fun favorites(folder: Long, page: Int): Page {
        val d = get("$BASE/x/v3/fav/resource/list",
            mapOf("media_id" to folder, "pn" to page, "ps" to 20, "platform" to "web")).getJSONObject("data")
        val a = d.optJSONArray("medias") ?: return Page(emptyList(), false)
        val items = (0 until a.length()).map { a.getJSONObject(it) }
            .filter { it.optInt("type") == 2 && it.optInt("attr") == 0 } // drops deleted videos
            .map {
                val c = it.optJSONObject("cnt_info")
                Video(it.getString("bvid"), it.optJSONObject("ugc")?.optLong("first_cid") ?: 0, it.getString("title"),
                    https(it.getString("cover")), it.optInt("duration"), it.optJSONObject("upper")?.optString("name") ?: "",
                    c?.optLong("play") ?: 0, c?.optLong("danmaku") ?: 0, 0, mid = it.optJSONObject("upper")?.optLong("mid") ?: 0)
            }
        return Page(items, d.optBoolean("has_more"))
    }

    val loggedIn get() = cookies.has("SESSDATA")
    // The watch later list, kept for a while so that every video opened does not read all of it again.
    private var later: HashSet<String>? = null
    private var laterRead = 0L
    fun inLater(bvid: String) = later?.contains(bvid) == true
    suspend fun loadLater() { if (later == null || SystemClock.elapsedRealtime() - laterRead > 600_000) watchLater(1) }

    /** Everything saved to watch later, last added first; Bilibili gives it in one piece. */
    suspend fun watchLater(page: Int): Page {
        val a = get("$BASE/x/v2/history/toview").optJSONObject("data")?.optJSONArray("list")
        val all = if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("bvid").isNotEmpty() }
        later = all.mapTo(HashSet()) { it.getString("bvid") }
        laterRead = SystemClock.elapsedRealtime()
        // Deleted videos have a negative state.
        return Page(all.filter { it.optInt("state") >= 0 }.map { o -> video(o).copy(watched = o.optInt("progress").takeIf { it != 0 }) }, false)
    }
    suspend fun setLater(bvid: String, on: Boolean) {
        get("$BASE/x/v2/history/toview/" + if (on) "add" else "del", form = mapOf("aid" to aid(bvid), "csrf" to csrf()))
        later?.run { if (on) add(bvid) else remove(bvid) }
    }

    private var historyCursor = Triple("0", "", "0")

    /** Watched videos and episodes, newest first. Pages must be read in order: each one says where the next starts. */
    suspend fun history(page: Int): Page {
        if (page == 1) historyCursor = Triple("0", "", "0")
        val d = get("$BASE/x/web-interface/history/cursor", mapOf("type" to "archive", "ps" to 20,
            "max" to historyCursor.first, "business" to historyCursor.second, "view_at" to historyCursor.third)).getJSONObject("data")
        d.optJSONObject("cursor")?.let { historyCursor = Triple(it.optString("max"), it.optString("business"), it.optString("view_at")) }
        val a = d.optJSONArray("list") ?: return Page(emptyList(), false)
        val items = (0 until a.length()).map { a.getJSONObject(it) }.mapNotNull {
            val h = it.optJSONObject("history") ?: return@mapNotNull null
            val at = DateUtils.getRelativeTimeSpanString(it.optLong("view_at") * 1000, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            // Episodes are filed under their season and open its episode list.
            val season = if (h.optString("business") == "pgc") it.optLong("kid") else 0L
            if (season == 0L && h.optString("bvid").isEmpty()) return@mapNotNull null
            Video(h.optString("bvid"), h.optLong("cid"), it.getString("title"), https(it.optString("cover")), it.optInt("duration"),
                "$at · " + it.optString(if (season != 0L) "show_title" else "author_name"), 0, 0, 0, it.optInt("progress"),
                season = season, mid = if (season != 0L) 0 else it.optLong("author_mid"))
        }
        return Page(items, a.length() > 0)
    }

    /** The part last watched on any device and the position in it, in milliseconds. */
    suspend fun lastPlayed(bvid: String, cid: Long): Pair<Long, Long> =
        signed("$BASE/x/player/wbi/v2", mapOf("bvid" to bvid, "cid" to cid)).getJSONObject("data")
            .run { optLong("last_play_cid") to optLong("last_play_time") }

    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val oneReport = Mutex()

    /** Saves the position to the account's history; [second] is -1 when finished. Outlives the player screen. */
    fun reportProgress(part: Part, season: Season?, second: Int, startedAt: Long) {
        val csrf = cookies.value("bili_jct") ?: return
        background.launch {
            oneReport.withLock {
                try {
                    get("$BASE/x/click-interface/web/heartbeat", form = mapOf("bvid" to part.bvid, "cid" to part.cid, "played_time" to second,
                        "start_ts" to startedAt, "type" to if (season == null) 3 else 4, "sub_type" to (season?.type ?: 0),
                        "epid" to if (season == null) "" else part.ep, "sid" to (season?.id ?: ""), "dt" to 2, "play_type" to if (second < 0) 4 else 0, "csrf" to csrf))
                } catch (e: Exception) { Log.w("SofaBili", "progress not saved: $e") }
            }
        }
    }

    private var followOffset = ""

    /** Newest videos from followed uploaders. Pages must be read in order: each one says where the next starts. */
    suspend fun following(page: Int): Page {
        if (page == 1) followOffset = ""
        val d = get("$BASE/x/polymer/web-dynamic/v1/feed/all",
            mapOf("type" to "video", "page" to page, "offset" to followOffset)).getJSONObject("data")
        followOffset = d.optString("offset")
        val a = d.optJSONArray("items") ?: return Page(emptyList(), false)
        val items = (0 until a.length()).mapNotNull { i ->
            val m = a.getJSONObject(i).optJSONObject("modules")
            val v = m?.optJSONObject("module_dynamic")?.optJSONObject("major")?.optJSONObject("archive")
            if (v == null || v.optString("bvid").isEmpty()) return@mapNotNull null
            val s = v.optJSONObject("stat")
            Video(v.getString("bvid"), 0, v.getString("title"), https(v.getString("cover")), seconds(v.optString("duration_text")),
                m.optJSONObject("module_author")?.optString("name") ?: "", number(s?.optString("play")), number(s?.optString("danmaku")), 0,
                mid = m.optJSONObject("module_author")?.optLong("mid") ?: 0)
        }
        return Page(items, d.optBoolean("has_more"))
    }

    /** order: totalrank (best match), click (most played) or pubdate (newest). */
    suspend fun search(word: String, order: String, page: Int): Page {
        val d = signed("$BASE/x/web-interface/wbi/search/type",
            mapOf("search_type" to "video", "keyword" to word, "order" to order, "page" to page)).getJSONObject("data")
        if (d.has("v_voucher")) throw ApiException(-352, "")
        val a = d.optJSONArray("result") ?: return Page(emptyList(), false)
        val items = (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("bvid").isNotEmpty() }.map {
            Video(it.getString("bvid"), 0, Html.fromHtml(it.getString("title"), Html.FROM_HTML_MODE_LEGACY).toString(),
                https(it.getString("pic")), seconds(it.optString("duration")), it.optString("author"),
                number(it.optString("play")), number(it.optString("danmaku")), it.optLong("like"), mid = it.optLong("mid"))
        }
        return Page(items, page < d.optInt("numPages"))
    }

    suspend fun hotWords(): List<String> {
        val a = signed("$BASE/x/web-interface/wbi/search/square", mapOf("limit" to 10)).getJSONObject("data")
            .optJSONObject("trending")?.optJSONArray("list") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it).run { optString("keyword").ifEmpty { optString("show_name") } } }
    }

    suspend fun about(bvid: String): About = get("$BASE/x/web-interface/view", mapOf("bvid" to bvid)).getJSONObject("data").run {
        val o = optJSONObject("owner")
        About(optString("title"), o?.optLong("mid") ?: 0, o?.optString("name") ?: "")
    }

    suspend fun related(bvid: String): List<Video> {
        val a = get("$BASE/x/web-interface/archive/related", mapOf("bvid" to bvid)).optJSONArray("data") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("bvid").isNotEmpty() }.map(::video)
    }

    // ---- uploaders ----

    suspend fun owner(mid: Long): Owner {
        val d = get("$BASE/x/web-interface/card", mapOf("mid" to mid)).getJSONObject("data")
        val c = d.getJSONObject("card")
        return Owner(c.getString("name"), https(c.optString("face")), line(c.optString("sign")), c.optLong("fans"), d.optLong("archive_count"), d.optBoolean("following"))
    }

    /** Follows or unfollows an uploader. This changes the account, so only call it for a press of the button. */
    suspend fun follow(mid: Long, on: Boolean) {
        get("$BASE/x/relation/modify", form = mapOf("fid" to mid, "act" to if (on) 1 else 2, "re_src" to 11, "csrf" to csrf()))
    }

    /** order: pubdate (newest) or views (most played). */
    suspend fun ownerVideos(mid: Long, order: String, page: Int): Page {
        val d = get("$BASE/x/series/recArchivesByKeywords", mapOf("mid" to mid, "keywords" to "", "orderby" to order, "pn" to page, "ps" to 20)).getJSONObject("data")
        val a = d.optJSONArray("archives") ?: return Page(emptyList(), false)
        val items = (0 until a.length()).map { a.getJSONObject(it) }.map {
            Video(it.getString("bvid"), 0, it.getString("title"), https(it.optString("pic")), it.optInt("duration"), ago(it.optLong("pubdate")),
                it.optJSONObject("stat")?.optLong("view") ?: 0, -1, 0)
        }
        return Page(items, items.isNotEmpty() && page * 20 < (d.optJSONObject("page")?.optInt("total") ?: 0))
    }

    private fun line(s: String) = s.replace(Regex("\\s+"), " ").trim()
    private fun person(o: JSONObject, name: String, face: String, sign: String, note: String) =
        Notice(o.getLong("mid"), "", https(o.optString(face)), "", o.optString(name), line(o.optString(sign)).ifEmpty { " " }, note, "", "", "", o.getLong("mid"))

    /** The uploaders this account follows, most visited first. */
    suspend fun followedOwners(page: Int): NoticePage {
        val d = get("$BASE/x/relation/followings", mapOf("vmid" to (me?.mid ?: 0), "order_type" to "attention", "pn" to page, "ps" to 30)).getJSONObject("data")
        val a = d.optJSONArray("list") ?: JSONArray()
        return NoticePage((0 until a.length()).map { person(a.getJSONObject(it), "uname", "face", "sign", "") }, a.length() > 0 && page * 30 < d.optInt("total"))
    }

    suspend fun searchOwners(word: String, page: Int): NoticePage {
        val d = signed("$BASE/x/web-interface/wbi/search/type", mapOf("search_type" to "bili_user", "keyword" to word, "page" to page)).getJSONObject("data")
        if (d.has("v_voucher")) throw ApiException(-352, "")
        val a = d.optJSONArray("result") ?: JSONArray()
        val items = (0 until a.length()).map { a.getJSONObject(it) }.map { person(it, "uname", "upic", "usign", "${count(it.optLong("fans"))} 粉絲　${it.optInt("videos")} 部影片") }
        return NoticePage(items, page < d.optInt("numPages"))
    }

    suspend fun parts(bvid: String): List<Part> {
        val a = get("$BASE/x/player/pagelist", mapOf("bvid" to bvid)).getJSONArray("data")
        return (0 until a.length()).map { a.getJSONObject(it).run { Part(getLong("cid"), optString("part"), optInt("duration"), bvid, cover = optString("first_frame").replace("http://", "https://")) } }
    }

    private val qualityNames = mapOf(116 to "1080P 60 幀", 112 to "1080P 高碼率", 80 to "1080P", 74 to "720P 60 幀",
        64 to "720P", 32 to "480P", 16 to "360P")

    /** Everything this account may play, best first. Above 1080P is left out: the stick outputs 1080P. */
    suspend fun streams(bvid: String, cid: Long): Streams {
        val data = signed("$BASE/x/player/wbi/playurl",
            mapOf("bvid" to bvid, "cid" to cid, "qn" to 116, "fnval" to 16, "fnver" to 0, "fourk" to 0)).getJSONObject("data")
        return streams(data)
    }

    private fun streams(data: JSONObject): Streams {
        val dash = data.optJSONObject("dash") ?: throw ApiException(0, "這部影片沒有可播放的格式")
        val videos = dash.getJSONArray("video").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            .filter { it.getInt("id") in qualityNames && !it.getString("codecs").startsWith("av01") }
            .groupBy { it.getInt("id") }.toSortedMap(reverseOrder())
            .map { (id, same) -> Quality(id, qualityNames.getValue(id), urls(same.firstOrNull { it.getString("codecs").startsWith("h") } ?: same[0])) }
        if (videos.isEmpty()) throw ApiException(0, "這部影片沒有可播放的格式")
        val audio = dash.optJSONArray("audio")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            ?.maxByOrNull { it.optInt("bandwidth") }
        return Streams(videos, audio?.let(::urls) ?: emptyList(), data.optInt("is_preview") == 1)
    }

    // ---- comments ----

    private const val LETTERS = "FcwAPNKTMug3GV5Lj7EJnHpWsx4tb8haYeviqBz6rkCy12mUSDQX9RdoZf"

    /** The older numeric form of a video id, which the comments still use. */
    private fun aid(bvid: String): Long {
        val c = bvid.toCharArray()
        fun swap(a: Int, b: Int) { val t = c[a]; c[a] = c[b]; c[b] = t }
        swap(3, 9); swap(4, 7)
        return (c.drop(3).fold(0L) { n, x -> n * 58 + LETTERS.indexOf(x) } and 2251799813685247L) xor 23442827791579L
    }

    private fun comment(o: JSONObject, owner: Long, pinned: Boolean = false): Comment {
        val m = o.getJSONObject("member"); val c = o.getJSONObject("content")
        val pictures = c.optJSONArray("pictures")?.let { a -> (0 until a.length()).map { https(a.getJSONObject(it).optString("img_src")) } } ?: emptyList()
        val emotes = c.optJSONObject("emote")?.let { e -> e.keys().asSequence().associateWith { k ->
            e.getJSONObject(k).let { https(it.optString("url")) to (it.optJSONObject("meta")?.optInt("size") == 2) } } } ?: emptyMap()
        val text = c.optString("message").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        val time = DateUtils.getRelativeTimeSpanString(o.optLong("ctime") * 1000, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
        return Comment(o.getLong("rpid"), m.optString("uname"), https(m.optString("avatar")), text, "$time", o.optLong("like"), o.optInt("rcount"),
            pictures, emotes, owner != 0L && o.optLong("mid") == owner, pinned)
    }
    private fun comments(a: JSONArray?, owner: Long, pinned: Boolean = false) =
        (0 until (a?.length() ?: 0)).map { comment(a!!.getJSONObject(it), owner, pinned) }

    /** Comments by popularity (sort 3) or latest first (2). [from] is empty for the first page, then the last page's next. */
    suspend fun comments(bvid: String, sort: Int, from: String): CommentPage {
        val d = signed("$BASE/x/v2/reply/wbi/main", mapOf("oid" to aid(bvid), "type" to 1, "mode" to sort, "plat" to 1, "web_location" to 1315875,
            "pagination_str" to JSONObject().put("offset", from))).getJSONObject("data")
        val owner = d.optJSONObject("upper")?.optLong("mid") ?: 0
        val c = d.optJSONObject("cursor")
        val next = c?.optJSONObject("pagination_reply")?.optString("next_offset").orEmpty()
        val top = if (from.isEmpty()) comments(d.optJSONArray("top_replies"), owner, pinned = true) else emptyList()
        return CommentPage(top + comments(d.optJSONArray("replies"), owner), c?.optInt("all_count") ?: 0,
            next.takeIf { it.isNotEmpty() && c?.optBoolean("is_end") != true })
    }

    /** Replies to a comment, oldest first; pages count from 1. */
    suspend fun replies(bvid: String, comment: Long, page: Int): CommentPage {
        val d = get("$BASE/x/v2/reply/reply", mapOf("oid" to aid(bvid), "type" to 1, "root" to comment, "ps" to 20, "pn" to page)).getJSONObject("data")
        val all = d.optJSONObject("page")?.optInt("count") ?: 0
        val items = comments(d.optJSONArray("replies"), d.optJSONObject("upper")?.optLong("mid") ?: 0)
        return CommentPage(items, all, "more".takeIf { items.isNotEmpty() && page * 20 < all })
    }

    // Both are public, so only call them for a text the user has just confirmed.
    /** Sends a white scrolling comment for the moment [at], in milliseconds. */
    suspend fun sendDanmaku(part: Part, at: Long, text: String) {
        signed("$BASE/x/v2/dm/post", mapOf("web_location" to 1315873), form = mapOf("type" to 1, "oid" to part.cid, "msg" to text, "aid" to aid(part.bvid),
            "progress" to at, "color" to 0xFFFFFF, "fontsize" to 25, "pool" to 0, "mode" to 1, "plat" to 1,
            "rnd" to System.currentTimeMillis() * 1000, "csrf" to csrf()))
    }
    /** Posts a comment, or a reply when [root] is the comment it belongs under; [parent] is the one being answered. */
    suspend fun sendComment(bvid: String, text: String, root: Long = 0, parent: Long = root): Comment {
        val form = mapOf("type" to 1, "oid" to aid(bvid), "message" to text, "plat" to 1, "csrf" to csrf()) +
            if (root == 0L) emptyMap() else mapOf("root" to root, "parent" to parent)
        val d = get("$BASE/x/v2/reply/add", form = form).getJSONObject("data")
        return comment(d.optJSONObject("reply") ?: throw ApiException(12015, "B 站要求輸入驗證碼，請改用手機發"), 0)
    }

    // ---- messages ----

    /** The reverse of [aid]. */
    private fun bvid(aid: Long): String {
        val c = "BV1000000000".toCharArray()
        var n = (2251799813685248L or aid) xor 23442827791579L
        var i = c.size - 1
        while (n > 0) { c[i--] = LETTERS[(n % 58).toInt()]; n /= 58 }
        fun swap(a: Int, b: Int) { val t = c[a]; c[a] = c[b]; c[b] = t }
        swap(3, 9); swap(4, 7)
        return String(c)
    }

    /** The video a link leads to, or an empty text. */
    private fun videoIn(vararg links: String): String {
        for (l in links) {
            Regex("BV[0-9A-Za-z]{10}").find(l)?.let { return it.value }
            Regex("video/(?:av)?(\\d+)").find(l)?.let { return bvid(it.groupValues[1].toLong()) }
        }
        return ""
    }

    /** Unread counts by kind, as used in [notices]. */
    suspend fun unread(): Map<String, Int> {
        val d = get("$BASE/x/msgfeed/unread", mapOf("build" to 0, "mobi_app" to "web")).getJSONObject("data")
        return mapOf("reply" to d.optInt("reply"), "at" to d.optInt("at"), "like" to d.optInt("like"), "system" to d.optInt("sys_msg"))
    }

    private var noticeCursor = emptyMap<String, Any>()
    private fun ago(seconds: Long) = DateUtils.getRelativeTimeSpanString(seconds * 1000, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

    /** Notices of a kind: reply, at, like or system. Pages must be read in order, like [following]. Reading the first one marks them as read. */
    suspend fun notices(kind: String, page: Int): NoticePage {
        if (page == 1) noticeCursor = emptyMap()
        if (kind == "system") return systemNotices()
        val all = get("$BASE/x/msgfeed/$kind", mapOf("platform" to "web", "build" to 0, "mobi_app" to "web") + noticeCursor).getJSONObject("data")
        val d = if (kind == "like") all.getJSONObject("total") else all
        val c = d.optJSONObject("cursor")
        if (c != null) noticeCursor = mapOf("id" to c.optLong("id"), "${kind}_time" to c.optLong("time"))
        val a = d.optJSONArray("items") ?: JSONArray()
        val items = (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            val item = o.optJSONObject("item") ?: JSONObject()
            val users = o.optJSONArray("users")?.let { u -> (0 until u.length()).map { u.getJSONObject(it) } } ?: listOfNotNull(o.optJSONObject("user"))
            val names = users.take(2).joinToString("、") { it.optString("nickname") }
            val what = when (item.optString("type")) { "reply" -> "留言"; "video" -> "影片"; "danmu" -> "彈幕"; "dynamic", "album" -> "動態"; else -> "內容" }
            val own = item.optString("target_reply_content").ifEmpty { item.optString("root_reply_content") }
            Notice(o.getLong("id"), names, https(users.firstOrNull()?.optString("avatar") ?: ""),
                when (kind) {
                    "reply" -> if (what == "留言") "回覆了你的留言" else "在你的${what}留言"
                    "at" -> "提到了你"
                    else -> (if (o.optInt("counts") > 2) "等 ${o.optInt("counts")} 人" else "") + "讚了你的$what"
                },
                if (kind == "like") item.optString("title").ifEmpty { item.optString("desc") } else item.optString("source_content"),
                if (kind == "like") "" else own.ifEmpty { item.optString("title") },
                ago(o.optLong("${kind}_time")),
                // For anything but a video this is the text of the comment, not the name of the video.
                if (what == "影片") item.optString("title") else "", https(item.optString("image")),
                videoIn(item.optString("uri"), item.optString("native_uri")))
        }
        return NoticePage(items, items.isNotEmpty() && c?.optBoolean("is_end") == false)
    }

    private suspend fun systemNotices(): NoticePage {
        val before = noticeCursor
        val d = get("https://message.bilibili.com/x/sys-msg/query_notify_list", mapOf("data_type" to 1, "page_size" to 20, "build" to 0, "mobi_app" to "web",
            "csrf" to (cookies.value("bili_jct") ?: "")) + noticeCursor)
        val a = d.optJSONArray("data") ?: JSONArray()
        val items = (0 until a.length()).map { a.getJSONObject(it) }.map {
            noticeCursor = mapOf("cursor" to it.optLong("cursor"))
            // The text is sometimes wrapped as {"web":"text"}, and links are written as #{words}{"address"}.
            val raw = it.optString("content")
            val plain = if (raw.startsWith("{")) try { JSONObject(raw).optString("web").ifEmpty { raw } } catch (_: org.json.JSONException) { raw } else raw
            val text = plain.replace(Regex("#\\{([^}]*)\\}\\{[^}]*\\}"), "$1").trim()
            Notice(it.getLong("id"), "", "", it.optString("title"), text, "", it.optString("time_at"), "", "", "")
        }
        // Pages can be short of 20 with more to come, so go on until one is empty.
        return NoticePage(items, items.isNotEmpty() && noticeCursor != before)
    }

    // ---- live ----

    private fun rooms(a: JSONArray?, id: String, cover: String, area: String) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.map {
        Video("", 0, it.optString("title"), https(it.optString(cover).ifEmpty { it.optString("face") }), 0, it.optString("uname"),
            it.optLong("online"), 0, 0, note = it.optString(area), room = it.getLong(id))
    }

    /** Followed streamers who are live now. */
    suspend fun followedRooms(page: Int): Page {
        if (!loggedIn) throw ApiException(-101, "")
        val d = get("$LIVE/xlive/web-ucenter/user/following", mapOf("page" to page, "page_size" to 9, "ignoreRecord" to 1, "hit_ab" to true)).getJSONObject("data")
        val all = d.optJSONArray("list") ?: return Page(emptyList(), false)
        val live = JSONArray()
        for (i in 0 until all.length()) all.getJSONObject(i).let { if (it.optInt("live_status") == 1) live.put(it.put("online", number(it.optString("text_small")))) }
        // The ones who are live come first.
        return Page(rooms(live, "roomid", "room_cover", "area_name_v2"), live.length() == all.length() && page < d.optInt("totalPage"))
    }

    /** Live rooms by popularity; area 0 is everything, starting with the recommended ones. */
    suspend fun liveRooms(area: Int, page: Int): Page {
        if (area == 0 && page == 1) {
            val a = get("$LIVE/xlive/web-interface/v1/webMain/getMoreRecList", mapOf("platform" to "web")).getJSONObject("data").optJSONArray("recommend_room_list")
            return Page(rooms(a, "roomid", "cover", "area_v2_name"), true)
        }
        val n = if (area == 0) page - 1 else page
        val d = get("$LIVE/room/v3/area/getRoomList", mapOf("platform" to "web", "parent_area_id" to area, "area_id" to 0,
            "sort_type" to "online", "page" to n, "page_size" to 30)).getJSONObject("data")
        return Page(rooms(d.optJSONArray("list"), "roomid", "cover", "area_name"), n * 30 < d.optInt("count"))
    }

    private val liveNames = mapOf(10000 to "原畫", 400 to "藍光", 250 to "超清", 150 to "高清", 80 to "流暢")

    suspend fun liveStream(room: Long, quality: Int): LiveStream {
        val d = get("$LIVE/xlive/web-room/v2/index/getRoomPlayInfo", mapOf("room_id" to room, "protocol" to 0, "format" to 0, "codec" to 0,
            "qn" to quality, "platform" to "web", "ptype" to 8)).getJSONObject("data")
        if (d.optInt("live_status") != 1) throw ApiException(0, "主播目前沒有開播")
        val c = d.optJSONObject("playurl_info")?.optJSONObject("playurl")?.optJSONArray("stream")?.optJSONObject(0)
            ?.optJSONArray("format")?.optJSONObject(0)?.optJSONArray("codec")?.optJSONObject(0) ?: throw ApiException(0, "這個直播間目前不能看")
        val servers = c.getJSONArray("url_info")
        val urls = (0 until servers.length()).map { servers.getJSONObject(it).run { getString("host") + c.getString("base_url") + getString("extra") } }
        val now = c.optInt("current_qn")
        val options = c.optJSONArray("accept_qn")?.let { a -> (0 until a.length()).map { a.getInt(it) } }.orEmpty().filter { it in liveNames }
        return LiveStream(urls, now, liveNames[now] ?: "", options.map { it to liveNames.getValue(it) }.ifEmpty { listOf(now to (liveNames[now] ?: "預設")) })
    }

    /** Where to receive a room's comments, and the greeting that has to be sent first. */
    suspend fun liveChat(room: Long): LiveChatInfo {
        // Rooms may have a short number; the comment server only knows the real one.
        val real = get("$LIVE/room/v1/Room/get_info", mapOf("room_id" to room)).getJSONObject("data").getLong("room_id")
        val d = signed("$LIVE/xlive/web-room/v1/index/getDanmuInfo", mapOf("id" to real, "type" to 0)).getJSONObject("data")
        val h = d.getJSONArray("host_list").getJSONObject(0)
        val hello = JSONObject().put("uid", me?.mid ?: 0).put("roomid", real).put("protover", 2).put("platform", "web").put("type", 2)
            .put("buvid", cookies.value("buvid3") ?: "").put("key", d.getString("token"))
        return LiveChatInfo("wss://${h.getString("host")}:${h.getInt("wss_port")}/sub", hello.toString())
    }

    // ---- anime, films and series ----

    /** What this account follows; kind 1 = anime, 2 = films and series. */
    suspend fun followedSeasons(kind: Int, page: Int): Page {
        val mid = (me ?: refreshMe())?.mid ?: throw ApiException(-101, "")
        val d = get("$BASE/x/space/bangumi/follow/list", mapOf("type" to kind, "vmid" to mid, "pn" to page, "ps" to 24)).getJSONObject("data")
        val a = d.optJSONArray("list") ?: return Page(emptyList(), false)
        val items = (0 until a.length()).map { a.getJSONObject(it) }.map {
            val new = it.optJSONObject("new_ep")
            val cover = listOf(it.optString("horizontal_cover_16_9"), new?.optString("cover") ?: "", it.optString("cover")).first { c -> c.isNotEmpty() }
            season(it, cover, new?.optString("index_show") ?: "", it.optString("progress").ifEmpty { "還沒看" })
        }
        return Page(items, page * 24 < d.optInt("total"))
    }

    /** Page 1 is the popularity ranking, later pages the whole catalogue by plays.
     *  Types: 1 anime, 2 film, 3 documentary, 4 Chinese animation, 5 series, 7 variety. */
    suspend fun seasons(type: Int, page: Int): Page {
        if (page == 1) {
            val o = get(if (type == 1) "$BASE/pgc/web/rank/list" else "$BASE/pgc/season/rank/web/list", mapOf("day" to 3, "season_type" to type))
            val a = (o.optJSONObject("result") ?: o.getJSONObject("data")).getJSONArray("list")
            return Page((0 until a.length()).map { a.getJSONObject(it) }.map {
                val new = it.optJSONObject("new_ep")
                season(it, it.optString("ss_horizontal_cover").ifEmpty { it.optString("cover") }, new?.optString("index_show") ?: "", it.optString("rating"))
            }, true)
        }
        val d = get("$BASE/pgc/season/index/result", mapOf("st" to type, "season_type" to type, "type" to 1, "page" to page - 1,
            "pagesize" to 20, "order" to 2, "sort" to 0)).getJSONObject("data")
        val a = d.optJSONArray("list") ?: return Page(emptyList(), false)
        return Page((0 until a.length()).map { a.getJSONObject(it) }.map {
            season(it, it.optJSONObject("first_ep")?.optString("cover").orEmpty().ifEmpty { it.optString("cover") }, it.optString("index_show"),
                it.optString("score").let { s -> if (s.isEmpty()) "" else "${s}分" })
        }, d.optInt("has_next") == 1)
    }

    /** Searches anime ([film] = false) or films and series. */
    suspend fun searchSeasons(film: Boolean, word: String, page: Int): Page = if (!Region.on) seasonsFor(film, word, page) else coroutineScope {
        // Each side leaves out what the other may watch, so ask both.
        val there = async {
            try { seasonsFor(film, word, page, mainland = true) } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("SofaBili", "no mainland results: $e"); Page(emptyList(), false) }
        }
        val here = seasonsFor(film, word, page)
        val more = there.await()
        val known = here.items.map { it.season }.toSet()
        Page(here.items + more.items.filter { it.season !in known }.map { it.copy(title = "${it.title}（大陸版）") }, here.hasMore || more.hasMore)
    }

    private suspend fun seasonsFor(film: Boolean, word: String, page: Int, mainland: Boolean = false): Page {
        val d = signed("$BASE/x/web-interface/wbi/search/type",
            mapOf("search_type" to if (film) "media_ft" else "media_bangumi", "keyword" to word, "page" to page), mainland = mainland).getJSONObject("data")
        if (d.has("v_voucher")) throw ApiException(-352, "")
        val a = d.optJSONArray("result") ?: return Page(emptyList(), false)
        val items = (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optLong("season_id") > 0 }.map {
            it.put("title", Html.fromHtml(it.getString("title"), Html.FROM_HTML_MODE_LEGACY).toString().replace(REGIONAL_MARK, ""))
            it.put("badge", it.optJSONArray("badges")?.optJSONObject(0)?.optString("text") ?: "")
            val score = it.optJSONObject("media_score")?.optDouble("score") ?: 0.0
            season(it, it.optJSONArray("eps")?.optJSONObject(0)?.optString("cover").orEmpty().ifEmpty { it.optString("cover") },
                it.optString("index_show"), if (score > 0) "${score}分" else it.optString("styles"))
        }
        return Page(items, page < d.optInt("numPages"))
    }

    /** Editions licensed for Hong Kong, Macau and Taiwan. Most of the ranking is blocked there, and these are listed nowhere
     *  else, but their titles all carry this mark. */
    suspend fun regional(film: Boolean, page: Int) = seasonsFor(film, "僅限港澳台地區", page)
    private val REGIONAL_MARK = Regex("[（(][僅仅]限港澳[台臺]地[區区][）)]")

    private fun season(o: JSONObject, cover: String, note: String, line: String): Video {
        val s = o.optJSONObject("stat")
        return Video("", 0, o.getString("title"), https(cover), 0, line, s?.optLong("view") ?: 0, s?.optLong("danmaku") ?: 0, 0,
            season = o.getLong("season_id"), note = note, badge = o.optString("badge"))
    }

    /** The season opened last, so that the player need not load it again. */
    private var lastSeason: Season? = null

    suspend fun season(id: Long, cached: Boolean = false): Season {
        lastSeason?.let { if (cached && it.id == id) return it }
        val d = get("$BASE/pgc/view/web/season", mapOf("season_id" to id)).getJSONObject("result")
        fun list(o: JSONObject, name: String) = o.optJSONArray(name)?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: emptyList()
        val styles = d.optJSONArray("styles")?.let { a -> (0 until a.length()).joinToString("／") { a.getString(it) } } ?: ""
        val meta = listOf(d.optJSONObject("rating")?.let { "${it.optDouble("score")} 分" } ?: "", d.optJSONObject("new_ep")?.optString("desc") ?: "", styles)
        val episodes = list(d, "episodes").map {
            val name = it.optString("show_title").ifEmpty { "${it.optString("title")} ${it.optString("long_title")}".trim() }
            Part(it.getLong("cid"), name, (it.optLong("duration") / 1000).toInt(), it.optString("bvid"), it.optLong("ep_id", it.optLong("id")), it.optString("badge"), it.optString("cover").replace("http://", "https://"))
        }
        return Season(id, d.optInt("type"), d.getString("title"), https(d.optString("cover")), meta.filter { it.isNotEmpty() }.joinToString("　"),
            d.optString("evaluate").trim(), episodes, list(d, "seasons").map { it.getLong("season_id") to it.optString("season_title") }).also { lastSeason = it }
    }

    /** The episode watched last and the second reached in it (-1 when finished). */
    suspend fun seasonProgress(id: Long): Pair<Long, Int>? =
        get("$BASE/pgc/view/web/season/user/status", mapOf("season_id" to id)).getJSONObject("result").optJSONObject("progress")
            ?.run { optLong("last_ep_id") to optInt("last_time") }

    suspend fun seasonFollowed(id: Long): Boolean =
        get("$BASE/pgc/view/web/season/user/status", mapOf("season_id" to id)).getJSONObject("result").optInt("follow") == 1

    /** Seasons unfollowed since the app was started, to take them out of a list that is already open. */
    val leftSeasons = HashSet<Long>()
    suspend fun followSeason(id: Long, on: Boolean) {
        get("$BASE/pgc/web/follow/" + if (on) "add" else "del", form = mapOf("season_id" to id, "csrf" to csrf()))
        if (on) leftSeasons -= id else leftSeasons += id
    }

    suspend fun episodeStreams(part: Part): Streams {
        val d = get("$BASE/pgc/player/web/playurl", mapOf("ep_id" to part.ep, "cid" to part.cid, "qn" to 116, "fnval" to 16, "fnver" to 0, "fourk" to 0))
            .getJSONObject("result")
        // Previews for non-members may come as one plain file instead of separate picture and sound.
        val whole = d.optJSONArray("durl")?.optJSONObject(0)
        if (d.optJSONObject("dash") == null && whole != null) return Streams(listOf(Quality(d.optInt("quality"), "標準", urls(whole))), emptyList(), d.optInt("is_preview") == 1)
        val clips = d.optJSONArray("clip_info_list")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
        return streams(d).copy(marks = clips.filter { it.optString("clipType") in setOf("CLIP_TYPE_OP", "CLIP_TYPE_ED") && it.optInt("end") > it.optInt("start") }
            .map { Mark(it.getInt("start") * 1000L, it.getInt("end") * 1000L, it.getString("clipType") == "CLIP_TYPE_ED") })
    }

    /** The small pictures shown while winding; null when the video has none. */
    suspend fun shots(part: Part): Shots? {
        val d = get("$BASE/x/player/videoshot", mapOf("bvid" to part.bvid, "cid" to part.cid, "index" to 1)).optJSONObject("data") ?: return null
        val sheets = d.optJSONArray("image")?.let { a -> (0 until a.length()).map { https(a.getString(it)) } }.orEmpty()
        val columns = d.optInt("img_x_len"); val rows = d.optInt("img_y_len")
        // The first number belongs to no picture.
        val times = d.optJSONArray("index")?.let { a -> (1 until a.length()).map { a.getInt(it) } }.orEmpty().take(sheets.size * columns * rows)
        return if (times.isEmpty()) null else Shots(sheets, times, columns, rows)
    }

    suspend fun picture(url: String): ByteArray = withContext(Dispatchers.IO) {
        media.newCall(Request.Builder().url(url).header("User-Agent", UA).header("Referer", REFERER).build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiException(r.code, "伺服器回應 ${r.code}")
            r.body!!.bytes()
        }
    }

    /** The subtitles offered for a part; Bilibili only lists them for a logged-in account. */
    suspend fun subtitles(part: Part): List<Subtitle> {
        val a = signed("$BASE/x/player/wbi/v2", mapOf("bvid" to part.bvid, "cid" to part.cid) + if (part.ep == 0L) emptyMap() else mapOf("ep_id" to part.ep))
            .getJSONObject("data").optJSONObject("subtitle")?.optJSONArray("subtitles") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("subtitle_url").isNotEmpty() }.map {
            val lang = it.optString("lan")
            Subtitle(lang, it.optString("lan_doc").ifEmpty { lang }, https(it.getString("subtitle_url")), it.optInt("type") == 1 || lang.startsWith("ai-"))
        }
    }

    suspend fun cues(s: Subtitle): List<Cue> = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(s.url).header("User-Agent", UA).header("Referer", REFERER).build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiException(r.code, "伺服器回應 ${r.code}")
            val a = JSONObject(r.body!!.string()).getJSONArray("body")
            (0 until a.length()).map { a.getJSONObject(it) }.map {
                Cue((it.getDouble("from") * 1000).toLong(), (it.getDouble("to") * 1000).toLong(), it.optString("content").trim())
            }.filter { it.text.isNotEmpty() }
        }
    }

    /** Comments for one six-minute segment, counted from 1. The server answers 304 when there are none. */
    suspend fun danmaku(cid: Long, segment: Int): List<Danmaku> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("$BASE/x/v2/dm/web/seg.so?type=1&oid=$cid&segment_index=$segment")
            .header("User-Agent", UA).header("Referer", REFERER).build()
        http.newCall(request).execute().use { r ->
            if (r.code == 304) return@use emptyList()
            if (!r.isSuccessful) throw ApiException(r.code, "伺服器回應 ${r.code}")
            parseDanmaku(r.body!!.bytes())
        }
    }

    /** Returns the login URL to show as a QR code, and the key used to poll it. */
    suspend fun newQr(): Pair<String, String> =
        get("$PASSPORT/generate").getJSONObject("data").run { getString("url") to getString("qrcode_key") }

    /** 0 = logged in, 86101 = not scanned, 86090 = scanned but not confirmed, 86038 = expired. */
    suspend fun pollQr(key: String): Int =
        get("$PASSPORT/poll", mapOf("qrcode_key" to key)).getJSONObject("data").getInt("code")

    fun logout() { cookies.clear(); me = null; mixKey = ""; later = null }

    private fun urls(o: JSONObject): List<String> {
        val b = o.optJSONArray("backupUrl") ?: o.optJSONArray("backup_url")
        val all = listOf(o.optString("baseUrl").ifEmpty { o.optString("base_url") }.ifEmpty { o.optString("url") }) +
            (0 until (b?.length() ?: 0)).map { b!!.getString(it) }
        // Those on odd ports are often out of reach outside mainland China, and each costs a long wait.
        return all.distinct().sortedBy { "mcdn" in it || Regex("^https?://[^/]+:\\d+/").containsMatchIn(it) }
    }

    private fun video(o: JSONObject): Video {
        val s = o.optJSONObject("stat")
        return Video(o.getString("bvid"), o.optLong("cid"), o.getString("title"), https(o.getString("pic")), o.optInt("duration"),
            o.optJSONObject("owner")?.optString("name") ?: "", s?.optLong("view") ?: 0, s?.optLong("danmaku") ?: 0, s?.optLong("like") ?: 0,
            mid = o.optJSONObject("owner")?.optLong("mid") ?: 0)
    }
    private fun https(u: String) = when {
        u.startsWith("http://") -> "https://" + u.substring(7)
        u.startsWith("//") -> "https:$u"
        else -> u
    }
    /** "12:34" or "1:02:03" to seconds. */
    private fun seconds(t: String) = t.split(':').fold(0) { sum, p -> sum * 60 + (p.trim().toIntOrNull() ?: 0) }
    /** "4113", "1.2万" or "3亿" to a number; "--" and the like become 0. */
    private fun number(t: String?): Long {
        val s = t ?: return 0
        val unit = if ('万' in s) 1e4 else if ('亿' in s) 1e8 else 1.0
        return ((s.trimEnd('万', '亿').toDoubleOrNull() ?: 0.0) * unit).toLong()
    }
}
