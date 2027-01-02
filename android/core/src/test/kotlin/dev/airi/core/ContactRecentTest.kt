package dev.airi.core

import dev.airi.core.data.CallLogEntry
import dev.airi.core.data.NotificationItem
import dev.airi.core.data.SmsMessage
import dev.airi.core.tools.ToolContext
import dev.airi.core.tools.createTestServerCall
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ContactRecentTest {
    private val now = System.currentTimeMillis()
    private fun minAgo(m: Int) = now - m * 60_000L
    private val bridge = FakeBridge().apply { sms!!.messages = emptyList(); phone!!.calls = emptyList() }

    private fun call(ctx: ToolContext, name: String, args: JsonObject) = runBlocking { createTestServerCall(ctx, name, args) }

    private fun recent(ctx: ToolContext = testContext(bridge), who: String = "Carol") =
        call(ctx, "contact_recent", buildJsonObject { put("who", who) })

    private fun item(title: String, category: String, ago: Int) = NotificationItem(
        "x", "com.dialer", "App", title, "hey", null, minAgo(ago), true, false, category, false, emptyList(),
    )

    @Test
    fun quietContactStillListsWhatCouldNotBeChecked(): Unit = runBlocking {
        val (err, text) = recent()
        assertFalse(err, text)
        assertContains(text, "on_call_now: no")
        assertContains(text, "texts: none found")
        assertContains(text, "calls: none found")
        assertContains(text, "not_checked: chat (RCS)")
    }

    @Test
    fun onlyTheWindowCounts(): Unit = runBlocking {
        bridge.sms!!.messages = listOf(
            SmsMessage(1, 1, "+15550003", "old text", minAgo(45), "sent", true),
            SmsMessage(2, 1, "+15550003", "on my way", minAgo(10), "sent", true),
        )
        bridge.phone!!.calls = listOf(
            CallLogEntry("(555) 0003", null, "incoming", minAgo(5), 61), // local format
            CallLogEntry("+1 555-0003", "Carol", "outgoing", minAgo(60), 2_400), // began earlier, ended 20 min ago
            CallLogEntry("+15550009", "Bob", "incoming", minAgo(3), 60),
        )
        bridge.notifications!!.extra = listOf(item("Carol", "msg", 4))
        val (_, text) = recent()
        assertContains(text, "me (sent): on my way")
        assertFalse("old text" in text)
        assertContains(text, "outgoing 2400s")
        assertContains(text, "incoming 61s")
        assertFalse("incoming 60s" in text)
        assertContains(text, "App: hey")
    }

    @Test
    fun currentCallIsMatchedOrReportedAsUnclear(): Unit = runBlocking {
        bridge.inCall = true
        assertContains(recent().second, "airi can't tell with whom")
        bridge.notifications!!.extra = listOf(item("Carol", "call", 2))
        assertContains(recent().second, "on_call_now: yes, with this person")
        bridge.notifications!!.extra = listOf(item("Bob", "call", 2))
        assertContains(recent().second, "someone else (Bob)")
        bridge.inCall = null
        assertContains(recent().second, "on_call_now: unknown")
    }

    @Test
    fun missingAccessIsNeverReportedAsNone(): Unit = runBlocking {
        bridge.phone!!.calls = null
        val b = FakeBridge(sms = null, notifications = null, phone = bridge.phone)
        val (_, text) = recent(testContext(b))
        assertContains(text, "texts: not checked")
        assertContains(text, "calls: not checked")
        for (s in listOf("SMS", "call log", "notifications")) assertContains(text.substringAfter("not_checked:"), s)
    }

    @Test
    fun limitedRunsReachOnlyListedPeople(): Unit = runBlocking {
        val ctx = testContext(bridge).limitedTo(setOf("sms_send", "contact_recent"), setOf("+15550003"), "trigger")
        fun send(to: String) = call(ctx, "sms_send", buildJsonObject { put("to", to); put("text", "hi") })
        assertFalse(send("Carol").first)
        assertEquals(1, bridge.notices.size)
        for (r in listOf(send("Alice Smith"), send("+15559999"), recent(ctx, "Alice Smith"))) {
            assertTrue(r.first)
            assertContains(r.second, "PERSON_NOT_ALLOWED")
        }
        assertEquals(1, bridge.sms!!.sent.size)
        call(testContext(bridge), "sms_send", buildJsonObject { put("to", "Alice Smith"); put("text", "hi") })
        assertEquals(1, bridge.notices.size) // ordinary sends don't notify
    }
}
