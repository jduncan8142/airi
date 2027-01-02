package dev.airi.core

import dev.airi.core.policy.Decision
import dev.airi.core.policy.PolicyConfig
import dev.airi.core.tools.ToolContext
import dev.airi.core.tools.createTestServerCall
import dev.airi.core.tools.resolveRecipient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DataToolsTest {
    private fun call(ctx: ToolContext, name: String, args: JsonObject = JsonObject(emptyMap())) =
        runBlocking { createTestServerCall(ctx, name, args) }

    @Test
    fun recipients() = runBlocking {
        val c = FakeContacts()
        assertEquals("+15551234", resolveRecipient("+1 (555) 1234", c))
        assertEquals("+15550003", resolveRecipient("carol", c))
        assertEquals("+15551234", resolveRecipient("Alice Smith", c))
        assertEquals("AMBIGUOUS", assertFailsWith<AiriToolException> { resolveRecipient("alice", c) }.code)
        assertEquals("AMBIGUOUS", assertFailsWith<AiriToolException> { resolveRecipient("bob", c) }.code)
        assertEquals("NOT_FOUND", assertFailsWith<AiriToolException> { resolveRecipient("zed", c) }.code)
        assertEquals("NEED_NUMBER", assertFailsWith<AiriToolException> { resolveRecipient("carol", null) }.code)
    }

    @Test
    fun smsSendDoesNotAskByDefault() {
        val bridge = FakeBridge(mode = AiriMode.USER)
        val asked = mutableListOf<String>()
        val ctx = testContext(bridge, PolicyConfig(AiriMode.USER), asked = asked)
        assertFalse(call(ctx, "sms_send", buildJsonObject { put("to", "Carol"); put("text", "hi") }).first)
        assertTrue(asked.isEmpty())
        assertEquals(1, bridge.sms!!.sent.size)
    }

    private val askFirst = PolicyConfig(AiriMode.USER, overrides = mapOf("sms_send" to Decision.CONFIRM))

    @Test
    fun smsSendAsksWhenSetToConfirm() {
        val bridge = FakeBridge(mode = AiriMode.USER)
        val asked = mutableListOf<String>()
        val ctx = testContext(bridge, askFirst, asked = asked)
        val (err, text) = call(ctx, "sms_send", buildJsonObject { put("to", "Carol"); put("text", "hi") })
        assertFalse(err, text)
        assertEquals(listOf("sms_send"), asked)
        assertEquals(listOf("+15550003" to "hi"), bridge.sms!!.sent)
    }

    @Test
    fun smsSendDeclined() {
        val bridge = FakeBridge(mode = AiriMode.USER)
        val ctx = testContext(bridge, askFirst, confirm = false)
        val (err, text) = call(ctx, "sms_send", buildJsonObject { put("to", "Carol"); put("text", "hi") })
        assertTrue(err)
        assertContains(text, "NOT_CONFIRMED")
        assertTrue(bridge.sms!!.sent.isEmpty())
    }

    @Test
    fun dialAlwaysAsksEvenInAgentMode() {
        val bridge = FakeBridge()
        val asked = mutableListOf<String>()
        call(testContext(bridge, asked = asked), "call_dial", buildJsonObject { put("to", "+15550003") })
        assertEquals(listOf("call_dial"), asked)
        assertEquals(listOf("+15550003"), bridge.phone!!.dialed)
    }

    @Test
    fun notificationsListAndActions() {
        val bridge = FakeBridge()
        val ctx = testContext(bridge)
        val (_, active) = call(ctx, "notifications_list")
        assertContains(active, "[k1]")
        assertContains(active, "Alice | Lunch at noon? [can reply] [actions: Reply, Mark read]")
        assertFalse(active.contains("[gone]"))
        val (_, recent) = call(ctx, "notifications_list", buildJsonObject { put("include_recent", true) })
        assertContains(recent, "Mail [gone]")
        call(ctx, "notification_reply", buildJsonObject { put("key", "k1"); put("text", "yes") })
        call(ctx, "notification_dismiss", buildJsonObject { put("key", "k1") })
        assertEquals(listOf("reply k1 yes", "dismiss k1"), bridge.notifications!!.log)
    }

    @Test
    fun smsAndLocationOutput() {
        val ctx = testContext()
        assertContains(call(ctx, "sms_threads").second, "thread_id=7 Alice <+15551234>")
        val read = call(ctx, "sms_read", buildJsonObject { put("thread_id", 7) }).second
        assertContains(read, "<+15551234>: hi")
        assertContains(read, "me: hello")
        assertContains(read, "chat (RCS) messages may be missing")
        val loc = call(ctx, "location_get").second
        assertContains(loc, "lat=39.1 lon=-94.6 accuracy=12m")
        assertContains(loc, "address: 1 Main St")
        assertFalse(loc.contains("last known"))
    }

    @Test
    fun locationSaysWhenItFellBackToLastKnown() {
        val bridge = FakeBridge()
        bridge.location!!.fallback = true
        val loc = call(testContext(bridge), "location_get").second
        assertContains(loc, "no fresh fix within the timeout; this is the last known location")
    }

    @Test
    fun filesWriteThenRead() {
        val ctx = testContext()
        val (err, w) = call(ctx, "files_write", buildJsonObject { put("path", "/Download/n.txt"); put("text", "note") })
        assertFalse(err, w)
        assertContains(call(ctx, "files_read", buildJsonObject { put("path", "/Download/n.txt") }).second, "note")
        assertContains(call(ctx, "files_list", buildJsonObject { put("path", "/Download") }).second, "/Download/n.txt")
    }

    @Test
    fun dataToolsHiddenWithoutPermissions() {
        val ctx = testContext(FakeBridge(notifications = null, sms = null, contacts = null, phone = null, location = null, files = null))
        val names = runBlocking { createAiriMcpServer(ctx).tools.keys }
        assertTrue(names.none { it.startsWith("sms") || it.startsWith("notification") || it.startsWith("files") || it.startsWith("call") || it.startsWith("location") })
    }
}
