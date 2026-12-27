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

private var paying = false

/** Looks up what can still be given to a video, asks how many coins, and gives them. [done] gets the new total. */
fun askCoins(activity: ComponentActivity, bvid: String, stillWanted: () -> Boolean, done: (Int) -> Unit) {
    if (paying) return
    fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
    fun run(work: suspend () -> Unit) {
        paying = true
        activity.lifecycleScope.launch {
            try { work() } catch (e: CancellationException) { throw e } catch (e: Exception) { toast("沒有成功：${explain(e)}") } finally { paying = false }
        }
    }
    run {
        val c = Api.coins(bvid)
        if (!stillWanted()) return@run
        done(c.given)
        val most = minOf(c.limit - c.given, c.balance.toInt())
        if (c.given >= c.limit) toast(if (c.limit == 1) "這部是轉載影片，最多投 1 枚，你已經投過了" else "你已經投滿 ${c.limit} 枚了")
        else if (most < 1) toast("硬幣不夠，你現在有 ${amount(c.balance)} 枚")
        else choose(activity, c, most) { n -> run {
            try { Api.giveCoins(bvid, n) } catch (e: java.io.IOException) {
                // Without an answer the coins may be gone all the same, so look before saying so.
                if (e is ApiException) throw e
                val now = try { Api.mine(bvid).coins } catch (x: CancellationException) { throw x } catch (_: Exception) { toast("連線中斷，不確定有沒有投成功，請稍後再打開選單確認"); return@run }
                done(now)
                if (now <= c.given) throw e
            }
            done(c.given + n)
            toast("已投 $n 枚硬幣")
        } }
    }
}

private fun amount(x: Double) = if (x % 1.0 == 0.0) x.toLong().toString() else x.toString()

private fun choose(activity: ComponentActivity, c: Coins, most: Int, give: (Int) -> Unit) {
    val d = Dialog(activity)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    fun answer(text: String, action: () -> Unit) = chip(activity, text, bold = true).apply {
        fun paint(f: Boolean) { setTextColor(if (f) Color.WHITE else GRAY); background = rounded(if (f) PINK else PAGE, activity.dp(17).toFloat()) }
        paint(false)
        setOnFocusChangeListener { _, f -> paint(f) }
        setOnClickListener { d.dismiss(); action() }
    }
    val no = answer("先不要") {}
    d.setContentView(LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = rounded(CARD, activity.dp(10).toFloat())
        setPadding(activity.dp(36), activity.dp(26), activity.dp(36), activity.dp(24))
        addView(activity.label(17f, INK, 2).apply { text = "要投幣給「${c.owner}」嗎？"; gravity = Gravity.CENTER }, LinearLayout.LayoutParams(activity.dp(360), -2))
        addView(activity.label(14f, GRAY, 3).apply {
            text = "你有 ${amount(c.balance)} 枚硬幣" + (if (c.given > 0) "，這部已經投過 ${c.given} 枚" else "") + "\n投出去就不能收回"
            gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f)
        }, LinearLayout.LayoutParams(activity.dp(360), -2).apply { topMargin = activity.dp(10) })
        addView(LinearLayout(activity).apply {
            addView(no, LinearLayout.LayoutParams(-2, activity.dp(34)))
            for (n in 1..most) addView(answer("投 $n 枚") { give(n) }, LinearLayout.LayoutParams(-2, activity.dp(34)).apply { marginStart = activity.dp(14) })
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = activity.dp(20) })
    })
    d.window?.setBackgroundDrawable(ColorDrawable(0))
    d.show()
    d.window?.setLayout(-2, -2)
    no.requestFocus()
}
