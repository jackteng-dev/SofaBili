package com.sofabili.tv

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.InputFilter
import android.view.Gravity
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The account's favourites folders, ticked where the video is in them. OK puts it in or takes it out right away. New ones can be made too, and holding OK deletes one. */
class FolderDialog(private val activity: ComponentActivity, private val bvid: String, private val changed: (Boolean) -> Unit) : Dialog(activity) {
    private val inside = HashSet<Long>()
    private var busy = false
    private val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(activity).apply { isFocusable = false; isVerticalScrollBarEnabled = false; addView(rows) }
    private val note = activity.label(14f, GRAY, 3).apply { text = "載入中…"; gravity = Gravity.CENTER }

    private val create = chip(activity, "＋　新增收藏夾", bold = true).apply {
        gravity = Gravity.CENTER_VERTICAL
        fun paint(f: Boolean) { setTextColor(if (f) Color.WHITE else PINK); background = rounded(if (f) PINK else CARD, activity.dp(8).toFloat(), activity.dp(1), PINK) }
        paint(false)
        setOnFocusChangeListener { _, f -> paint(f) }
        setOnClickListener { askName() }
    }

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setContentView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(CARD, activity.dp(10).toFloat())
            setPadding(activity.dp(24), activity.dp(20), activity.dp(24), activity.dp(20))
            addView(activity.label(17f, INK).apply { text = "收藏到"; typeface = Typeface.DEFAULT_BOLD }, LinearLayout.LayoutParams(activity.dp(320), -2).apply { bottomMargin = activity.dp(12) })
            addView(create, LinearLayout.LayoutParams(-1, activity.dp(38)).apply { bottomMargin = activity.dp(8) })
            addView(note, LinearLayout.LayoutParams(-1, -2))
            addView(scroll, LinearLayout.LayoutParams(-1, -2))
            addView(activity.label(12f, GRAY).apply { text = "長按確認鍵可以刪除收藏夾" }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = activity.dp(8) })
        })
    }

    override fun show() {
        super.show()
        window?.setBackgroundDrawable(ColorDrawable(0))
        window?.setLayout(-2, -2)
        activity.lifecycleScope.launch {
            try {
                val list = Api.foldersFor(bvid)
                note.text = if (list.isEmpty()) "你還沒有收藏夾" else ""
                note.visibility = if (list.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
                list.forEach { f -> if (f.has) inside += f.id; add(f) }
                (rows.getChildAt(0) ?: create).requestFocus()
            } catch (e: CancellationException) { throw e } catch (e: Exception) { note.text = explain(e) }
        }
    }

    private fun add(f: Folder, at: Int = -1): TextView {
        val v = row(f)
        rows.addView(v, at, LinearLayout.LayoutParams(-1, activity.dp(38)).apply { bottomMargin = activity.dp(4) })
        fit()
        return v
    }

    /** A long list scrolls, with half a row showing that there is more. */
    private fun fit() { scroll.layoutParams = scroll.layoutParams.apply { height = if (rows.childCount > 7) activity.dp(42 * 7 + 20) else -2 } }

    private fun remove(id: Long, v: TextView) {
        val at = rows.indexOfChild(v)
        (rows.getChildAt(at + 1) ?: rows.getChildAt(at - 1) ?: create).requestFocus()
        rows.removeView(v)
        fit()
        if (inside.remove(id)) changed(inside.isNotEmpty())
    }

    /** Asks for the name of a new folder, near the top because the keyboard takes the lower half. */
    private fun askName() {
        val d = Dialog(activity)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val name = EditText(activity).apply {
            textSize = 15f; setTextColor(INK); setHintTextColor(LIGHT)
            hint = "收藏夾名稱（最多 20 個字）"
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(20))
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            fun paint(f: Boolean) { background = rounded(PAGE, activity.dp(8).toFloat(), activity.dp(if (f) 2 else 1), if (f) PINK else LINE); setPadding(activity.dp(14), 0, activity.dp(14), 0) }
            paint(false)
            setOnFocusChangeListener { _, f -> paint(f) }
        }
        val keyboard = activity.getSystemService(InputMethodManager::class.java)
        fun button(text: String, secret: Boolean) = chip(activity, text, bold = true).apply {
            fun paint(f: Boolean) { setTextColor(if (f) Color.WHITE else GRAY); background = rounded(if (f) PINK else PAGE, activity.dp(17).toFloat()) }
            paint(false)
            setOnFocusChangeListener { _, f -> paint(f) }
            setOnClickListener {
                val title = name.text.toString().trim()
                if (title.isEmpty()) { Toast.makeText(activity, "請先輸入名稱", Toast.LENGTH_SHORT).show(); name.requestFocus() }
                else if (!busy) make(title, secret) { d.dismiss() }
            }
        }
        val open = button("建立", false)
        name.setOnClickListener { keyboard.showSoftInput(name, 0) }
        name.setOnEditorActionListener { _, _, _ -> keyboard.hideSoftInputFromWindow(name.windowToken, 0); open.requestFocus(); true }
        d.setContentView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(CARD, activity.dp(10).toFloat())
            setPadding(activity.dp(24), activity.dp(18), activity.dp(24), activity.dp(18))
            addView(activity.label(17f, INK).apply { text = "新增收藏夾"; typeface = Typeface.DEFAULT_BOLD })
            addView(name, LinearLayout.LayoutParams(activity.dp(360), activity.dp(40)).apply { topMargin = activity.dp(12) })
            addView(LinearLayout(activity).apply {
                addView(open, LinearLayout.LayoutParams(-2, activity.dp(34)))
                addView(button("建立為私密", true), LinearLayout.LayoutParams(-2, activity.dp(34)).apply { marginStart = activity.dp(12) })
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = activity.dp(14) })
        })
        d.window?.setBackgroundDrawable(ColorDrawable(0))
        d.show()
        d.window?.apply { setLayout(-2, -2); setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL); attributes = attributes.apply { y = activity.dp(40) } }
        name.requestFocus()
        name.postDelayed({ keyboard.showSoftInput(name, 0) }, 200)
    }

    /** Makes the folder and puts the video in it. */
    private fun make(title: String, secret: Boolean, done: () -> Unit) {
        busy = true
        activity.lifecycleScope.launch {
            var made: TextView? = null
            try {
                val f = Api.newFolder(title, secret)
                done()
                note.visibility = android.view.View.GONE
                // The default folder stays first, as Bilibili lists them.
                val v = add(f, minOf(1, rows.childCount))
                v.requestFocus()
                made = v
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                Toast.makeText(activity, "沒有成功：${explain(e)}", Toast.LENGTH_LONG).show()
            } finally { busy = false }
            made?.performClick()
        }
    }

    private fun row(f: Folder): TextView = chip(activity, "").apply {
        gravity = Gravity.CENTER_VERTICAL
        fun paint() {
            val on = f.id in inside
            text = f.title + if (on) "　✓" else ""
            setTextColor(if (isFocused) Color.WHITE else if (on) PINK else INK)
            background = rounded(if (isFocused) PINK else PAGE, activity.dp(8).toFloat())
        }
        paint()
        setOnFocusChangeListener { _, _ -> paint() }
        setOnLongClickListener { if (!busy) askDeleteFolder(activity, f.id, { this@FolderDialog.isShowing }) { remove(f.id, this) }; true }
        setOnClickListener {
            if (busy) return@setOnClickListener
            busy = true
            val add = f.id !in inside
            activity.lifecycleScope.launch {
                try {
                    Api.favorite(bvid, f.id, add)
                    if (add) inside += f.id else inside -= f.id
                    paint(); changed(inside.isNotEmpty())
                    Toast.makeText(activity, if (add) "已收藏到「${f.title}」" else "已從「${f.title}」移除", Toast.LENGTH_SHORT).show()
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Toast.makeText(activity, "沒有成功：${explain(e)}", Toast.LENGTH_LONG).show()
                } finally { busy = false }
            }
        }
    }
}

/** Asks first, with the harmless answer selected, since one stray press of the remote is easily made. */
fun confirm(c: Context, question: String, detail: String, yes: String, no: String = "保留", action: () -> Unit) {
    val d = Dialog(c)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    fun answer(text: String, action: () -> Unit) = chip(c, text, bold = true).apply {
        fun paint(f: Boolean) { setTextColor(if (f) Color.WHITE else GRAY); background = rounded(if (f) PINK else PAGE, c.dp(17).toFloat()) }
        paint(false)
        setOnFocusChangeListener { _, f -> paint(f) }
        setOnClickListener { d.dismiss(); action() }
    }
    val keep = answer(no) {}
    d.setContentView(LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = rounded(CARD, c.dp(10).toFloat())
        setPadding(c.dp(36), c.dp(26), c.dp(36), c.dp(24))
        addView(c.label(17f, INK, 2).apply { text = question; gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f) }, LinearLayout.LayoutParams(c.dp(360), -2))
        if (detail.isNotEmpty()) addView(c.label(14f, GRAY, 3).apply { text = detail; gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f) }, LinearLayout.LayoutParams(c.dp(360), -2).apply { topMargin = c.dp(10) })
        addView(LinearLayout(c).apply {
            addView(keep, LinearLayout.LayoutParams(-2, c.dp(34)))
            addView(answer(yes, action), LinearLayout.LayoutParams(-2, c.dp(34)).apply { marginStart = c.dp(14) })
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = c.dp(20) })
    })
    d.window?.setBackgroundDrawable(ColorDrawable(0))
    d.show()
    d.window?.setLayout(-2, -2)
    keep.requestFocus()
}

private var deleting = false

/** Deletes a folder after asking, saying how many videos go with it. The count is read anew, as it changes while the list is open. */
fun askDeleteFolder(activity: ComponentActivity, id: Long, stillWanted: () -> Boolean, deleted: () -> Unit) {
    if (deleting) return
    fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
    fun run(work: suspend () -> Unit) {
        deleting = true
        activity.lifecycleScope.launch {
            try { work() } catch (e: CancellationException) { throw e } catch (e: Exception) { toast("沒有成功：${explain(e)}") } finally { deleting = false }
        }
    }
    run {
        val f = Api.folders().find { it.id == id }
        if (!stillWanted()) return@run
        if (f == null) toast("找不到這個收藏夾，可能已經刪除了")
        else if (f.fixed) toast("預設收藏夾不能刪除")
        else confirm(activity, "要刪除收藏夾「${f.title}」嗎？",
            if (f.count > 0) "裡面的 ${f.count} 部影片會一起移除，刪除後不能復原" else "裡面沒有影片，刪除後不能復原", "刪除") {
            run { Api.deleteFolder(id); toast("已刪除「${f.title}」"); deleted() }
        }
    }
}
