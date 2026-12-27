package io.github.tidallyricon

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import kotlin.math.abs

/** Lyrics found for a track. [synced] is LRC text; [plain] is untimed text. */
data class LyricsResult(
    val synced: String?,
    val plain: String?,
    val instrumental: Boolean,
    val source: String,
)

/** Client for https://lrclib.net (free, no key). */
object Lrclib {
    private const val TAG = "TidalLyricon"
    private const val BASE = "https://lrclib.net/api"
    private const val UA = "TidalLyricon/1.1 (personal Lyricon provider)"
    private const val DURATION_TOLERANCE_S = 3

    /**
     * Returns lyrics, or null when LRCLIB has nothing usable. Runs network I/O: call off the main
     * thread. Throws [IOException] when the answer is unknown (offline, timeout, server error),
     * so that is never mistaken for "no lyrics".
     */
    @Throws(IOException::class)
    fun fetch(title: String, artist: String, album: String?, durationMs: Long): LyricsResult? {
        val durS = if (durationMs > 0) (durationMs / 1000).toInt() else 0

        // 1. Exact signature match (fast, cached by LRCLIB).
        if (durS > 0) {
            val q = buildMap {
                put("track_name", title)
                put("artist_name", artist)
                if (!album.isNullOrBlank()) put("album_name", album)
                put("duration", durS.toString())
            }
            getJson("$BASE/get?${query(q)}")?.let { obj ->
                val r = toResult(obj, "lrclib:get")
                if (r.synced != null || r.instrumental) return r
            }
        }

        // 2. Search with cleaned title / primary artist, pick the best duration match.
        val cleanTitle = TrackText.cleanTitle(title)
        val mainArtist = TrackText.primaryArtist(artist)
        val queries = linkedSetOf(
            mapOf("track_name" to cleanTitle, "artist_name" to mainArtist),
            mapOf("track_name" to title, "artist_name" to artist),
            mapOf("q" to "$mainArtist $cleanTitle"),
        )
        var bestPlain: LyricsResult? = null
        for (q in queries) {
            val arr = getJsonArray("$BASE/search?${query(q)}") ?: continue
            val best = pickBest(arr, durS, cleanTitle, mainArtist)
            if (best != null) {
                val r = toResult(best, "lrclib:search")
                if (r.synced != null || r.instrumental) return r
                if (bestPlain == null && r.plain != null) bestPlain = r
            }
        }
        return bestPlain
    }

    private fun pickBest(arr: JSONArray, durS: Int, cleanTitle: String, artist: String): JSONObject? {
        var best: JSONObject? = null
        var bestScore = Int.MIN_VALUE
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val d = o.optDouble("duration", 0.0).toInt()
            if (durS > 0 && d > 0 && abs(d - durS) > DURATION_TOLERANCE_S) continue
            val sameLength = durS > 0 && d > 0
            if (!TrackText.sameSong(cleanTitle, artist, o.optString("trackName"), o.optString("artistName"), sameLength)) continue
            var score = 0
            if (!o.isNull("syncedLyrics") && o.optString("syncedLyrics").isNotBlank()) score += 100
            if (!o.isNull("plainLyrics") && o.optString("plainLyrics").isNotBlank()) score += 10
            if (o.optBoolean("instrumental")) score += 5
            if (durS > 0 && d > 0) score -= abs(d - durS) * 5
            if (o.optString("trackName").equals(cleanTitle, ignoreCase = true)) score += 20
            if (score > bestScore) {
                bestScore = score
                best = o
            }
        }
        return best
    }

    private fun toResult(o: JSONObject, source: String): LyricsResult {
        val synced = if (o.isNull("syncedLyrics")) null else o.optString("syncedLyrics").takeIf { it.isNotBlank() }
        val plain = if (o.isNull("plainLyrics")) null else o.optString("plainLyrics").takeIf { it.isNotBlank() }
        return LyricsResult(synced, plain, o.optBoolean("instrumental"), source)
    }

    private fun query(params: Map<String, String>): String =
        params.entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    private fun getJson(url: String): JSONObject? = httpGet(url)?.let { runCatching { JSONObject(it) }.getOrNull() }
    private fun getJsonArray(url: String): JSONArray? = httpGet(url)?.let { runCatching { JSONArray(it) }.getOrNull() }

    /** The body, or null for 404 (LRCLIB's "no such track"). Anything else unexpected throws. */
    private fun httpGet(url: String): String? {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "application/json")
            return when (val code = conn.responseCode) {
                200 -> conn.inputStream.bufferedReader().use { it.readText() }
                400, 404 -> null
                else -> throw IOException("HTTP $code")
            }
        } catch (e: IOException) {
            Log.w(TAG, "LRCLIB request failed: ${e.javaClass.simpleName}: ${e.message}")
            throw e
        } finally {
            conn.disconnect()
        }
    }
}
/** Small on-disk cache so each song is fetched once. Misses are retried after a day. */
class LyricsCache(context: Context) {
    private val dir = File(context.filesDir, "lyrics").apply { mkdirs() }

    sealed interface Entry {
        data class Hit(val result: LyricsResult) : Entry
        data object Miss : Entry
    }

    fun get(key: String): Entry? {
        val f = file(key)
        if (!f.exists()) return null
        return runCatching {
            val o = JSONObject(f.readText())
            if (o.optBoolean("none")) {
                if (System.currentTimeMillis() - o.optLong("ts") > MISS_TTL_MS) null else Entry.Miss
            } else {
                Entry.Hit(
                    LyricsResult(
                        synced = o.optString("synced").takeIf { it.isNotEmpty() },
                        plain = o.optString("plain").takeIf { it.isNotEmpty() },
                        instrumental = o.optBoolean("instrumental"),
                        source = o.optString("source", "cache"),
                    )
                )
            }
        }.getOrNull()
    }

    fun put(key: String, result: LyricsResult?) {
        val o = JSONObject().put("ts", System.currentTimeMillis())
        if (result == null) {
            o.put("none", true)
        } else {
            o.put("synced", result.synced ?: "")
            o.put("plain", result.plain ?: "")
            o.put("instrumental", result.instrumental)
            o.put("source", result.source)
        }
        runCatching { file(key).writeText(o.toString()) }
    }

    fun clear(): Int {
        val files = dir.listFiles().orEmpty()
        files.forEach { it.delete() }
        return files.size
    }

    fun size(): Int = dir.listFiles()?.size ?: 0

    private fun file(key: String): File {
        val hash = MessageDigest.getInstance("SHA-1").digest(key.lowercase().toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(dir, "$hash.json")
    }

    companion object {
        private const val MISS_TTL_MS = 24L * 60 * 60 * 1000
    }
}
