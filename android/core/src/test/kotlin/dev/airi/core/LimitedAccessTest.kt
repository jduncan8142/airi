package dev.airi.core

import dev.airi.core.policy.MemoryAuditSink
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.server.engine.EmbeddedServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LimitedAccessTest {
    private val full = "f".repeat(40)
    private val small = "s".repeat(40)
    private val client = HttpClient(CIO)
    private val audit = MemoryAuditSink()
    private var access: LimitedAccess? = LimitedAccess(small, setOf("device_info", "ui_tap"), active = true)
    private var others = emptyList<LimitedAccess>()
    private lateinit var server: EmbeddedServer<*, *>
    private var port = 0

    private fun start() {
        server = startAiriHttpServer(AiriHttpConfig(token = full, port = 0, limited = { listOfNotNull(access) + others }), testContext(audit = audit))
        port = runBlocking { server.engine.resolvedConnectors().single().port }
    }

    @AfterTest
    fun stop() {
        client.close()
        server.stop(0, 200)
    }

    private suspend fun rpc(token: String, method: String, params: String = "{}"): HttpResponse =
        client.post("http://127.0.0.1:$port/mcp") {
            header("Authorization", "Bearer $token")
            header("Accept", "application/json, text/event-stream")
            contentType(ContentType.Application.Json)
            setBody("""{"jsonrpc":"2.0","id":1,"method":"$method","params":$params}""")
        }

    private suspend fun tools(token: String) = Json.parseToJsonElement(rpc(token, "tools/list").bodyAsText())
        .jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet()

    @Test
    fun limitedTokenSeesOnlyItsTools() = runBlocking {
        start()
        assertEquals(setOf("device_info", "ui_tap"), tools(small))
        assertTrue("sms_send" in tools(full))
    }

    @Test
    fun eachLimitedTokenHasItsOwnToolsAndName() = runBlocking {
        val planner = "p".repeat(40)
        others = listOf(LimitedAccess(planner, setOf("trips_list", "trips_set"), active = true, caller = "planner"))
        start()
        assertEquals(setOf("trips_list", "trips_set"), tools(planner))
        assertEquals(setOf("device_info", "ui_tap"), tools(small))
        rpc(planner, "tools/call", """{"name":"trips_list","arguments":{}}""")
        assertEquals(listOf("planner"), audit.recent().map { it.caller })
    }

    @Test
    fun limitedTokenCannotCallOtherTools() = runBlocking {
        start()
        val body = rpc(small, "tools/call", """{"name":"sms_threads","arguments":{}}""").bodyAsText()
        assertTrue("\"error\"" in body || "\"isError\":true" in body, body)
        assertTrue(audit.recent().isEmpty()) // never reached the tool
        rpc(small, "tools/call", """{"name":"device_info","arguments":{}}""")
        rpc(full, "tools/call", """{"name":"device_info","arguments":{}}""")
        assertEquals(listOf("agent", "trigger"), audit.recent().map { it.caller })
    }

    @Test
    fun closedWindowIs403AndRevokedIs401() = runBlocking {
        start()
        access = LimitedAccess(small, setOf("device_info"), active = false)
        val res = rpc(small, "tools/list")
        assertEquals(403, res.status.value)
        assertFalse("device_info" in res.bodyAsText())
        access = null
        assertEquals(401, rpc(small, "tools/list").status.value)
        assertEquals(200, rpc(full, "tools/list").status.value)
    }

    @Test
    fun shortLimitedTokenIsNeverAccepted() = runBlocking {
        start()
        access = LimitedAccess("", setOf("device_info"), active = true)
        assertEquals(401, rpc("", "tools/list").status.value)
    }
}
