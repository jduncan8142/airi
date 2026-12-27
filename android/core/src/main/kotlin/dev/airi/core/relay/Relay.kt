package dev.airi.core.relay

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.utils.io.readAvailable
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

/** Device identity key. Android keeps it in the Keystore (EC P-256, SHA256withECDSA, DER signatures). */
interface DeviceSigner {
    /** Base64 X.509 SubjectPublicKeyInfo (DER). */
    val publicKeySpkiB64: String
    fun sign(data: ByteArray): ByteArray
}

data class RelayRegistration(val relayUrl: String, val deviceId: String, val mcpUrl: String)

class RelayException(val code: String, message: String) : Exception(message)

/** Parses `airi://enroll?relay=https://host&code=ABCDE-FGHIJ`. */
fun parseEnrollUri(uri: String): Pair<String, String> {
    val u = runCatching { URI(uri.trim()) }.getOrNull()
    if (u == null || u.scheme != "airi" || u.host != "enroll") {
        throw RelayException("BAD_URI", "Expected airi://enroll?relay=…&code=…")
    }
    val q = u.rawQuery.orEmpty().split('&').mapNotNull {
        val kv = it.split('=', limit = 2)
        if (kv.size == 2) kv[0] to URLDecoder.decode(kv[1], "UTF-8") else null
    }.toMap()
    val relay = q["relay"]?.trimEnd('/') ?: throw RelayException("BAD_URI", "Missing relay")
    val code = q["code"] ?: throw RelayException("BAD_URI", "Missing code")
    if (!relay.startsWith("https://") && !relay.startsWith("http://")) throw RelayException("BAD_URI", "relay must be http(s)")
    return relay to code
}

suspend fun registerWithRelay(enrollUri: String, deviceName: String, signer: DeviceSigner): RelayRegistration =
    HttpClient(CIO).use { registerWithRelay(enrollUri, deviceName, signer, it) }

suspend fun registerWithRelay(enrollUri: String, deviceName: String, signer: DeviceSigner, client: HttpClient): RelayRegistration {
    val (relay, code) = parseEnrollUri(enrollUri)
    val body = buildJsonObject {
        put("code", code)
        put("name", deviceName)
        put("public_key", signer.publicKeySpkiB64)
    }
    val res = client.post("$relay/v1/devices/register") {
        contentType(ContentType.Application.Json)
        setBody(body.toString())
    }
    val json = runCatching { Json.parseToJsonElement(res.bodyAsText()).jsonObject }.getOrNull()
    if (res.status.value != 201 || json == null) {
        val msg = json?.get("message")?.jsonPrimitive?.contentOrNull ?: "HTTP ${res.status.value}"
        throw RelayException(json?.get("error")?.jsonPrimitive?.contentOrNull ?: "REGISTER_FAILED", msg)
    }
    return RelayRegistration(relay, json["device_id"]!!.jsonPrimitive.content, json["mcp_url"]!!.jsonPrimitive.content)
}

sealed interface TunnelState {
    data object Stopped : TunnelState
    data object Connecting : TunnelState
    data object Online : TunnelState
    data class Offline(val reason: String, val retryInSec: Long) : TunnelState
    data object Unauthorized : TunnelState
}

private val HOP_BY_HOP = setOf(
    "connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "te", "trailer",
    "transfer-encoding", "upgrade", "host", "content-length",
)

/**
 * Keeps an authenticated tunnel to the relay and proxies each request to the local MCP
 * server, so the phone's own auth and policy apply to relayed traffic unchanged.
 */
class TunnelClient(
    private val reg: RelayRegistration,
    private val signer: DeviceSigner,
    private val localBase: String,
    private val scope: CoroutineScope,
    private val onState: (TunnelState) -> Unit = {},
    private val minBackoffMs: Long = 1_000,
    private val maxBackoffMs: Long = 60_000,
) {
    private var job: Job? = null
    private val client = HttpClient(CIO) {
        install(WebSockets) { pingIntervalMillis = 30_000 }
        install(HttpTimeout) { requestTimeoutMillis = 180_000 }
    }

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch { runLoop() }
    }

    fun stop() {
        job?.cancel()
        job = null
        onState(TunnelState.Stopped)
    }

    private suspend fun runLoop() {
        var backoff = minBackoffMs
        while (scope.isActive) {
            onState(TunnelState.Connecting)
            val result = runCatching { session() }
            val err = result.exceptionOrNull()
            if (err is CancellationException) throw err
            if (err is RelayException && err.code == "UNAUTHORIZED") {
                onState(TunnelState.Unauthorized)
                backoff = maxBackoffMs * 5 // device revoked or key lost; retry rarely
            } else if (result.getOrNull() == true) {
                backoff = minBackoffMs // was online; reconnect quickly
            }
            onState(TunnelState.Offline(err?.message ?: "disconnected", backoff / 1000))
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(maxBackoffMs)
        }
    }

    /** Returns true if the tunnel reached the ready state before ending. */
    private suspend fun session(): Boolean {
        var wasReady = false
        val wsUrl = reg.relayUrl.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/v1/tunnel"
        client.webSocket(wsUrl) {
            val challenge = receiveJson()
            if (challenge["t"]?.jsonPrimitive?.contentOrNull != "challenge") throw RelayException("PROTOCOL", "no challenge")
            val nonce = Base64.getDecoder().decode(challenge["nonce"]!!.jsonPrimitive.content)
            val sig = signer.sign(nonce + reg.deviceId.toByteArray())
            sendJson(buildJsonObject {
                put("t", "auth"); put("device_id", reg.deviceId); put("sig", Base64.getEncoder().encodeToString(sig))
            })
            val ready = runCatching { receiveJson() }.getOrNull()
            if (ready?.get("t")?.jsonPrimitive?.contentOrNull != "ready") {
                val reason = closeReason.await()
                if (reason?.code == 4003.toShort()) throw RelayException("UNAUTHORIZED", "relay rejected this device")
                throw RelayException("PROTOCOL", "not ready: ${reason?.message}")
            }
            wasReady = true
            onState(TunnelState.Online)
            val sendLock = Mutex()
            val inflight = ConcurrentHashMap<Int, Job>()
            suspend fun send(o: JsonObject) = sendLock.withLock { sendJson(o) }

            for (frame in incoming) {
                if (frame !is Frame.Text) continue
                val f = Json.parseToJsonElement(frame.readText()).jsonObject
                val id = f["id"]?.jsonPrimitive?.intOrNull ?: continue
                when (f["t"]?.jsonPrimitive?.contentOrNull) {
                    "req" -> inflight[id] = launch {
                        try {
                            proxy(id, f, ::send)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            runCatching {
                                send(buildJsonObject { put("t", "error"); put("id", id); put("message", e.message ?: "proxy error") })
                            }
                        } finally {
                            inflight.remove(id)
                        }
                    }
                    "cancel" -> inflight.remove(id)?.cancel()
                }
            }
            inflight.values.forEach { it.cancel() }
        }
        return wasReady
    }

    private suspend fun proxy(id: Int, req: JsonObject, send: suspend (JsonObject) -> Unit) {
        val method = HttpMethod.parse(req["method"]?.jsonPrimitive?.content ?: "POST")
        val path = req["path"]?.jsonPrimitive?.content ?: "/mcp"
        require(path == "/mcp") { "path not allowed" } // only the MCP endpoint is exposed
        val headers = req["headers"]?.jsonObject.orEmpty()
        val body = Base64.getDecoder().decode(req["body"]?.jsonPrimitive?.content.orEmpty())
        client.prepareRequest("$localBase$path") {
            this.method = method
            for ((k, v) in headers) {
                if (k.lowercase() !in HOP_BY_HOP) header(k, (v as? JsonPrimitive)?.content)
            }
            if (body.isNotEmpty()) setBody(body)
        }.execute { res ->
            send(buildJsonObject {
                put("t", "res"); put("id", id); put("status", res.status.value)
                putJsonObject("headers") {
                    res.headers.entries().forEach { (k, v) -> if (k.lowercase() !in HOP_BY_HOP) put(k.lowercase(), v.joinToString(", ")) }
                }
            })
            val ch = res.bodyAsChannel()
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = ch.readAvailable(buf)
                if (n < 0) break
                if (n == 0) { if (ch.isClosedForRead) break else continue }
                send(buildJsonObject { put("t", "data"); put("id", id); put("body", Base64.getEncoder().encodeToString(buf.copyOf(n))) })
            }
            send(buildJsonObject { put("t", "end"); put("id", id) })
        }
    }

    private suspend fun DefaultWebSocketSession.receiveJson(): JsonObject {
        val f = incoming.receive() as? Frame.Text ?: throw RelayException("PROTOCOL", "expected text frame")
        return Json.parseToJsonElement(f.readText()).jsonObject
    }

    private suspend fun DefaultWebSocketSession.sendJson(o: JsonObject) = send(Frame.Text(o.toString()))

    fun close() {
        stop()
        client.close()
    }
}

