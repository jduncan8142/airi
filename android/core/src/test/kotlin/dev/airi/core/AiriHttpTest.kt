package dev.airi.core

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.engine.EmbeddedServer
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class AiriHttpTest {
    private val token = "t".repeat(40)
    private lateinit var server: EmbeddedServer<*, *>
    private val client = HttpClient(io.ktor.client.engine.cio.CIO)
    private var port = 0

    private val bridge = object : DeviceBridge {
        override val mode = AiriMode.AGENT
        override suspend fun deviceInfo() = mapOf("battery_pct" to 87, "charging" to false)
    }

    @BeforeTest
    fun start() = runBlocking {
        server = startAiriHttpServer(AiriHttpConfig(token = token, port = 0), bridge)
        port = server.engine.resolvedConnectors().single().port
    }

    @AfterTest
    fun stop() {
        client.close()
        server.stop(100, 500)
    }

    private suspend fun rpc(body: String, auth: String? = "Bearer $token") =
        client.post("http://127.0.0.1:$port/mcp") {
            auth?.let { header(HttpHeaders.Authorization, it) }
            header(HttpHeaders.Accept, "application/json, text/event-stream")
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private val init = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}"""

    @Test
    fun rejectsMissingToken() = runBlocking {
        assertEquals(HttpStatusCode.Unauthorized, rpc(init, auth = null).status)
        assertEquals(HttpStatusCode.Unauthorized, rpc(init, auth = "Bearer wrong").status)
    }

    @Test
    fun initializeWithToken() = runBlocking {
        val res = rpc(init)
        assertEquals(HttpStatusCode.OK, res.status)
        assertContains(res.bodyAsText(), "\"airi\"")
    }

    @Test
    fun deviceInfoTool() = runBlocking {
        val call = """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"device_info","arguments":{}}}"""
        val text = rpc(call).bodyAsText()
        assertContains(text, "battery_pct")
        assertContains(text, "agent")
    }
}
