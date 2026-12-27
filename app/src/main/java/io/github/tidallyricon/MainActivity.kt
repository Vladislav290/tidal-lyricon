package io.github.tidallyricon

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.IOException

/** Plain settings / status screen (no AppCompat, no layouts: keeps the APK tiny). */
class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var accessButton: Button
    private lateinit var offsetText: TextView
    private val onStatus: () -> Unit = { render() }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        Updates.start(this, intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) Updates.start(this)
        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }

        root.addView(TextView(this).apply {
            text = "Tidal Lyricon"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
        })
        root.addView(TextView(this).apply {
            text = "Берёт синхронизированный текст песни из LRCLIB для TIDAL и передаёт его в Lyricon / HyperLyric (остров, статус-бар, AOD)."
            setPadding(0, dp(8), 0, dp(16))
        })

        accessButton = Button(this).apply {
            setOnClickListener { openListenerSettings() }
        }
        root.addView(accessButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        statusText = TextView(this).apply {
            setPadding(0, dp(16), 0, dp(16))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        root.addView(statusText)

        root.addView(TextView(this).apply {
            text = "Сдвиг текста (если строки опаздывают — например, Bluetooth-наушники — сдвигай в плюс):"
        })
        val offsetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        offsetRow.addView(Button(this).apply { text = "−250 мс"; setOnClickListener { changeOffset(-250) } })
        offsetText = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        }
        offsetRow.addView(offsetText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        offsetRow.addView(Button(this).apply { text = "+250 мс"; setOnClickListener { changeOffset(250) } })
        root.addView(offsetRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(Button(this).apply {
            text = "Сбросить сдвиг"
            setOnClickListener { Prefs.setOffsetMs(this@MainActivity, 0); render() }
        })

        root.addView(Button(this).apply {
            text = "Проверить поиск текстов"
            setOnClickListener { testLookup() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) })

        root.addView(Button(this).apply {
            text = "Очистить кэш текстов"
            setOnClickListener {
                val n = LyricsCache(this@MainActivity).clear()
                Toast.makeText(this@MainActivity, "Удалено: $n", Toast.LENGTH_SHORT).show()
                render()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) })

        root.addView(TextView(this).apply {
            text = "Тексты: lrclib.net (сообщество). Если песни нет в базе — в острове будет только название."
            setPadding(0, dp(16), 0, 0)
            alpha = 0.7f
        })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        Status.addListener(onStatus)
        if (hasListenerAccess() && !Status.listenerConnected && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            NotificationListenerService.requestRebind(ComponentName(this, TidalLyricsService::class.java))
        }
        render()
    }

    override fun onPause() {
        Status.removeListener(onStatus)
        super.onPause()
    }

    private fun render() {
        val access = hasListenerAccess()
        accessButton.text = if (access) "Доступ к уведомлениям: выдан ✓" else "Выдать доступ к уведомлениям"
        statusText.text = buildString {
            appendLine("Сервис: " + if (Status.listenerConnected) "работает" else "не запущен")
            appendLine("Lyricon: ${Status.lyricon}")
            appendLine("TIDAL: " + if (Status.tidalActive) "играет / на паузе" else "не найден")
            appendLine("Трек: ${Status.track}")
            appendLine("Текст: ${Status.lyrics}")
            append("В кэше: ${LyricsCache(this@MainActivity).size()} песен")
        }
        offsetText.text = "%+d мс".format(Prefs.offsetMs(this))
    }

    private fun changeOffset(delta: Int) {
        val v = (Prefs.offsetMs(this) + delta).coerceIn(-5000, 5000)
        Prefs.setOffsetMs(this, v)
        render()
    }

    /** Asks LRCLIB for a well-known song, to tell a network problem from a Lyricon one. */
    private fun testLookup() {
        Toast.makeText(this, "Ищу…", Toast.LENGTH_SHORT).show()
        Thread {
            val text = try {
                val r = Lrclib.fetch("Blinding Lights", "The Weeknd", null, 200_000)
                if (r?.synced != null) "LRCLIB отвечает, тексты находятся ✓" else "LRCLIB отвечает, но текст не пришёл"
            } catch (e: IOException) {
                "Нет связи с LRCLIB: ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread { if (!isDestroyed) Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
        }.start()
    }

    private fun hasListenerAccess(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        val me = ComponentName(this, TidalLyricsService::class.java)
        return flat.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun openListenerSettings() {
        val me = ComponentName(this, TidalLyricsService::class.java)
        val detail = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, me.flattenToString())
        } else null
        val general = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        runCatching { startActivity(detail ?: general) }.onFailure { runCatching { startActivity(general) } }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
