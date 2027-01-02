package dev.airi.core

import dev.airi.core.policy.Decision
import dev.airi.core.policy.MemoryAuditSink
import dev.airi.core.policy.PolicyConfig
import dev.airi.core.tools.ToolContext
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.engine.EmbeddedServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AiriHttpTest {
    private val token = "t".repeat(40)
    private var server: EmbeddedServer<*, *>? = null
    private val client = HttpClient(io.ktor.client.engine.cio.CIO)
    private var port = 0
    private var nextId = 1

    private fun start(ctx: ToolContext) = runBlocking {
        server = startAiriHttpServer(AiriHttpConfig(token = token, port = 0), ctx)
        port = server!!.engine.resolvedConnectors().single().port
    }

    @AfterTest
    fun stop() {
        client.close()
        server?.stop(100, 500)
    }

    private suspend fun rpc(body: String, auth: String? = "Bearer $token", origin: String? = null): HttpResponse =
        client.post("http://127.0.0.1:$port/mcp") {
            auth?.let { header(HttpHeaders.Authorization, it) }
            origin?.let { header(HttpHeaders.Origin, it) }
            header(HttpHeaders.Accept, "application/json, text/event-stream")
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    /** Calls a tool and returns (isError, concatenated text). */
    private suspend fun call(name: String, args: JsonObject = JsonObject(emptyMap())): Pair<Boolean, String> {
        val body = buildJsonObject {
            put("jsonrpc", "2.0"); put("id", nextId++); put("method", "tools/call")
            put("params", buildJsonObject { put("name", name); put("arguments", args) })
        }
        val res = Json.parseToJsonElement(rpc(body.toString()).bodyAsText()).jsonObject
        val result = res["result"]?.jsonObject ?: error("no result: $res")
        val isError = result["isError"]?.jsonPrimitive?.content == "true"
        val text = result["content"]!!.jsonArray.joinToString("\n") {
            it.jsonObject["text"]?.jsonPrimitive?.content ?: "<${it.jsonObject["type"]!!.jsonPrimitive.content}>"
        }
        return isError to text
    }

    private suspend fun toolNames(): List<String> {
        val res = rpc("""{"jsonrpc":"2.0","id":99,"method":"tools/list","params":{}}""").bodyAsText()
        return Json.parseToJsonElement(res).jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
    }

    private val init = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}"""

    @Test
    fun rejectsMissingToken() = runBlocking {
        start(testContext())
        assertEquals(HttpStatusCode.Unauthorized, rpc(init, auth = null).status)
        assertEquals(HttpStatusCode.Unauthorized, rpc(init, auth = "Bearer wrong").status)
    }

    @Test
    fun rejectsForeignBrowserOrigin() = runBlocking {
        start(testContext())
        assertEquals(HttpStatusCode.Forbidden, rpc(init, origin = "https://evil.example").status)
        assertEquals(HttpStatusCode.OK, rpc(init, origin = "http://localhost:3000").status)
    }

    @Test
    fun initializeWithToken() = runBlocking {
        start(testContext())
        val res = rpc(init)
        assertEquals(HttpStatusCode.OK, res.status)
        assertContains(res.bodyAsText(), "\"airi\"")
    }

    @Test
    fun deviceInfoTool() = runBlocking {
        start(testContext())
        val (err, text) = call("device_info")
        assertFalse(err)
        assertContains(text, "battery_pct")
        assertContains(text, "\"mode\":\"agent\"")
    }

    @Test
    fun screenToolsHiddenWithoutAccessibility() = runBlocking {
        start(testContext(FakeBridge(screen = null)))
        val names = toolNames()
        assertTrue("device_info" in names && "app_launch" in names)
        assertFalse(names.any { it.startsWith("screen_") || it.startsWith("ui_") })
    }

    @Test
    fun deniedToolHidden() = runBlocking {
        start(testContext(config = PolicyConfig(AiriMode.AGENT, overrides = mapOf("ui_tap" to Decision.DENY))))
        val names = toolNames()
        assertFalse("ui_tap" in names)
        assertTrue("ui_type" in names)
    }

    @Test
    fun screenReadMasksPasswords() = runBlocking {
        start(testContext())
        val (err, text) = call("screen_read")
        assertFalse(err)
        assertContains(text, "#2 Button \"Send\" clickable")
        assertContains(text, "[epoch] 1")
        assertContains(text, "•••")
        assertFalse(text.contains("hunter2"))
    }

    @Test
    fun screenReadWaitsForWindowTransitionToSettle() = runBlocking {
        val bridge = FakeBridge()
        bridge.screen!!.transitionFrames = 2
        start(testContext(bridge))
        val (err, text) = call("screen_read")
        assertFalse(err, text)
        assertContains(text, "[epoch] 3") // two mid-transition reads were discarded
    }

    @Test
    fun tapInScreenshotSpaceIsScaledToScreen() = runBlocking {
        val bridge = FakeBridge()
        start(testContext(bridge))
        val (e0, t0) = call("ui_tap", buildJsonObject { put("x", 100); put("y", 200); put("space", "screenshot") })
        assertTrue(e0, t0) // no screenshot taken yet
        val (_, shot) = call("screen_screenshot")
        assertContains(shot, "460x1024 of screen 1440x3200")
        val (err, text) = call("ui_tap", buildJsonObject { put("x", 100); put("y", 200); put("space", "screenshot"); put("observe", false) })
        assertFalse(err, text)
        assertEquals("tap Point(x=313, y=625) long=false", bridge.screen!!.actions.last())
    }

    @Test
    fun swipeCanWaitForStableFrameAndReturnScreenshot() = runBlocking {
        val bridge = FakeBridge()
        start(testContext(bridge))
        call("screen_screenshot")
        val (err, text) = call("ui_swipe", buildJsonObject {
            put("x1", 46); put("y1", 512); put("x2", 92); put("y2", 512)
            put("space", "screenshot"); put("wait_stable", true); put("screenshot", true)
        })
        assertFalse(err, text)
        assertContains(text, "swiped; stable after")
        assertContains(text, "[screenshot] 460x1024")
        assertTrue(bridge.screen!!.actions.any { it == "swipe" })
    }

    @Test
    fun waitStableReturnsOnceFramesStopChanging() = runBlocking {
        val bridge = FakeBridge()
        bridge.screen!!.frames = listOf(IntArray(4) { 0 }, IntArray(4) { 200 }, IntArray(4) { 201 })
        start(testContext(bridge))
        val (err, text) = call("ui_wait", buildJsonObject { put("stable", true); put("screenshot", true) })
        assertFalse(err, text)
        assertContains(text, "stable after")
        assertContains(text, "[screenshot] 460x1024")
    }

    @Test
    fun waitStableNeedsTwoQuietPairsByDefault() = runBlocking {
        val bridge = FakeBridge()
        val screen = bridge.screen!!
        // A pause before the animation starts must not count as settled.
        screen.frames = listOf(IntArray(4) { 0 }, IntArray(4) { 0 }, IntArray(4) { 200 }, IntArray(4) { 200 })
        start(testContext(bridge))
        val (err, text) = call("ui_wait", buildJsonObject { put("stable", true) })
        assertFalse(err, text)
        assertContains(text, "stable after")
        assertEquals(5, screen.frameIdx) // pairs: 0,0 | 0,200 reset | 200,200 | 200,200 -> settled
    }

    @Test
    fun waitStableWithOneFrameReturnsOnFirstQuietPair() = runBlocking {
        val bridge = FakeBridge()
        val screen = bridge.screen!!
        screen.frames = listOf(IntArray(4) { 0 }, IntArray(4) { 0 }, IntArray(4) { 200 })
        start(testContext(bridge))
        val (err, text) = call("ui_wait", buildJsonObject { put("stable", true); put("stable_frames", 1) })
        assertFalse(err, text)
        assertEquals(2, screen.frameIdx)
    }

    @Test
    fun tapWithCurrentEpochSucceeds() = runBlocking {
        val bridge = FakeBridge()
        start(testContext(bridge))
        call("screen_read")
        val (err, text) = call("ui_tap", buildJsonObject { put("ref", 2); put("epoch", 1) })
        assertFalse(err, text)
        assertEquals("tap Ref(ref=2) long=false", bridge.screen!!.actions.single())
        assertContains(text, "[epoch] 2") // fresh observation after the action
    }

    @Test
    fun tapWithStaleEpochReturnsFreshObservation() = runBlocking {
        val bridge = FakeBridge()
        start(testContext(bridge))
        call("screen_read") // epoch 1
        call("screen_read") // epoch 2
        val (err, text) = call("ui_tap", buildJsonObject { put("ref", 2); put("epoch", 1) })
        assertTrue(err)
        assertContains(text, "STALE_REF")
        assertContains(text, "[epoch] 3")
        assertTrue(bridge.screen!!.actions.isEmpty())
    }

    @Test
    fun refWithoutEpochIsBadArgs() = runBlocking {
        start(testContext())
        call("screen_read")
        val (err, text) = call("ui_tap", buildJsonObject { put("ref", 2) })
        assertTrue(err)
        assertContains(text, "BAD_ARGS")
    }

    @Test
    fun typeIntoFocusedField() = runBlocking {
        val bridge = FakeBridge()
        start(testContext(bridge))
        val (err, _) = call("ui_type", buildJsonObject { put("text", "hello"); put("submit", true); put("observe", false) })
        assertFalse(err)
        assertEquals("type 'hello' ref=null clear=true submit=true", bridge.screen!!.actions.single())
    }

    @Test
    fun appLaunchFuzzy() = runBlocking {
        val bridge = FakeBridge()
        start(testContext(bridge))
        val (err, text) = call("app_launch", buildJsonObject { put("app", "messages"); put("observe", false) })
        assertFalse(err, text)
        assertEquals(listOf("com.google.android.apps.messaging"), bridge.apps.launched)
    }

    @Test
    fun auditRecordsOutcomes() = runBlocking {
        val audit = MemoryAuditSink()
        start(testContext(audit = audit))
        call("device_info")
        call("ui_tap", buildJsonObject { put("ref", 2) })
        val recent = audit.recent()
        assertEquals(listOf("ui_tap" to "BAD_ARGS", "device_info" to "ok"), recent.map { it.tool to it.outcome })
    }

    @Test
    fun waitForTextTimesOut() = runBlocking {
        start(testContext())
        val (err, text) = call("ui_wait", buildJsonObject { put("text", "nope"); put("timeout_ms", 500) })
        assertTrue(err)
        assertContains(text, "TIMEOUT")
        val (ok, _) = call("ui_wait", buildJsonObject { put("text", "send"); put("timeout_ms", 500) })
        assertFalse(ok)
    }
}
