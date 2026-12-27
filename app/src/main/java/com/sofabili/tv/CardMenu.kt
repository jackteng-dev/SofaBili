package com.sofabili.tv

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.Window
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private var saving = false

/** Puts a video in the watch later list, or takes it out when it is there. */
fun toggleLater(activity: ComponentActivity, bvid: String, done: () -> Unit) {
    if (saving) return
    saving = true
    activity.lifecycleScope.launch {
        try {
            Api.loadLater()
            val add = !Api.inLater(bvid)
            Api.setLater(bvid, add)
            Toast.makeText(activity, if (add) "已加入稍後再看" else "已從稍後再看移除", Toast.LENGTH_SHORT).show()
            done()
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            Toast.makeText(activity, "沒有成功：${explain(e)}", Toast.LENGTH_LONG).show()
        } finally { saving = false }
    }
}

/** What holding OK on a video offers. Returns false when there is nothing to offer. */
fun cardMenu(activity: ComponentActivity, v: Video): Boolean {
    val canSave = Api.loggedIn && v.bvid.isNotEmpty() && v.season == 0L && v.room == 0L
    if (!canSave) { if (v.mid != 0L) OwnerActivity.open(activity, v.mid); return v.mid != 0L }
    val d = Dialog(activity)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    fun choice(text: String, action: () -> Unit) = chip(activity, text).apply {
        gravity = Gravity.CENTER_VERTICAL
        fun paint(f: Boolean) { setTextColor(if (f) Color.WHITE else INK); background = rounded(if (f) PINK else PAGE, activity.dp(8).toFloat()) }
        paint(false)
        setOnFocusChangeListener { _, f -> paint(f) }
        setOnClickListener { d.dismiss(); action() }
    }
    fun saveText() = if (Api.inLater(v.bvid)) "從稍後再看移除" else "加入稍後再看"
    val save = choice(saveText()) { toggleLater(activity, v.bvid) { (activity as? MainActivity)?.syncLater() } }
    d.setContentView(LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(CARD, activity.dp(10).toFloat())
        setPadding(activity.dp(24), activity.dp(20), activity.dp(24), activity.dp(20))
        addView(activity.label(15f, INK, 2).apply { text = v.title; setLineSpacing(0f, 1.2f) }, LinearLayout.LayoutParams(activity.dp(320), -2).apply { bottomMargin = activity.dp(14) })
        addView(save, LinearLayout.LayoutParams(-1, activity.dp(38)))
        if (v.mid != 0L) addView(choice("看 UP 主頁面") { OwnerActivity.open(activity, v.mid) }, LinearLayout.LayoutParams(-1, activity.dp(38)).apply { topMargin = activity.dp(6) })
    })
    d.window?.setBackgroundDrawable(ColorDrawable(0))
    d.show()
    d.window?.setLayout(-2, -2)
    save.requestFocus()
    // The list may not have been read yet; the press itself waits for it too.
    activity.lifecycleScope.launch {
        try { Api.loadLater(); save.text = saveText() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }
    return true
}
