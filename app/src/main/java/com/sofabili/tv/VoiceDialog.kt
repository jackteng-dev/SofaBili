package com.sofabili.tv

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * Listens for something to search for and shows the words as they are understood.
 * It asks Google's speech service directly: on this box Google's own voice window hears everything but never hands back the text.
 */
class VoiceDialog(private val activity: Activity, private val done: (String) -> Unit) : Dialog(activity) {
    private val mic = ImageView(activity).apply { setImageResource(R.drawable.ic_mic); setColorFilter(Color.WHITE); activity.dp(18).let { setPadding(it, it, it, it) } }
    private val words = activity.label(24f, INK, 3).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f) }
    private val hint = activity.label(14f, GRAY, 2).apply { gravity = Gravity.CENTER }
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var heard = ""

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window!!.setBackgroundDrawable(ColorDrawable(0))
        setContentView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = rounded(CARD, activity.dp(12).toFloat())
            setPadding(activity.dp(32), activity.dp(32), activity.dp(32), activity.dp(26))
            addView(mic, LinearLayout.LayoutParams(activity.dp(76), activity.dp(76)))
            addView(words, LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(22) })
            addView(hint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(14) })
        }, ViewGroup.LayoutParams(activity.dp(520), -2))
        setOnDismissListener { stop() }
    }

    override fun onStart() { super.onStart(); listen() }

    private fun stop() { listening = false; recognizer?.destroy(); recognizer = null }

    private fun state(on: Boolean, text: String, below: String) {
        listening = on
        mic.background = rounded(if (on) PINK else EMPTY, activity.dp(38).toFloat())
        if (!on) { mic.scaleX = 1f; mic.scaleY = 1f }
        words.text = text; hint.text = below
    }

    private fun listen() {
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) { state(false, "這台裝置沒有語音輸入", "按返回鍵離開"); return }
        stop()
        heard = ""
        state(true, "請說出想找的影片或 UP 主", "正在聽…　按返回鍵取消")
        recognizer = SpeechRecognizer.createSpeechRecognizer(activity).apply {
            setRecognitionListener(listener)
            startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-TW")
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, activity.packageName)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true))
        }
    }

    private fun finish(text: String) { dismiss(); done(text) }

    private val listener = object : RecognitionListener {
        private fun best(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        override fun onReadyForSpeech(p: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(db: Float) { if (listening) { val s = 1f + (db.coerceIn(0f, 10f) / 10f) * 0.25f; mic.scaleX = s; mic.scaleY = s } }
        override fun onBufferReceived(b: ByteArray?) {}
        override fun onEndOfSpeech() { if (listening) hint.text = "辨識中…" }
        override fun onPartialResults(b: Bundle?) { best(b).let { if (it.isNotEmpty()) { heard = it; words.text = it } } }
        override fun onEvent(type: Int, b: Bundle?) {}
        override fun onResults(b: Bundle?) {
            // The last words may only have come as a partial result.
            val text = best(b).ifEmpty { heard }
            Log.i("SofaBili", "voice: ${text.length} characters")
            if (text.isEmpty()) state(false, "沒有聽清楚", "按確認鍵再說一次，按返回鍵離開") else finish(text)
        }
        override fun onError(code: Int) {
            Log.w("SofaBili", "voice error $code, ${heard.length} characters so far")
            if (heard.isNotEmpty()) { finish(heard); return }
            state(false, when (code) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "沒有聽到聲音"
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> "連不上語音服務，請檢查網路"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "沒有麥克風權限"
                else -> "語音輸入出了問題（$code）"
            }, "按確認鍵再說一次，按返回鍵離開")
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_DPAD_CENTER && e.keyCode != KeyEvent.KEYCODE_ENTER) return super.dispatchKeyEvent(e)
        // While listening, the key means that was all.
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) { if (listening) recognizer?.stopListening() else listen() }
        return true
    }
}
