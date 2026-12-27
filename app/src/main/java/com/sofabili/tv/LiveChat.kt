package com.sofabili.tv

import android.graphics.Color
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.zip.InflaterInputStream

/** Receives the comments of a live room. Packets have a 16-byte header: length, header length, version, kind, sequence. */
class LiveChat(private val room: Long, private val onComment: (Danmaku) -> Unit, private val onEnded: () -> Unit) {
    /** Stays connected until cancelled, reconnecting after a failure. Callbacks come from a network thread. */
    suspend fun run() {
        while (true) {
            try { connect() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Log.w("SofaBili", "live chat: $e") }
            delay(5000)
        }
    }

    private suspend fun connect() = coroutineScope {
        val info = Api.liveChat(room)
        val closed = CompletableDeferred<Unit>()
        val request = Request.Builder().url(info.url).header("User-Agent", Api.UA).header("Origin", "https://live.bilibili.com").build()
        val socket = Api.media.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(s: WebSocket, r: Response) { s.send(packet(7, info.hello)) }
            override fun onMessage(s: WebSocket, bytes: ByteString) {
                try { read(bytes.toByteArray()) } catch (e: Exception) { Log.w("SofaBili", "live chat packet: $e") }
            }
            override fun onFailure(s: WebSocket, t: Throwable, r: Response?) { Log.w("SofaBili", "live chat lost: $t"); closed.complete(Unit) }
            override fun onClosing(s: WebSocket, code: Int, reason: String) { s.close(1000, null); closed.complete(Unit) }
        })
        val beat = launch { while (true) { delay(30_000); socket.send(packet(2, "")) } }
        try { closed.await() } finally { beat.cancel(); socket.cancel() }
    }

    private fun packet(kind: Int, body: String): ByteString {
        val b = body.toByteArray()
        return ByteBuffer.allocate(16 + b.size).putInt(16 + b.size).putShort(16).putShort(1).putInt(kind).putInt(1).put(b).array().toByteString()
    }

    private fun read(data: ByteArray) {
        val b = ByteBuffer.wrap(data)
        var at = 0
        while (at + 16 <= data.size) {
            val size = b.getInt(at); val head = b.getShort(at + 4).toInt(); val version = b.getShort(at + 6).toInt(); val kind = b.getInt(at + 8)
            if (size < 16 || at + size > data.size) return
            if (kind == 5) {
                if (version == 2) read(InflaterInputStream(data.inputStream(at + head, size - head)).readBytes())
                else message(JSONObject(String(data, at + head, size - head)))
            }
            at += size
        }
    }

    private fun message(o: JSONObject) {
        val cmd = o.optString("cmd")
        if (cmd == "PREPARING") onEnded()
        if (!cmd.startsWith("DANMU_MSG")) return
        val info = o.getJSONArray("info")
        val style = info.getJSONArray(0)
        val text = info.getString(1).replace('\n', ' ').take(60)
        if (text.isNotBlank()) onComment(Danmaku(0, style.optInt(1, 1).let { if (it in 1..6) it else 1 }, style.optInt(3, 0xFFFFFF) or Color.BLACK, text))
    }
}
