package dev.airi.core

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

class FakeScreen : ScreenController {
    var epoch = 0L
    val actions = mutableListOf<String>()
    var label = "Send"

    override suspend fun snapshot(maxNodes: Int): ScreenSnapshot {
        epoch++
        return ScreenSnapshot(
            epoch = epoch,
            packageName = "com.example.chat",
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
        byteArrayOf(1, 2, 3).also { actions += "screenshot annotate=${annotate != null}" }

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

class FakeBridge(
    override val mode: AiriMode = AiriMode.AGENT,
    override val screen: FakeScreen? = FakeScreen(),
    override val apps: FakeApps = FakeApps(),
) : DeviceBridge {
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
) = ToolContext(
    bridge = bridge,
    policy = PolicyEngine({ config }, FakePresence(), { _, _, _ -> confirm }),
    audit = audit,
    settleMs = 0,
)
