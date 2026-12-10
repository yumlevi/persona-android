package com.persona.android

import com.persona.android.model.WebChatIds
import com.persona.android.model.WsEvent
import com.persona.android.network.PersonaClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebChatSyncTest {

    @Test
    fun validatesAndGeneratesWebChatIdsMatchingServerRegex() {
        assertTrue(WebChatIds.isValid("web:chat:abc123"))
        assertTrue(WebChatIds.isValid("web:chat:a1b2c3-d4e5f6"))
        assertFalse(WebChatIds.isValid(null))
        assertFalse(WebChatIds.isValid(""))
        assertFalse(WebChatIds.isValid("web:control-panel"))
        assertFalse(WebChatIds.isValid("web:chat:short")) // < 6 chars
        assertFalse(WebChatIds.isValid("web:chat:-leadingdash"))
        assertFalse(WebChatIds.isValid("web:chat:UPPERCASE123"))

        assertNull(WebChatIds.normalizeOrNull("web:control-panel"))
        assertEquals("web:chat:abc123", WebChatIds.normalizeOrNull("  web:chat:abc123  "))

        repeat(25) {
            val generated = WebChatIds.generate()
            assertTrue("Generated ID must match server regex: $generated", WebChatIds.isValid(generated))
            assertTrue(generated.startsWith("web:chat:"))
            assertEquals("web:chat:".length + 12, generated.length)
        }
    }

    @Test
    fun parsesMultiClientRealTimeSyncFramesFaithfully() {
        // chat:user-message
        val userEvents = PersonaClient.parseRawFrame(
            """{"type":"chat:user-message","sessionId":"web:chat:abc123def456","text":"Hello from web","userName":"alice"}"""
        )
        assertEquals(1, userEvents.size)
        val userEvt = userEvents[0] as WsEvent.ChatUserMessage
        assertEquals("web:chat:abc123def456", userEvt.sessionId)
        assertEquals("Hello from web", userEvt.text)
        assertEquals("alice", userEvt.userName)

        // chat:busy & chat:chunk & chat:cleared
        val busy = PersonaClient.parseRawFrame("""{"type":"chat:busy","sessionId":"web:chat:abc123def456"}""")
        assertEquals(WsEvent.ChatBusy("web:chat:abc123def456"), busy.single())

        val chunk = PersonaClient.parseRawFrame("""{"type":"chat:chunk","sessionId":"web:chat:abc123def456","text":"part 1"}""")
        assertEquals(WsEvent.ChatChunk("web:chat:abc123def456", "part 1"), chunk.single())

        val cleared = PersonaClient.parseRawFrame("""{"type":"chat:cleared","sessionId":"web:chat:abc123def456"}""")
        assertEquals(WsEvent.ChatCleared("web:chat:abc123def456"), cleared.single())

        // ultra_mode
        val ultra = PersonaClient.parseRawFrame("""{"type":"ultra_mode","sessionId":"web:chat:abc123def456","enabled":true,"error":"Only operator"}""")
        assertEquals(WsEvent.UltraMode("web:chat:abc123def456", true, "Only operator"), ultra.single())

        // ask_user_answer_ack emits both AskUserAck and AskUserResolved
        val ack = PersonaClient.parseRawFrame("""{"type":"ask_user_answer_ack","sessionId":"web:chat:abc123def456","qid":"q-1","ok":true,"answer":"Yes"}""")
        assertEquals(2, ack.size)
        assertEquals(WsEvent.AskUserAck("q-1", true, "Yes", null, "web:chat:abc123def456"), ack[0])
        assertEquals(WsEvent.AskUserResolved("q-1", "web:chat:abc123def456"), ack[1])
    }

    @Test
    fun parsesWebChatListWithBusyUltraDeletedErrorAndFiltersLegacyIds() {
        val raw = """
            {
              "type": "webchat:list",
              "deleted": "web:chat:old111222333",
              "error": "That chat is still working.",
              "chats": [
                {"sessionId":"web:chat:live11223344","title":"DockerHost map","messages":4,"busy":true,"ultra":true},
                {"sessionId":"web:control-panel","title":"Legacy Main","messages":99,"busy":false,"ultra":false}
              ]
            }
        """.trimIndent()

        val evt = PersonaClient.parseRawFrame(raw).single() as WsEvent.WebChatList
        assertEquals("web:chat:old111222333", evt.deleted)
        assertEquals("That chat is still working.", evt.error)
        assertEquals(1, evt.chats.size)
        assertEquals("web:chat:live11223344", evt.chats[0].sessionId)
        assertTrue(evt.chats[0].busy)
        assertTrue(evt.chats[0].ultra)
    }

    @Test
    fun parsesChatHistoryWithoutInventingLegacySessionId() {
        val rawWithSession = """
            {
              "type": "chat:history",
              "sessionId": "web:chat:hist12345678",
              "busy": true,
              "messages": [
                {"role":"user","text":"Check server","ts":"2026-12-07T10:00:00Z"},
                {"role":"assistant","text":"⚙ read_file, ⚙ grep","tools":[{"name":"read_file","input":{"path":"/app/web.js"}},{"name":"grep","input":{"pattern":"chat:tool"}}],"toolsOnly":true,"ts":"2026-12-07T10:00:01Z"},
                {"role":"assistant","text":"⚙ docker_ps","tools":[{"name":"docker_ps","input":{"command":"docker ps"}}],"toolsOnly":true,"ts":"2026-12-07T10:00:02Z"},
                {"role":"assistant","text":"All 50 containers healthy.","ts":"2026-12-07T10:00:05Z"}
              ]
            }
        """.trimIndent()

        val hist = PersonaClient.parseRawFrame(rawWithSession).single() as WsEvent.ChatHistory
        assertEquals("web:chat:hist12345678", hist.sessionId)
        assertTrue(hist.busy)
        // Consecutive tool-only history rows fold into ONE grouped tool_run block (matching web UI)
        assertEquals(3, hist.messages.size)
        assertEquals("user", hist.messages[0].role)
        assertEquals("tool_run", hist.messages[1].role)
        assertEquals("", hist.messages[1].text)
        assertEquals(3, hist.messages[1].toolCalls.size)
        assertEquals("read_file", hist.messages[1].toolCalls[0].name)
        assertEquals("/app/web.js", hist.messages[1].toolCalls[0].summary)
        assertEquals("grep", hist.messages[1].toolCalls[1].name)
        assertEquals("docker_ps", hist.messages[1].toolCalls[2].name)
        assertEquals("docker ps", hist.messages[1].toolCalls[2].summary)
        assertEquals("assistant", hist.messages[2].role)
        assertEquals("All 50 containers healthy.", hist.messages[2].text)

        // Legacy "⚙ a, ⚙ b" lines without tools[] also fold into the same grouped tool_run
        val rawLegacy = """
            {
              "type": "chat:history",
              "sessionId": "web:chat:hist12345678",
              "busy": false,
              "messages": [
                {"role":"user","text":"Hi"},
                {"role":"assistant","text":"⚙ grep, ⚙ glob"},
                {"role":"assistant","text":"⚙ read_file"},
                {"role":"assistant","text":"Done."}
              ]
            }
        """.trimIndent()
        val legacyHist = PersonaClient.parseRawFrame(rawLegacy).single() as WsEvent.ChatHistory
        assertEquals(3, legacyHist.messages.size)
        assertEquals("tool_run", legacyHist.messages[1].role)
        assertEquals(listOf("grep", "glob", "read_file"), legacyHist.messages[1].toolCalls.map { it.name })
        assertFalse(legacyHist.messages[1].isStreaming)

        // When sessionId is omitted by server, parser keeps it null (never falls back to web:control-panel)
        val rawNoSession = """{"type":"chat:history","busy":false,"messages":[]}"""
        val noSidHist = PersonaClient.parseRawFrame(rawNoSession).single() as WsEvent.ChatHistory
        assertNull(noSidHist.sessionId)
        assertFalse(noSidHist.busy)
    }
}
