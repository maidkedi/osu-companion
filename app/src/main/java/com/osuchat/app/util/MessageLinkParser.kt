package com.osuchat.app.util

/**
 * Pure-Kotlin URL extraction for chat message text.
 *
 * Finds `http://` / `https://` URLs only (never `javascript:`, `file:`, `intent:`, `content:` etc.),
 * strips trailing punctuation (`.`, `,`, `;`, `:`, `!`, `?`, `'`, `"`, `>`) and unmatched trailing
 * `)` / `]`, while preserving balanced parentheses inside URLs
 * (e.g. `https://en.wikipedia.org/wiki/Osu!_(video_game)`).
 */
object MessageLinkParser {

    /** A URL found in text, with inclusive-exclusive character bounds [start, end). */
    data class UrlSpan(val url: String, val start: Int, val end: Int)

    private val TRAILING_PUNCTUATION = charArrayOf('.', ',', ';', ':', '!', '?', '\'', '"', '>')
    private val CLOSING_TO_OPENING = mapOf(')' to '(', ']' to '[')

    fun extractUrls(text: String): List<UrlSpan> {
        if (text.isEmpty()) return emptyList()
        val lower = text.lowercase()
        val spans = ArrayList<UrlSpan>()
        var i = 0
        while (i < text.length) {
            val matchStart = when {
                lower.startsWith("https://", i) -> i
                lower.startsWith("http://", i) -> i
                else -> -1
            }
            if (matchStart < 0) {
                i++
                continue
            }
            // Avoid matching inside words like "nothttps://x" — the char before must not be alnum.
            if (matchStart > 0 && text[matchStart - 1].isLetterOrDigit()) {
                i++
                continue
            }
            // Raw candidate: everything up to the next whitespace.
            var rawEnd = matchStart
            while (rawEnd < text.length && !text[rawEnd].isWhitespace()) rawEnd++

            // Trim trailing punctuation, then unmatched closing brackets (repeat for combos like ").").
            var urlEnd = rawEnd
            while (urlEnd > matchStart + "http://".length) {
                val c = text[urlEnd - 1]
                if (c in TRAILING_PUNCTUATION) {
                    urlEnd--
                    continue
                }
                val opening = CLOSING_TO_OPENING[c]
                if (opening != null) {
                    val candidate = text.substring(matchStart, urlEnd)
                    val closers = candidate.count { it == c }
                    val openers = candidate.count { it == opening }
                    if (closers > openers) {
                        urlEnd--
                        continue
                    }
                }
                break
            }

            if (urlEnd > matchStart) {
                spans.add(UrlSpan(text.substring(matchStart, urlEnd), matchStart, urlEnd))
            }
            i = urlEnd
        }
        return spans
    }
}
