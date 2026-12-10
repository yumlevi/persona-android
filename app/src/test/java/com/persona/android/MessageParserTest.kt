package com.persona.android

import com.persona.android.model.MessageSegment
import com.persona.android.ui.components.MessageParser
import org.junit.Assert.assertEquals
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
            [[artifact:art-tower-cleanup@2]]
        """.trimIndent()

        val segments = MessageParser.parse(sample)
        assertEquals(4, segments.size)
        assertTrue(segments[0] is MessageSegment.MarkdownText)
        val w = segments[1] as MessageSegment.WidgetBlock
        assertEquals("stats", w.widget.type)
        assertEquals("Server right now", w.widget.title)
        assertTrue(segments[2] is MessageSegment.MarkdownText)
        val a = segments[3] as MessageSegment.ArtifactCard
        assertEquals("art-tower-cleanup", a.artifactId)
        assertEquals(2, a.version)
    }
}
