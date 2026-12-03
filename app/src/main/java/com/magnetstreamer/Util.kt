package com.magnetstreamer

import java.util.Locale

object Media {
    private val audioExt = setOf(
        "mp3", "m4a", "m4b", "aac", "ogg", "oga", "opus", "flac", "wav", "wma", "mka", "aif", "aiff", "amr"
    )
    private val videoExt = setOf(
        "mp4", "m4v", "mkv", "webm", "avi", "mov", "wmv", "flv", "ts", "m2ts", "mts", "mpg", "mpeg", "3gp", "ogv"
    )

    /** MP4-container formats that can carry embedded chapters. */
    val mp4Family = setOf("m4b", "m4a", "mp4", "m4v", "mov")

    fun ext(name: String) = name.substringAfterLast('.', "").lowercase(Locale.US)
    fun isAudio(name: String) = ext(name) in audioExt
    fun isVideo(name: String) = ext(name) in videoExt
    fun isMedia(name: String) = isAudio(name) || isVideo(name)

    fun mime(name: String): String = when (ext(name)) {
        "mp3" -> "audio/mpeg"
        "m4a", "m4b" -> "audio/mp4"
        "aac" -> "audio/aac"
        "ogg", "oga" -> "audio/ogg"
        "opus" -> "audio/opus"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "wma" -> "audio/x-ms-wma"
        "mka" -> "audio/x-matroska"
        "aif", "aiff" -> "audio/aiff"
        "amr" -> "audio/amr"
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "avi" -> "video/x-msvideo"
        "mov" -> "video/quicktime"
        "wmv" -> "video/x-ms-wmv"
        "flv" -> "video/x-flv"
        "ts", "m2ts", "mts" -> "video/mp2t"
        "mpg", "mpeg" -> "video/mpeg"
        "3gp" -> "video/3gpp"
        "ogv" -> "video/ogg"
        "txt", "nfo", "log", "cue" -> "text/plain"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "pdf" -> "application/pdf"
        "epub" -> "application/epub+zip"
        else -> "application/octet-stream"
    }

    fun icon(name: String) = when {
        isAudio(name) -> "🎧"
        isVideo(name) -> "🎬"
        ext(name) in setOf("jpg", "jpeg", "png", "gif", "webp") -> "🖼"
        ext(name) in setOf("pdf", "epub", "txt", "nfo") -> "📄"
        else -> "📦"
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes / 1024.0
    var i = 0
    while (value >= 1024 && i < units.size - 1) {
        value /= 1024; i++
    }
    return String.format(Locale.US, if (value < 10) "%.1f %s" else "%.0f %s", value, units[i])
}

fun formatDuration(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}

/**
 * Sorts "Chapter 2" before "Chapter 10" — important for audiobook chapters.
 * Allocation-free, so sorting thousands of books stays fast.
 */
object NaturalOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var si = i
                while (si < a.length && a[si] == '0') si++
                var sj = j
                while (sj < b.length && b[sj] == '0') sj++
                var ei = si
                while (ei < a.length && a[ei].isDigit()) ei++
                var ej = sj
                while (ej < b.length && b[ej].isDigit()) ej++
                val lenA = ei - si
                val lenB = ej - sj
                if (lenA != lenB) return lenA - lenB
                for (k in 0 until lenA) {
                    val d = a[si + k] - b[sj + k]
                    if (d != 0) return d
                }
                i = ei
                j = ej
            } else {
                val d = ca.lowercaseChar() - cb.lowercaseChar()
                if (d != 0) return d
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}

/** Accepts a full magnet link, a bare 40-char hex info-hash, or text containing a magnet link. */
fun normalizeMagnet(input: String): String? {
    val text = input.trim()
    val found = Regex("magnet:\\?[^\\s\"'<>]+", RegexOption.IGNORE_CASE).find(text)?.value
    if (found != null) return found
    if (Regex("^[0-9a-fA-F]{40}$").matches(text)) return "magnet:?xt=urn:btih:$text"
    return null
}

fun booksLabel(n: Int): String = if (n == 1) "1 book" else "$n books"

/** The v1 info-hash of a magnet link as lowercase hex (from hex or base32 btih), or null. */
fun magnetHash(magnet: String): String? {
    val v = Regex("xt=urn:btih:([0-9a-zA-Z]+)", RegexOption.IGNORE_CASE).find(magnet)?.groupValues?.get(1) ?: return null
    return when (v.length) {
        40 -> v.lowercase().takeIf { h -> h.all { it in '0'..'9' || it in 'a'..'f' } }
        32 -> base32ToHex(v.uppercase())
        else -> null
    }
}

private fun base32ToHex(s: String): String? {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    var bits = 0L
    var n = 0
    val out = StringBuilder()
    for (c in s) {
        val v = alphabet.indexOf(c)
        if (v < 0) return null
        bits = (bits shl 5) or v.toLong()
        n += 5
        if (n >= 8) {
            n -= 8
            out.append("%02x".format(((bits shr n) and 0xff).toInt()))
        }
    }
    return out.toString().takeIf { it.length == 40 }
}
