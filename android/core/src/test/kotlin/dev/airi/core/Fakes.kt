package dev.airi.core

import dev.airi.core.data.*
import dev.airi.core.policy.AuditSink
import dev.airi.core.policy.MemoryAuditSink
import dev.airi.core.policy.PolicyConfig
import dev.airi.core.policy.PolicyEngine
import dev.airi.core.policy.Presence
import dev.airi.core.screen.Bounds
import dev.airi.core.screen.ScreenSnapshot
import dev.airi.core.screen.UiNode
import dev.airi.core.screen.UiWindow
import dev.airi.core.tools.ToolContext
import dev.airi.core.trips.Trip
import dev.airi.core.trips.TripController

class FakeScreen : ScreenController {
    var epoch = 0L
    val actions = mutableListOf<String>()
    var label = "Send"
    /** Number of upcoming snapshots that look mid-transition (focus already on the launcher). */
    var transitionFrames = 0

    override suspend fun snapshot(maxNodes: Int): ScreenSnapshot {
        epoch++
        val focused = if (transitionFrames > 0) { transitionFrames--; "com.example.launcher" } else "com.example.chat"
        return ScreenSnapshot(
            epoch = epoch,
            packageName = focused,
            activity = "com.example.chat.MainActivity",
            width = 1080,
            height = 2400,
            windows = listOf(
                UiWindow(
                    "application", "com.example.chat", null, true,
                    listOf(
                        UiNode(1, 0, "android.widget.EditText", text = null, hint = "Message", editable = true,
                            focused = true, bounds = Bounds(0, 2200, 900, 2300)),
                        UiNode(2, 0, "android.widget.Button", text = label, clickable = true,
                            bounds = Bounds(900, 2200, 1080, 2300)),
                        UiNode(3, 0, "android.widget.EditText", text = "hunter2", password = true,
                            editable = true, bounds = Bounds(0, 100, 1080, 200)),
                    ),
                ),
            ),
        )
    }

    override suspend fun screenshot(maxEdge: Int, quality: Int, annotate: ScreenSnapshot?) =
        Screenshot(byteArrayOf(1, 2, 3), 460, 1024, 1440, 3200).also { actions += "screenshot annotate=${annotate != null}" }

    /** Frames returned by frameThumb, in order; the last one repeats. */
    var frames: List<IntArray> = listOf(IntArray(4))
    var frameIdx = 0
        private set
    override suspend fun frameThumb(): IntArray = frames[minOf(frameIdx++, frames.lastIndex)]

    override suspend fun tap(target: TapTarget, longPress: Boolean) { actions += "tap $target long=$longPress" }
    override suspend fun type(text: String, ref: Int?, clear: Boolean, submit: Boolean) {
        actions += "type '$text' ref=$ref clear=$clear submit=$submit"
    }
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) { actions += "swipe" }
    override suspend fun scroll(direction: ScrollDirection, ref: Int?) { actions += "scroll $direction $ref" }
    override suspend fun key(key: GlobalKey) { actions += "key $key" }
}

class FakeApps : AppController {
    val launched = mutableListOf<String>()
    override suspend fun listLaunchable() = listOf(
        AppInfo("com.android.chrome", "Chrome"),
        AppInfo("com.google.android.apps.messaging", "Messages"),
        AppInfo("com.google.android.gm", "Gmail"),
        AppInfo("com.google.android.apps.maps", "Maps"),
    )
    override suspend fun launch(packageName: String) { launched += packageName }
}

class FakeNotifications : NotificationController {
    var extra = emptyList<NotificationItem>()
    val log = mutableListOf<String>()
    override suspend fun list(includeRecent: Boolean, includeOngoing: Boolean) = listOfNotNull(
        NotificationItem("k1", "com.chat", "Chat", "Alice", "Lunch at noon?", null, 1_000, false, true, "msg", true, listOf("Reply", "Mark read")),
        NotificationItem("k0", "com.mail", "Mail", "Bob", "Invoice", null, 500, false, true, "email", false, emptyList(), active = false)
            .takeIf { includeRecent },
    ) + extra
    override suspend fun open(key: String) { log += "open $key" }
    override suspend fun dismiss(key: String) { log += "dismiss $key" }
    override suspend fun reply(key: String, text: String) { log += "reply $key $text" }
    override suspend fun action(key: String, label: String) { log += "action $key $label" }
}

class FakeSms : SmsController {
    var messages = listOf(
        SmsMessage(1, 7, "+15551234", "hi", 900, "inbox", true),
        SmsMessage(2, 7, "+15551234", "hello", 1_000, "sent", true),
    )
    val sent = mutableListOf<Pair<String, String>>()
    override suspend fun threads(limit: Int) = listOf(SmsThread(7, "+15551234", "Alice", "see you", 1_000, 1, 3))
    override suspend fun read(threadId: Long?, address: String?, limit: Int) = messages
    override suspend fun send(address: String, text: String): Int { sent += address to text; return 1 }
}

class FakeContacts : ContactsController {
    val all = listOf(
        Contact(1, "Alice Smith", listOf("+15551234"), emptyList()),
        Contact(2, "Alice Jones", listOf("+15559999"), emptyList()),
        Contact(3, "Bob", listOf("+15550001", "+15550002"), emptyList()),
        Contact(4, "Carol", listOf("+15550003"), listOf("carol@example.com")),
    )
    override suspend fun search(query: String, limit: Int) =
        all.filter { it.name.contains(query, true) }.take(limit)
}

class FakePhone : PhoneController {
    val dialed = mutableListOf<String>()
    var calls: List<CallLogEntry>? = listOf(CallLogEntry("+15551234", "Alice", "missed", 1_000, 0))
    override suspend fun callLog(limit: Int) = calls ?: throw AiriToolException("NO_PERMISSION", "off")
    override suspend fun dial(number: String) { dialed += number }
}

class FakeLocation : LocationController {
    var fallback = false
    override suspend fun get(fresh: Boolean, timeoutMs: Long, geocode: Boolean) =
        LocationFix(
            39.1, -94.6, 12f, null, null, null, System.currentTimeMillis(), "fused",
            if (geocode) "1 Main St" else null, lastKnownFallback = fallback,
        )
}

class FakeTrips : TripController {
    var saved = emptyList<Trip>()
    override suspend fun list() = saved
    override suspend fun set(trips: List<Trip>) { saved = trips }
}

class FakeBridge(
    override val mode: AiriMode = AiriMode.AGENT,
    override val screen: FakeScreen? = FakeScreen(),
    override val apps: FakeApps = FakeApps(),
    override val notifications: FakeNotifications? = FakeNotifications(),
    override val sms: FakeSms? = FakeSms(),
    override val contacts: FakeContacts? = FakeContacts(),
    override val phone: FakePhone? = FakePhone(),
    override val location: FakeLocation? = FakeLocation(),
    override val files: FileController? = RootedFileController(
        kotlin.io.path.createTempDirectory("airi").toFile(), "/sdcard",
    ),
) : DeviceBridge {
    override var inCall: Boolean? = false
    override val trips: FakeTrips? = FakeTrips()
    val notices = mutableListOf<String>()
    override fun notifyOwner(title: String, text: String) { notices += text }
    override suspend fun deviceInfo() = mapOf("battery_pct" to 87, "charging" to false)
}

class FakePresence(var on: Boolean = false, var last: Long = 0) : Presence {
    override fun screenOn() = on
    override fun lastOwnerInteractionMs() = last
}

fun testContext(
    bridge: FakeBridge = FakeBridge(),
    config: PolicyConfig = PolicyConfig(bridge.mode),
    audit: AuditSink = MemoryAuditSink(),
    confirm: Boolean = true,
    asked: MutableList<String> = mutableListOf(),
) = ToolContext(
    bridge = bridge,
    policy = PolicyEngine({ config }, FakePresence(), { tool, _, _ -> asked += tool; confirm }),
    audit = audit,
    settleMs = 0,
)
