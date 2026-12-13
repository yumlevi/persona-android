package com.persona.android

import com.persona.android.model.MessageSegment
import com.persona.android.ui.components.MessageParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageParserTest {

    @Test
    fun parsesProseWidgetAndArtifactInOrder() {
        val sample = """
            Here is your server summary:
            ```widget
            {"type":"stats","title":"Server right now","source":"docker stats","items":[{"label":"CPU","value":"12","unit":"%"}]}
            ```
            And the full report:
            [[artifact:art-server-cleanup@2]]
        """.trimIndent()

        val segments = MessageParser.parse(sample)
        assertEquals(4, segments.size)
        assertTrue(segments[0] is MessageSegment.MarkdownText)
        val w = segments[1] as MessageSegment.WidgetBlock
        assertEquals("stats", w.widget.type)
        assertEquals("Server right now", w.widget.title)
        assertTrue(segments[2] is MessageSegment.MarkdownText)
        val a = segments[3] as MessageSegment.ArtifactCard
        assertEquals("art-server-cleanup", a.artifactId)
        assertEquals(2, a.version)
    }

    @Test
    fun stripsSpokenTagsOutsideCodeAndPreservesInsideCode() {
        val sample = """
            Visible summary for the chat.

            <spoken>
            Short spoken summary read aloud by TTS.
            </spoken>

            Literal `<spoken>inline</spoken>` mention stays intact.

            ```xml
            <spoken>Inside fenced code stays intact</spoken>
            ```
        """.trimIndent()

        val segments = MessageParser.parse(sample)
        assertEquals(1, segments.size)
        val md = (segments[0] as MessageSegment.MarkdownText).text
        assertTrue(md.contains("Visible summary for the chat."))
        assertFalse(md.contains("Short spoken summary read aloud by TTS."))
        assertTrue(md.contains("`<spoken>inline</spoken>`"))
        assertTrue(md.contains("<spoken>Inside fenced code stays intact</spoken>"))
    }

    @Test
    fun hidesUnclosedAndPartialSpokenTagsWhileStreaming() {
        val partialOpen = "All checks passed.\n<spok"
        val segs1 = MessageParser.parse(partialOpen, isStreaming = true)
        assertEquals(1, segs1.size)
        assertEquals("All checks passed.", (segs1[0] as MessageSegment.MarkdownText).text)

        val unclosedBlock = "All checks passed.\n<spoken>Everything looks green so far"
        val segs2 = MessageParser.parse(unclosedBlock, isStreaming = true)
        assertEquals(1, segs2.size)
        assertEquals("All checks passed.", (segs2[0] as MessageSegment.MarkdownText).text)
    }

    @Test
    fun handlesStreamingUnclosedWidgetFenceWithTitleHint() {
        val partial = """
            Fetching live temperatures:
            ```widget
            {"type":"line","title":"Living Room Temp","labels":["10:00",
        """.trimIndent()

        val segs = MessageParser.parse(partial, isStreaming = true)
        assertEquals(2, segs.size)
        assertTrue(segs[0] is MessageSegment.MarkdownText)
        val w = segs[1] as MessageSegment.WidgetBlock
        assertEquals(MessageParser.LOADING_WIDGET_TYPE, w.widget.type)
        assertEquals("Living Room Temp", w.widget.title)
    }

    @Test
    fun parsesMultipleWidgetsAndUnversionedArtifacts() {
        val sample = """
            ```widget
            {"type":"timeline","title":"HVAC Mode","start":"2026-12-11T00:00:00Z","end":"2026-12-11T12:00:00Z","segments":[{"state":"heat","from":"2026-12-11T00:00:00Z","to":"2026-12-11T06:00:00Z"}]}
            ```
            Middle note with [[artifact:art-hvac-log]]
            ```widget
            {"type":"confirm","title":"Apply schedule?","text":"Turn off hallway light","items":["light.hallway"]}
            ```
        """.trimIndent()

        val segs = MessageParser.parse(sample)
        assertEquals(4, segs.size)
        assertEquals("timeline", (segs[0] as MessageSegment.WidgetBlock).widget.type)
        assertEquals("Middle note with", (segs[1] as MessageSegment.MarkdownText).text)
        val art = segs[2] as MessageSegment.ArtifactCard
        assertEquals("art-hvac-log", art.artifactId)
        assertNull(art.version)
        assertEquals("confirm", (segs[3] as MessageSegment.WidgetBlock).widget.type)
    }

    @Test
    fun degradesMalformedWidgetJsonCleanlyWithoutCrashing() {
        val sample = """
            ```widget
            {not valid json at all
            ```
            Afterwards.
        """.trimIndent()

        val segs = MessageParser.parse(sample)
        assertEquals(2, segs.size)
        assertTrue(segs[0] is MessageSegment.MarkdownText)
        assertEquals("Afterwards.", (segs[1] as MessageSegment.MarkdownText).text)
    }

    @Test
    fun handlesOnlySpokenTagMessageWithoutEmptySegments() {
        val segs = MessageParser.parse("<spoken>Just audio</spoken>")
        assertTrue(segs.isEmpty())
    }
}
