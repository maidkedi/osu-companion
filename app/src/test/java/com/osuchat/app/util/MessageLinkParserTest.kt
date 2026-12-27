package com.osuchat.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageLinkParserTest {

    @Test
    fun `extracts plain https url in a sentence`() {
        val text = "check this out https://osu.ppy.sh/beatmapsets/12345 nice map"
        val spans = MessageLinkParser.extractUrls(text)
        assertEquals(1, spans.size)
        assertEquals("https://osu.ppy.sh/beatmapsets/12345", spans[0].url)
        assertEquals(text.substring(spans[0].start, spans[0].end), spans[0].url)
    }

    @Test
    fun `extracts plain http url`() {
        val text = "http://example.com/path is here"
        val spans = MessageLinkParser.extractUrls(text)
        assertEquals(1, spans.size)
        assertEquals("http://example.com/path", spans[0].url)
    }

    @Test
    fun `extracts multiple urls in one message`() {
        val text = "first https://a.example.com/x and then http://b.example.com/y done"
        val spans = MessageLinkParser.extractUrls(text)
        assertEquals(2, spans.size)
        assertEquals("https://a.example.com/x", spans[0].url)
        assertEquals("http://b.example.com/y", spans[1].url)
    }

    @Test
    fun `strips trailing punctuation`() {
        assertEquals("https://osu.ppy.sh", MessageLinkParser.extractUrls("go to https://osu.ppy.sh.").single().url)
        assertEquals("https://osu.ppy.sh", MessageLinkParser.extractUrls("go to https://osu.ppy.sh,").single().url)
        assertEquals("https://osu.ppy.sh", MessageLinkParser.extractUrls("wow https://osu.ppy.sh!").single().url)
        assertEquals("https://osu.ppy.sh", MessageLinkParser.extractUrls("really? https://osu.ppy.sh?").single().url)
        assertEquals("https://osu.ppy.sh", MessageLinkParser.extractUrls("site: https://osu.ppy.sh;").single().url)
        assertEquals("https://osu.ppy.sh", MessageLinkParser.extractUrls("https://osu.ppy.sh\"").single().url)
        assertEquals("https://osu.ppy.sh", MessageLinkParser.extractUrls("https://osu.ppy.sh'").single().url)
    }

    @Test
    fun `strips unmatched trailing paren`() {
        assertEquals(
            "https://osu.ppy.sh/community/forums",
            MessageLinkParser.extractUrls("see https://osu.ppy.sh/community/forums)").single().url
        )
        assertEquals(
            "https://osu.ppy.sh/x",
            MessageLinkParser.extractUrls("link https://osu.ppy.sh/x).").single().url
        )
        assertEquals(
            "https://osu.ppy.sh/x",
            MessageLinkParser.extractUrls("link (https://osu.ppy.sh/x]").single().url
        )
    }

    @Test
    fun `preserves balanced parentheses inside url`() {
        val url = "https://en.wikipedia.org/wiki/Osu!_(video_game)"
        val text = "read about $url here"
        val spans = MessageLinkParser.extractUrls(text)
        assertEquals(1, spans.size)
        assertEquals(url, spans[0].url)
    }

    @Test
    fun `rejects non-http schemes`() {
        assertTrue(MessageLinkParser.extractUrls("javascript:alert(1)").isEmpty())
        assertTrue(MessageLinkParser.extractUrls("file:///etc/passwd").isEmpty())
        assertTrue(MessageLinkParser.extractUrls("intent://scan/#Intent;scheme=zxing;end").isEmpty())
        assertTrue(MessageLinkParser.extractUrls("content://media/external/images").isEmpty())
    }

    @Test
    fun `ignores urls embedded in words`() {
        assertTrue(MessageLinkParser.extractUrls("nothttps://example.com").isEmpty())
        assertTrue(MessageLinkParser.extractUrls("xhttps://example.com").isEmpty())
    }

    @Test
    fun `handles empty and no-url text`() {
        assertTrue(MessageLinkParser.extractUrls("").isEmpty())
        assertTrue(MessageLinkParser.extractUrls("no links here").isEmpty())
    }

    @Test
    fun `preserves surrounding text offsets`() {
        val text = "see https://osu.ppy.sh/beatmapsets/1 awesome!"
        val span = MessageLinkParser.extractUrls(text).single()
        assertEquals("https://osu.ppy.sh/beatmapsets/1", text.substring(span.start, span.end))
        assertEquals(span.start, text.indexOf("https://"))
    }
}
