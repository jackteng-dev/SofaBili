package com.sofabili.tv

import android.content.Context

const val PINK = 0xFFFB7299.toInt()

/** The colours of the menus and lists. The player is always dark and does not use these. */
object Theme {
    var dark = true
        private set

    fun init(c: Context) { dark = prefs(c).getBoolean("dark", true) }
    /** Views keep the colours they were made with, so the screen has to be built again after this. */
    fun set(c: Context, on: Boolean) { dark = on; prefs(c).edit().putBoolean("dark", on).apply() }
    private fun prefs(c: Context) = c.getSharedPreferences("look", Context.MODE_PRIVATE)
}

private fun shade(dark: Long, light: Long) = (if (Theme.dark) dark else light).toInt()

/** Behind the cards; the dark value is also in styles.xml, for the moment before the app has drawn anything. */
val PAGE get() = shade(0xFF121316, 0xFFF1F2F3)
/** The side menu and the header. */
val BAR get() = shade(0xFF1A1B1F, 0xFFFFFFFF)
val CARD get() = shade(0xFF24262B, 0xFFFFFFFF)
/** Where a picture is still loading. */
val EMPTY get() = shade(0xFF31343A, 0xFFE3E5E7)
val LINE get() = shade(0xFF4A4E56, 0xFFC9CCD0)
/** Text, from most to least prominent. */
val INK get() = shade(0xFFE9EAED, 0xFF18191C)
val GRAY get() = shade(0xFFB0B4BB, 0xFF61666D)
val LIGHT get() = shade(0xFF9095A0, 0xFF9499A0)
val TAG get() = shade(0xFFFF9166, 0xFFFF6633)
val TAG_BACK get() = shade(0xFF3D2B24, 0xFFFFF0E9)
