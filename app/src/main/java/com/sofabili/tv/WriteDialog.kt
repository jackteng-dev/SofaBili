package com.sofabili.tv

import android.app.Dialog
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
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Text not sent yet, by what it was meant for, because typing with a remote is slow. */
private val drafts = HashMap<String, String>()

/**
 * Asks for a text that everyone will see, shows it once more and only then sends it.
 * Stays open with the text in it when sending fails. [key] tells one unsent text from another.
 */
class WriteDialog(private val activity: ComponentActivity, private val key: String, what: String, hint: String, limit: Int,
    private val send: suspend (String) -> Unit) : Dialog(activity) {
    private var busy = false
    private val keyboard = activity.getSystemService(InputMethodManager::class.java)
    private val input = EditText(activity).apply {
        textSize = 15f; setTextColor(INK); setHintTextColor(LIGHT)
        this.hint = hint
        // Wraps over a few lines, yet keeps the key that finishes the text instead of one for a new line.
        isSingleLine = true
        setHorizontallyScrolling(false)
        maxLines = 3
        filters = arrayOf(InputFilter.LengthFilter(limit))
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        fun paint(f: Boolean) { background = rounded(PAGE, activity.dp(8).toFloat(), activity.dp(if (f) 2 else 1), if (f) PINK else LINE); setPadding(activity.dp(14), activity.dp(9), activity.dp(14), activity.dp(9)) }
        paint(false)
        setOnFocusChangeListener { _, f -> paint(f) }
        setText(drafts[key].orEmpty()); setSelection(length())
    }
    private val button = chip(activity, "送出", bold = true).apply {
        fun paint(f: Boolean) { setTextColor(if (f) Color.WHITE else GRAY); background = rounded(if (f) PINK else PAGE, activity.dp(17).toFloat()) }
        paint(false)
        setOnFocusChangeListener { _, f -> paint(f) }
        setOnClickListener {
            val text = input.text.toString().trim()
            if (busy) return@setOnClickListener
            if (text.isEmpty()) { Toast.makeText(activity, "請先輸入內容", Toast.LENGTH_SHORT).show(); input.requestFocus() }
            else confirm(activity, "要公開發出這則${what}嗎？", text, "送出", no = "再改一下") { submit(what, text) }
        }
    }

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        input.setOnClickListener { keyboard.showSoftInput(input, 0) }
        input.setOnEditorActionListener { _, _, _ -> keyboard.hideSoftInputFromWindow(input.windowToken, 0); button.requestFocus(); true }
        setContentView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(CARD, activity.dp(10).toFloat())
            setPadding(activity.dp(24), activity.dp(18), activity.dp(24), activity.dp(18))
            addView(activity.label(17f, INK).apply { text = "寫$what"; typeface = Typeface.DEFAULT_BOLD })
            addView(input, LinearLayout.LayoutParams(activity.dp(420), -2).apply { topMargin = activity.dp(12) })
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(button, LinearLayout.LayoutParams(-2, activity.dp(34)))
                addView(activity.label(12f, GRAY).apply { text = Api.me?.let { "會以「${it.name}」公開發出" } ?: "會公開發出" }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = activity.dp(14) })
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = activity.dp(14) })
        })
        setOnCancelListener { drafts[key] = input.text.toString() }
    }

    /** Sits near the top because the keyboard takes the lower half. */
    override fun show() {
        window?.setBackgroundDrawable(ColorDrawable(0))
        super.show()
        window?.apply { setLayout(-2, -2); setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL); attributes = attributes.apply { y = activity.dp(40) } }
        input.requestFocus()
        input.postDelayed({ keyboard.showSoftInput(input, 0) }, 200)
    }

    private fun submit(what: String, text: String) {
        if (busy) return
        busy = true
        button.text = "送出中…"
        drafts[key] = text
        activity.lifecycleScope.launch {
            try {
                send(text)
                drafts -= key
                Toast.makeText(activity, "${what}已送出", Toast.LENGTH_SHORT).show()
                dismiss()
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                Toast.makeText(activity, "沒有成功：${explain(e)}", Toast.LENGTH_LONG).show()
            } finally { busy = false; button.text = "送出" }
        }
    }
}
