package dev.airi.core.relay

import dev.airi.core.AiriHttpConfig
import dev.airi.core.startAiriHttpServer
import dev.airi.core.testContext
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TestSigner : DeviceSigner {
    private val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    val publicKey = kp.public
    override val publicKeySpkiB64: String = Base64.getEncoder().encodeToString(kp.public.encoded)
    override fun sign(data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").apply { initSign(kp.private); update(data) }.sign()
}

class TunnelTest {
    private val token = "z".repeat(40)
    private val servers = mutableListOf<EmbeddedServer<*, *>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @AfterTest
    fun cleanup() {
        scope.cancel()
        servers.forEach { it.stop(50, 200) }
        // Servers must be created outside runBlocking: a Ktor server started inside a
        // coroutine keeps that coroutine from completing.
    }

    private fun port(s: EmbeddedServer<*, *>) = runBlocking { s.engine.resolvedConnectors().single().port }

    @Test
    fun parsesEnrollUri() {
        assertEquals("https://r.example" to "ABCDE-FGHIJ", parseEnrollUri("airi://enroll?relay=https%3A%2F%2Fr.example%2F&code=ABCDE-FGHIJ"))
        assertEquals("https://r.example" to "X", parseEnrollUri(" airi://enroll?relay=https://r.example&code=X "))
        assertFailsWith<RelayException> { parseEnrollUri("https://evil.example") }
        assertFailsWith<RelayException> { parseEnrollUri("airi://enroll?relay=ftp://x&code=1") }
    }

    @Test
    fun registersWithRelay() {
        val signer = TestSigner()
        var seen = ""
        val relay = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            routing {
                post("/v1/devices/register") {
                    seen = call.receiveText()
                    call.respondText("""{"device_id":"dev1","mcp_url":"https://r/d/dev1/mcp"}""", status = HttpStatusCode.Created)
                }
            }
        }.start().also { servers += it }
        val url = "airi://enroll?relay=http://127.0.0.1:${port(relay)}&code=C1"
        val reg = runBlocking { registerWithRelay(url, "Pixel", signer) }
        assertEquals("dev1", reg.deviceId)
        assertContains(seen, signer.publicKeySpkiB64)
        assertContains(seen, "\"code\":\"C1\"")
    }

    @Test
    fun proxiesRelayedRequestsToLocalMcpServer() {
        val signer = TestSigner()
        val local = startAiriHttpServer(AiriHttpConfig(token = token, port = 0), testContext()).also { servers += it }
        val frames = Channel<String>(Channel.UNLIMITED)
        val authOk = CompletableDeferred<Boolean>()
        val relay = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(WebSockets)
            routing {
                webSocket("/v1/tunnel") {
                    val nonce = ByteArray(32) { it.toByte() }
                    send(Frame.Text("""{"t":"challenge","nonce":"${Base64.getEncoder().encodeToString(nonce)}"}"""))
                    val auth = Json.parseToJsonElement((incoming.receive() as Frame.Text).readText()).jsonObject
                    val ok = Signature.getInstance("SHA256withECDSA").run {
                        initVerify(signer.publicKey)
                        update(nonce + "dev1".toByteArray())
                        verify(Base64.getDecoder().decode(auth["sig"]!!.jsonPrimitive.content))
                    }
                    authOk.complete(ok && auth["device_id"]!!.jsonPrimitive.content == "dev1")
                    send(Frame.Text("""{"t":"ready"}"""))
                    val call = """{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"device_info","arguments":{}}}"""
                    send(Frame.Text(
                        """{"t":"req","id":1,"method":"POST","path":"/mcp","headers":{"authorization":"Bearer $token",""" +
                            """"content-type":"application/json","accept":"application/json, text/event-stream","host":"evil"},""" +
                            """"body":"${Base64.getEncoder().encodeToString(call.toByteArray())}"}""",
                    ))
                    send(Frame.Text(
                        """{"t":"req","id":2,"method":"POST","path":"/mcp","headers":{"content-type":"application/json"},""" +
                            """"body":"${Base64.getEncoder().encodeToString(call.toByteArray())}"}""",
                    ))
                    for (f in incoming) if (f is Frame.Text) frames.send(f.readText())
                }
            }
        }.start().also { servers += it }

        val states = Channel<TunnelState>(Channel.UNLIMITED)
        val client = TunnelClient(
            RelayRegistration("http://127.0.0.1:${port(relay)}", "dev1", "unused"),
            signer, "http://127.0.0.1:${port(local)}", scope, { states.trySend(it) },
        )
        client.start()
        assertTrue(runBlocking { withTimeout(10_000) { authOk.await() } })

        // Collect until both exchanges end.
        val byId = mutableMapOf<Int, MutableList<kotlinx.serialization.json.JsonObject>>()
        runBlocking { withTimeout(10_000) {
            var ended = 0
            while (ended < 2) {
                val f = Json.parseToJsonElement(frames.receive()).jsonObject
                val id = f["id"]!!.jsonPrimitive.content.toInt()
                byId.getOrPut(id) { mutableListOf() } += f
                if (f["t"]!!.jsonPrimitive.content in setOf("end", "error")) ended++
            }
        } }
        fun bodyOf(id: Int) = byId[id]!!.filter { it["t"]!!.jsonPrimitive.content == "data" }
            .joinToString("") { String(Base64.getDecoder().decode(it["body"]!!.jsonPrimitive.content)) }
        val res1 = byId[1]!!.first()
        assertEquals("200", res1["status"]!!.jsonPrimitive.content)
        assertContains(bodyOf(1), "battery_pct")
        // No token: the phone's own auth rejects relayed traffic too.
        assertEquals("401", byId[2]!!.first()["status"]!!.jsonPrimitive.content)
        client.close()
    }

    @Test
    fun reportsUnauthorizedWhenRelayRejectsDevice() {
        val relay = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(WebSockets)
            routing {
                webSocket("/v1/tunnel") {
                    send(Frame.Text("""{"t":"challenge","nonce":"AAAA"}"""))
                    incoming.receive()
                    close(CloseReason(4003, "auth failed"))
                }
            }
        }.start().also { servers += it }
        val states = Channel<TunnelState>(Channel.UNLIMITED)
        val client = TunnelClient(
            RelayRegistration("http://127.0.0.1:${port(relay)}", "dev1", "unused"),
            TestSigner(), "http://127.0.0.1:1", scope, { states.trySend(it) },
        )
        client.start()
        runBlocking { withTimeout(10_000) { while (states.receive() != TunnelState.Unauthorized) Unit } }
        client.close()
    }
}
