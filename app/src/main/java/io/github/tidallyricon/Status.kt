package io.github.tidallyricon

import android.content.Context
import android.os.Handler
import android.os.Looper

/** Live state shown in the app screen. Touched on the main thread only. */
object Status {
    var listenerConnected = false
    var lyricon = "нет связи"
    var tidalActive = false
    var track = "—"
    var lyrics = "—"

    private val listeners = mutableSetOf<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    fun changed() {
        if (Looper.myLooper() == Looper.getMainLooper()) listeners.toList().forEach { it() }
        else main.post { listeners.toList().forEach { it() } }
    }
}

object Prefs {
    private const val FILE = "settings"
    private const val KEY_OFFSET = "offset_ms"

    /** Positive offset shows lyrics earlier (use with Bluetooth delay). */
    fun offsetMs(c: Context): Int = c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_OFFSET, 0)

    fun setOffsetMs(c: Context, v: Int) {
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt(KEY_OFFSET, v).apply()
    }
}
