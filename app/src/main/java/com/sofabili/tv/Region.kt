package com.sofabili.tv

import android.content.Context
import android.content.SharedPreferences
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

/**
 * Watching what Bilibili only shows in mainland China, through an HTTP proxy there.
 * Its address comes from region.proxy in local.properties when the app is built; without one this stays off.
 * Only questions refused because of the region go there; everything else, the video itself included, stays direct,
 * so that what is only for Hong Kong, Macau and Taiwan keeps working too.
 * The server passes encrypted connections on: it sees that they go to Bilibili, not what is in them. So never use it for http://.
 */
object Region {
    private val host = BuildConfig.REGION_PROXY.substringBeforeLast(':', "")
    private val port = BuildConfig.REGION_PROXY.substringAfterLast(':', "").toIntOrNull() ?: 0
    val available = host.isNotEmpty() && port in 1..65535
    private lateinit var prefs: SharedPreferences

    fun init(c: Context) { prefs = c.getSharedPreferences("region", Context.MODE_PRIVATE) }
    var on: Boolean
        get() = available && prefs.getBoolean("on", false)
        set(v) = prefs.edit().putBoolean("on", v).apply()

    /** [client], but by way of mainland China. */
    fun through(client: OkHttpClient): OkHttpClient = client.newBuilder()
        .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port)))
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
}
