package io.github.tidallyricon

/** One timestamped line from an LRC file. */
data class LrcLine(val timeMs: Long, val text: String)

/** A displayable lyric line with its time window. */
data class TimedLine(val begin: Long, val end: Long, val text: String)

object LrcParser {
    private val TIME = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val OFFSET = Regex("""^\[offset:\s*([+-]?\d+)\s*]$""", RegexOption.IGNORE_CASE)

    /** Parses LRC text. Lines with several timestamps are expanded; metadata tags are skipped. */
    fun parse(lrc: String): List<LrcLine> {
        var offset = 0L
        val out = ArrayList<LrcLine>()
        for (raw in lrc.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            OFFSET.find(line)?.let {
                offset = it.groupValues[1].toLongOrNull() ?: 0L
                continue
            }
            var rest = line
            val times = ArrayList<Long>()
            while (true) {
                val m = TIME.find(rest) ?: break
                if (m.range.first != 0) break
                times += toMs(m)
                rest = rest.substring(m.range.last + 1)
            }
            if (times.isEmpty()) continue
            val text = rest.trim()
            // Positive [offset:] means the lyrics should appear earlier.
            for (t in times) out += LrcLine((t - offset).coerceAtLeast(0L), text)
        }
        out.sortBy { it.timeMs }
        return out
    }

    private fun toMs(m: MatchResult): Long {
        val min = m.groupValues[1].toLong()
        val sec = m.groupValues[2].toLong()
        val fracRaw = m.groupValues[3]
        // ".5" = 500 ms, ".50" = 500 ms (centiseconds), ".500" = 500 ms.
        val frac = if (fracRaw.isEmpty()) 0L else fracRaw.padEnd(3, '0').take(3).toLong()
        return min * 60_000 + sec * 1_000 + frac
    }

    /**
     * Turns parsed lines into display windows. A line lasts until the next timestamp
     * (an empty line ends the previous one, which shows a gap). The last line lasts until
     * the end of the track, or at most [LAST_LINE_MAX_MS] when the duration is unknown.
     */
    fun toTimedLines(lines: List<LrcLine>, durationMs: Long): List<TimedLine> {
        val out = ArrayList<TimedLine>()
        for (i in lines.indices) {
            val l = lines[i]
            if (l.text.isBlank()) continue
            val next = lines.drop(i + 1).firstOrNull { it.timeMs > l.timeMs }?.timeMs
            val end = when {
                next != null -> next
                durationMs > l.timeMs -> durationMs
                else -> l.timeMs + LAST_LINE_MAX_MS
            }
            out += TimedLine(l.timeMs, end, l.text)
        }
        return out
    }

    const val LAST_LINE_MAX_MS = 8_000L
}

/** Normalises TIDAL metadata for searching LRCLIB. */
object TrackText {
    private val FEAT_PAREN = Regex("""\s*[(\[]\s*(feat\.?|ft\.?|featuring|with)\s[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val REMASTER_PAREN = Regex("""\s*[(\[][^)\]]*(remaster|explicit|clean version)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val REMASTER_DASH = Regex("""\s+-\s+[^-]*(remaster|explicit)[^-]*$""", RegexOption.IGNORE_CASE)
    private val FEAT_TAIL = Regex("""\s+(feat\.?|ft\.?|featuring)\s.*$""", RegexOption.IGNORE_CASE)

    fun cleanTitle(title: String): String {
        var t = title
        t = FEAT_PAREN.replace(t, "")
        t = REMASTER_PAREN.replace(t, "")
        t = REMASTER_DASH.replace(t, "")
        t = FEAT_TAIL.replace(t, "")
        return t.trim().ifEmpty { title.trim() }
    }

    /** Letters and digits only, without case or accents, so "Beyoncé!" equals "beyonce". */
    fun key(s: String): String = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
        .filter { it.isLetterOrDigit() }

    /**
     * Whether a search hit is really the wanted song. The title must match; the artist must too,
     * unless the length agrees, because names are often written in another alphabet ("Кино"/"Kino").
     */
    fun sameSong(title: String, artist: String, foundTitle: String, foundArtist: String, sameLength: Boolean): Boolean {
        val t = key(cleanTitle(title))
        val f = key(cleanTitle(foundTitle))
        val titleOk = if (t.isEmpty() || f.isEmpty()) title.trim().equals(foundTitle.trim(), ignoreCase = true)
        else t == f || (minOf(t.length, f.length) >= 4 && (t.startsWith(f) || f.startsWith(t)))
        if (!titleOk) return false
        val a = key(primaryArtist(artist))
        val b = key(foundArtist)
        val artistOk = a.isEmpty() || b.contains(a) || (b.length >= 3 && a.contains(b))
        return artistOk || (sameLength && t == f)
    }

    /** "A, B & C feat. D" -> "A". */
    fun primaryArtist(artist: String): String {
        val noFeat = FEAT_TAIL.replace(artist, "")
        return noFeat.split(',', '&', ';').first().trim().ifEmpty { artist.trim() }
    }
}
