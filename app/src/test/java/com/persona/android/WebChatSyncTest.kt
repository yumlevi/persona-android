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

    @Test
    fun supportsCliSessionIdsWithoutAllowingControlPanel() {
        assertTrue(WebChatIds.isCliSession("cli:alice@desktop-1"))
        assertFalse(WebChatIds.isCliSession("web:chat:abc123"))
        assertFalse(WebChatIds.isCliSession("web:control-panel"))

        assertTrue(WebChatIds.isSupportedSession("web:chat:abc123"))
        assertTrue(WebChatIds.isSupportedSession("cli:alice@desktop-1"))
        assertFalse(WebChatIds.isSupportedSession("web:control-panel"))

        assertNull(WebChatIds.normalizeOrNull("cli:alice@desktop-1"))
        assertEquals("cli:alice@desktop-1", WebChatIds.normalizeSessionOrNull("  cli:alice@desktop-1  "))
        assertEquals("web:chat:abc123", WebChatIds.normalizeSessionOrNull("web:chat:abc123"))
        assertNull(WebChatIds.normalizeSessionOrNull("web:control-panel"))
    }

    @Test
    fun parsesWebChatListWithBookmarksAuthProfileWaitingAndWakeups() {
        val raw = """
            {
              "type": "webchat:list",
              "chats": [
                {
                  "sessionId": "web:chat:bm1122334455",
                  "title": "Work sprint",
                  "messages": 12,
                  "busy": false,
                  "ultra": true,
                  "bookmarked": true,
                  "bookmarkedAt": "2026-12-10T15:00:00Z",
                  "authProfile": "work",
                  "waiting": true,
                  "wakeups": [
                    {"id": 42, "fireAt": 1765400000000, "reason": "Check deploy status", "created": 1765390000000}
                  ]
                },
                {
                  "sessionId": "web:chat:legacy123456",
                  "title": "Old format chat",
                  "messages": 2
                }
              ]
            }
        """.trimIndent()

        val evt = PersonaClient.parseRawFrame(raw).single() as WsEvent.WebChatList
        assertEquals(2, evt.chats.size)

        val rich = evt.chats[0]
        assertTrue(rich.bookmarked)
        assertEquals("2026-12-10T15:00:00Z", rich.bookmarkedAt)
        assertEquals("work", rich.authProfile)
        assertTrue(rich.waiting)
        assertEquals(1, rich.wakeups.size)
        assertEquals(42L, rich.wakeups[0].id)
        assertEquals(1765400000000L, rich.wakeups[0].fireAt)
        assertEquals("Check deploy status", rich.wakeups[0].reason)

        // Backwards compatibility with older payloads missing new fields
        val legacy = evt.chats[1]
        assertFalse(legacy.bookmarked)
        assertNull(legacy.bookmarkedAt)
        assertEquals("personal", legacy.authProfile)
        assertFalse(legacy.waiting)
        assertTrue(legacy.wakeups.isEmpty())
    }

    @Test
    fun parsesEffortAuthProfileWakeupsSearchAndDeleteAckFrames() {
        val effort = PersonaClient.parseRawFrame(
            """{"type":"effort_mode","sessionId":"web:chat:eff123456789","level":"high"}"""
        ).single() as WsEvent.EffortMode
        assertEquals("web:chat:eff123456789", effort.sessionId)
        assertEquals("high", effort.level)
        assertNull(effort.error)

        val profile = PersonaClient.parseRawFrame(
            """{"type":"auth_profile","sessionId":"web:chat:eff123456789","profile":"work"}"""
        ).single() as WsEvent.AuthProfile
        assertEquals("web:chat:eff123456789", profile.sessionId)
        assertEquals("work", profile.profile)
        assertNull(profile.error)

        val wakeups = PersonaClient.parseRawFrame(
            """{"type":"session:wakeups","sessionId":"web:chat:eff123456789","wakeups":[{"id":7,"fireAt":1765410000000,"reason":"Ping CI","created":1765400000000}]}"""
        ).single() as WsEvent.SessionWakeups
        assertEquals("web:chat:eff123456789", wakeups.sessionId)
        assertEquals(1, wakeups.wakeups.size)
        assertEquals(7L, wakeups.wakeups[0].id)
        assertEquals("Ping CI", wakeups.wakeups[0].reason)

        val search = PersonaClient.parseRawFrame(
            """
            {
              "type": "webchat:search-results",
              "reqId": "sr-3",
              "query": "server gpu",
              "results": [
                {
                  "sessionId": "web:chat:srch12345678",
                  "title": "Server GPU Passthrough",
                  "snippet": "…passed through discrete GPU…",
                  "role": "assistant",
                  "bookmarked": true,
                  "updated": "2026-12-10T12:00:00Z",
                  "matchCount": 3
                },
                {
                  "sessionId": "web:control-panel",
                  "title": "Ignored legacy"
                }
              ]
            }
            """.trimIndent()
        ).single() as WsEvent.WebChatSearchResults
        assertEquals("sr-3", search.reqId)
        assertEquals("server gpu", search.query)
        assertEquals(1, search.results.size)
        assertEquals("web:chat:srch12345678", search.results[0].sessionId)
        assertTrue(search.results[0].bookmarked)
        assertEquals(3, search.results[0].matchCount)

        val deleteAck = PersonaClient.parseRawFrame(
            """
            {
              "type": "chat:delete-message:ack",
              "ok": true,
              "sessionId": "web:chat:eff123456789",
              "deletedCount": 2,
              "memoryCleanup": {
                "episodesDeleted": 1,
                "attributesDeleted": 2,
                "attributesReverted": 1
              }
            }
            """.trimIndent()
        ).single() as WsEvent.DeleteMessageAck
        assertTrue(deleteAck.ok)
        assertEquals("web:chat:eff123456789", deleteAck.sessionId)
        assertEquals(2, deleteAck.deletedCount)
        assertEquals(1, deleteAck.episodesDeleted)
        assertEquals(3, deleteAck.factsCleaned)
        assertNull(deleteAck.error)
    }

    @Test
    fun parsesSubagentStartToolAndDoneFrames() {
        val start = PersonaClient.parseRawFrame(
            """{"type":"subagent:start","sessionId":"web:chat:sub123456789","taskId":"t-1","task":"Audit gradle config","model":"claude-sonnet","join":"build-group"}"""
        ).single() as WsEvent.SubagentEvent
        assertEquals("subagent:start", start.eventType)
        assertEquals("web:chat:sub123456789", start.sessionId)
        assertEquals("t-1", start.taskId)
        assertEquals("Audit gradle config", start.task)
        assertEquals("claude-sonnet", start.model)
        assertEquals("build-group", start.join)

        val toolCall = PersonaClient.parseRawFrame(
            """{"type":"subagent:tool_call","sessionId":"web:chat:sub123456789","taskId":"t-1","iteration":2,"tool":"read_file","input":{"path":"/app/gateways/web.js"}}"""
        ).single() as WsEvent.SubagentEvent
        assertEquals("subagent:tool_call", toolCall.eventType)
        assertEquals(2, toolCall.iteration)
        assertEquals("read_file", toolCall.tool)
        assertEquals("/app/gateways/web.js", toolCall.detail)

        val done = PersonaClient.parseRawFrame(
            """{"type":"subagent:done","sessionId":"web:chat:sub123456789","taskId":"t-1","elapsed":4.5,"toolCalls":3}"""
        ).single() as WsEvent.SubagentEvent
        assertEquals("subagent:done", done.eventType)
        assertEquals(4500L, done.durationMs)
    }

    @Test
    fun parsesCliSessionsObserveOkAndToolApprovals() {
        val listEvt = PersonaClient.parseRawFrame(
            """
            {
              "type": "cli:sessions",
              "sessions": [
                {
                  "sessionId": "cli:alice@macbook:abc",
                  "title": "persona-android",
                  "project": "persona-android",
                  "branch": "main",
                  "cwd": "/Users/alice/persona-android",
                  "os": "darwin",
                  "clientKind": "desktop",
                  "online": true,
                  "busy": true,
                  "authProfile": "work",
                  "updated": "2026-12-11T09:00:00Z"
                }
              ],
              "offlineSessions": [
                {
                  "sessionId": "cli:alice@workstation:xyz",
                  "title": "Old CLI session",
                  "project": "infra",
                  "online": false,
                  "busy": false,
                  "authProfile": "personal"
                }
              ]
            }
            """.trimIndent()
        ).single() as WsEvent.CliSessionsList
        assertEquals(1, listEvt.online.size)
        assertEquals("cli:alice@macbook:abc", listEvt.online[0].sessionId)
        assertEquals("desktop", listEvt.online[0].clientKind)
        assertTrue(listEvt.online[0].online)
        assertTrue(listEvt.online[0].busy)
        assertEquals("work", listEvt.online[0].authProfile)

        assertEquals(1, listEvt.offline.size)
        assertEquals("cli:alice@workstation:xyz", listEvt.offline[0].sessionId)
        assertFalse(listEvt.offline[0].online)

        val observeOk = PersonaClient.parseRawFrame(
            """
            {
              "type": "session:observe:ok",
              "sessionId": "cli:alice@macbook:abc",
              "active": true,
              "cliConnected": true,
              "pendingApprovals": [
                {"id": "tool-99", "name": "exec", "summary": "rm -rf build/", "dangerous": true}
              ]
            }
            """.trimIndent()
        ).single() as WsEvent.SessionObserveOk
        assertEquals("cli:alice@macbook:abc", observeOk.sessionId)
        assertTrue(observeOk.active)
        assertTrue(observeOk.cliConnected)
        assertEquals(1, observeOk.pendingApprovals.size)
        assertEquals("tool-99", observeOk.pendingApprovals[0].id)
        assertEquals("exec", observeOk.pendingApprovals[0].name)
        assertTrue(observeOk.pendingApprovals[0].dangerous)

        val awaiting = PersonaClient.parseRawFrame(
            """
            {
              "type": "tool:awaiting-approval",
              "sessionId": "cli:alice@macbook:abc",
              "id": "tool-100",
              "name": "write_file",
              "summary": "/etc/hosts",
              "dangerous": true
            }
            """.trimIndent()
        ).single() as WsEvent.ToolAwaitingApproval
        assertEquals("cli:alice@macbook:abc", awaiting.sessionId)
        assertEquals("tool-100", awaiting.approval.id)
        assertEquals("write_file", awaiting.approval.name)
        assertTrue(awaiting.approval.dangerous)

        val resolved = PersonaClient.parseRawFrame(
            """{"type":"tool:approval-resolved","sessionId":"cli:alice@macbook:abc","id":"tool-100","allowed":true}"""
        ).single() as WsEvent.ToolApprovalResolved
        assertEquals("cli:alice@macbook:abc", resolved.sessionId)
        assertEquals("tool-100", resolved.toolId)

        val statusOff = PersonaClient.parseRawFrame(
            """{"type":"cli:status","sessionId":"cli:alice@macbook:abc","cliConnected":false}"""
        ).single() as WsEvent.CliStatus
        assertEquals("cli:alice@macbook:abc", statusOff.sessionId)
        assertFalse(statusOff.cliConnected)

        val observeErr = PersonaClient.parseRawFrame(
            """{"type":"session:observe:error","sessionId":"cli:alice@macbook:abc","error":"Access denied"}"""
        ).single() as WsEvent.SessionObserveError
        assertEquals("cli:alice@macbook:abc", observeErr.sessionId)
        assertEquals("Access denied", observeErr.error)
    }

    @Test
    fun parsesChatHistoryMetadataDbIdsTasksWakeupsAndChatDoneIdsAndFromPeer() {
        val hist = PersonaClient.parseRawFrame(
            """
            {
              "type": "chat:history",
              "sessionId": "cli:alice@macbook:abc",
              "busy": true,
              "cliConnected": true,
              "authProfile": "work",
              "tasks": [
                {"taskId": "sub-1", "task": "Run tests", "model": "sonnet", "startedAt": 1765400000000, "join": "j1"}
              ],
              "wakeups": [
                {"id": 11, "fireAt": 1765405000000, "reason": "Follow up", "created": 1765400000000}
              ],
              "messages": [
                {"id": 101, "role": "user", "text": "Hello", "ts": "2026-12-11T10:00:00Z"},
                {"id": 102, "role": "assistant", "text": "Hi there", "ts": "2026-12-11T10:00:02Z"}
              ]
            }
            """.trimIndent()
        ).single() as WsEvent.ChatHistory

        assertEquals("cli:alice@macbook:abc", hist.sessionId)
        assertEquals("work", hist.authProfile)
        assertEquals(true, hist.cliConnected)
        assertEquals(1, hist.tasks.size)
        assertEquals("sub-1", hist.tasks[0].taskId)
        assertEquals(1, hist.wakeups.size)
        assertEquals(11L, hist.wakeups[0].id)
        assertEquals(2, hist.messages.size)
        assertEquals(101L, hist.messages[0].dbMessageId)
        assertEquals(102L, hist.messages[1].dbMessageId)

        val done = PersonaClient.parseRawFrame(
            """
            {
              "type": "chat:done",
              "sessionId": "web:chat:done12345678",
              "text": "All set",
              "userMessageId": 201,
              "assistantMessageId": 202,
              "fromPeer": true,
              "audioStreamUrl": "/api/voice/stream?token=xyz"
            }
            """.trimIndent()
        ).single() as WsEvent.ChatDone
        assertEquals("web:chat:done12345678", done.sessionId)
        assertEquals(201L, done.userMessageId)
        assertEquals(202L, done.assistantMessageId)
        assertTrue(done.fromPeer)
        assertEquals("/api/voice/stream?token=xyz", done.audioStreamUrl)
    }
}
