package io.github.tidallyricon

import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.util.Log
import io.github.proify.lyricon.lyric.model.RichLyricLine
import io.github.proify.lyricon.lyric.model.Song
import io.github.proify.lyricon.provider.ConnectionListener
import io.github.proify.lyricon.provider.LyriconFactory
import io.github.proify.lyricon.provider.LyriconProvider
import io.github.proify.lyricon.provider.ProviderLogo
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Watches TIDAL's MediaSession (a notification listener is the only way an ordinary app may read
 * other apps' media sessions), fetches synced lyrics from LRCLIB and pushes song, lyrics and
 * position to Lyricon's central service in SystemUI, where HyperLyric / Lyricon display them.
 */
class TidalLyricsService : NotificationListenerService() {

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { Thread(it, "tidal-lyricon-io") }

    private var sessionManager: MediaSessionManager? = null
    private var controller: MediaController? = null
    private var provider: LyriconProvider? = null
    private lateinit var cache: LyricsCache

    private var state: PlaybackState? = null
    @Volatile private var currentKey: String? = null
    private var currentSong: Song? = null
    private var lastSentPosition = -1L

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        bindTidal(list.orEmpty().firstOrNull { it.packageName == TIDAL_PACKAGE })
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = scheduleMetadata()
        override fun onPlaybackStateChanged(s: PlaybackState?) = onState(s)
        override fun onSessionDestroyed() = bindTidal(null)
    }

    private val metadataRunnable = Runnable { handleMetadata(controller?.metadata) }

    private val ticker = object : Runnable {
        override fun run() {
            if (!isPlaying()) return
            sendPosition(seek = false)
            val interactive = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
            main.postDelayed(this, if (interactive) TICK_MS else TICK_SCREEN_OFF_MS)
        }
    }

    // region lifecycle

    override fun onCreate() {
        super.onCreate()
        cache = LyricsCache(this)
    }

    override fun onListenerConnected() {
        Status.listenerConnected = true
        Status.changed()
        ensureProvider()
        val msm = getSystemService(MediaSessionManager::class.java)
        sessionManager = msm
        val cn = ComponentName(this, TidalLyricsService::class.java)
        try {
            msm.addOnActiveSessionsChangedListener(sessionsListener, cn, main)
            sessionsListener.onActiveSessionsChanged(msm.getActiveSessions(cn))
        } catch (e: SecurityException) {
            Log.e(TAG, "No access to media sessions", e)
        }
    }

    override fun onListenerDisconnected() {
        Status.listenerConnected = false
        Status.changed()
        sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        bindTidal(null)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        controller?.unregisterCallback(controllerCallback)
        provider?.destroy()
        provider = null
        io.shutdownNow()
        super.onDestroy()
    }

    // endregion

    private fun ensureProvider() {
        if (provider != null) return
        val p = LyriconFactory.createProvider(
            context = applicationContext,
            providerPackageName = packageName,
            playerPackageName = TIDAL_PACKAGE,
            logo = ProviderLogo.fromSvg(LOGO_SVG),
        )
        p.service.addConnectionListener(object : ConnectionListener {
            override fun onConnected(provider: LyriconProvider) = setLyricon("подключено") { resend() }
            override fun onReconnected(provider: LyriconProvider) = setLyricon("переподключено") { resend() }
            override fun onDisconnected(provider: LyriconProvider) = setLyricon("отключено")
            override fun onConnectTimeout(provider: LyriconProvider) =
                setLyricon("нет ответа (Lyricon/HyperLyric не активен в SystemUI?)")
        })
        p.register()
        provider = p
        Status.lyricon = "подключение…"
        Status.changed()
    }

    private fun setLyricon(text: String, then: (() -> Unit)? = null) {
        main.post {
            Status.lyricon = text
            Status.changed()
            then?.invoke()
        }
    }

    /** Re-sends everything after (re)connecting to the central service. */
    private fun resend() {
        val p = provider?.player ?: return
        p.setPlaybackState(isPlaying())
        currentSong?.let { p.setSong(it) }
        sendPosition(seek = true)
        if (isPlaying()) startTicker()
    }

    private fun bindTidal(c: MediaController?) {
        if (c?.sessionToken == controller?.sessionToken) return
        controller?.unregisterCallback(controllerCallback)
        controller = c
        Status.tidalActive = c != null
        if (c == null) {
            stopTicker()
            state = null
            provider?.player?.setPlaybackState(false)
            Status.changed()
            return
        }
        c.registerCallback(controllerCallback, main)
        Status.changed()
        onState(c.playbackState)
        handleMetadata(c.metadata)
    }

    private fun scheduleMetadata() {
        // TIDAL often publishes metadata in several partial updates (duration arrives last).
        main.removeCallbacks(metadataRunnable)
        main.postDelayed(metadataRunnable, METADATA_DEBOUNCE_MS)
    }

    private fun handleMetadata(md: MediaMetadata?) {
        if (md == null) return
        val title = md.getString(MediaMetadata.METADATA_KEY_TITLE)?.trim().orEmpty()
        val artist = (md.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE))?.trim().orEmpty()
        val album = md.getString(MediaMetadata.METADATA_KEY_ALBUM)?.trim()
        val duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0L)
        if (title.isEmpty()) return

        val key = "$title|$artist|${duration / 1000}"
        if (key == currentKey) return
        currentKey = key

        val placeholder = Song(id = key, name = title, artist = artist, duration = duration)
        currentSong = placeholder
        val player = provider?.player
        player?.setPlaybackState(isPlaying())
        player?.setSong(placeholder)
        sendPosition(seek = true)
        Status.track = if (artist.isEmpty()) title else "$artist — $title"
        Status.lyrics = "поиск…"
        Status.changed()
        lookUp(key, title, artist, album, duration, attempt = 0)
    }

    /** Looks the song up; when the network fails, tries again while the same song is on. */
    private fun lookUp(key: String, title: String, artist: String, album: String?, duration: Long, attempt: Int) {

        io.execute {
            if (key != currentKey) return@execute // skipped past before its turn came
            val cached = cache.get(key)
            val result: LyricsResult? = when (cached) {
                is LyricsCache.Entry.Hit -> cached.result
                LyricsCache.Entry.Miss -> null
                null -> try {
                    Lrclib.fetch(title, artist, album, duration).also { cache.put(key, it) }
                } catch (e: IOException) {
                    val wait = RETRY_S[attempt.coerceAtMost(RETRY_S.lastIndex)]
                    main.post {
                        if (key != currentKey) return@post
                        Status.lyrics = "нет связи с LRCLIB, повтор через $wait с"
                        Status.changed()
                        main.postDelayed({ if (key == currentKey) lookUp(key, title, artist, album, duration, attempt + 1) }, wait * 1000L)
                    }
                    return@execute
                }
            }
            main.post { applyLyrics(key, title, artist, duration, result, fromCache = cached != null) }
        }
    }
    private fun applyLyrics(key: String, title: String, artist: String, duration: Long, r: LyricsResult?, fromCache: Boolean) {
        if (key != currentKey) return // track changed meanwhile
        val suffix = if (fromCache) " (кэш)" else ""
        when {
            r == null -> Status.lyrics = "не найдено в LRCLIB$suffix"
            r.instrumental -> Status.lyrics = "инструментал$suffix"
            r.synced == null -> Status.lyrics = "есть только текст без таймингов$suffix"
            else -> {
                val lines = LrcParser.toTimedLines(LrcParser.parse(r.synced), duration)
                if (lines.isEmpty()) {
                    Status.lyrics = "пустой текст$suffix"
                } else {
                    val song = Song(
                        id = key,
                        name = title,
                        artist = artist,
                        duration = duration,
                        lyrics = lines.map {
                            RichLyricLine(begin = it.begin, end = it.end, duration = it.end - it.begin, text = it.text)
                        },
                    )
                    currentSong = song
                    val player = provider?.player
                    player?.setPlaybackState(isPlaying())
                    player?.setSong(song)
                    sendPosition(seek = true)
                    Status.lyrics = "синхронизировано: ${lines.size} строк$suffix"
                }
            }
        }
        Status.changed()
    }

    private fun onState(s: PlaybackState?) {
        val expected = currentPosition()
        state = s
        val playing = isPlaying()
        provider?.player?.setPlaybackState(playing)
        val jumped = expected >= 0 && abs(currentPosition() - expected) > SEEK_THRESHOLD_MS
        sendPosition(seek = jumped || !playing)
        if (playing) startTicker() else stopTicker()
    }

    private fun isPlaying(): Boolean = state?.state == PlaybackState.STATE_PLAYING

    /** Current playback position in ms, extrapolated from the last PlaybackState; -1 if unknown. */
    private fun currentPosition(): Long {
        val s = state ?: return -1L
        if (s.position < 0) return -1L
        if (s.state != PlaybackState.STATE_PLAYING) return s.position
        val elapsed = SystemClock.elapsedRealtime() - s.lastPositionUpdateTime
        val speed = if (s.playbackSpeed > 0f) s.playbackSpeed else 1f
        return (s.position + (elapsed * speed).toLong()).coerceAtLeast(0L)
    }

    private fun sendPosition(seek: Boolean) {
        val player = provider?.player ?: return
        val pos = currentPosition()
        if (pos < 0) return
        val adjusted = (pos + Prefs.offsetMs(this)).coerceAtLeast(0L)
        if (seek) player.seekTo(adjusted) else player.setPosition(adjusted)
        lastSentPosition = adjusted
    }

    private fun startTicker() {
        main.removeCallbacks(ticker)
        main.postDelayed(ticker, TICK_MS)
    }

    private fun stopTicker() = main.removeCallbacks(ticker)

    companion object {
        const val TIDAL_PACKAGE = "com.aspiro.tidal"
        private const val TAG = "TidalLyricon"
        private const val TICK_MS = 200L
        private const val TICK_SCREEN_OFF_MS = 1_000L
        private const val SEEK_THRESHOLD_MS = 1_500L
        private const val METADATA_DEBOUNCE_MS = 400L
        private val RETRY_S = intArrayOf(10, 30, 60, 120)

        private const val LOGO_SVG =
            """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="#FFFFFF" d="M12 3v10.55A4 4 0 1 0 14 17V7h4V3h-6z"/></svg>"""
    }
}
