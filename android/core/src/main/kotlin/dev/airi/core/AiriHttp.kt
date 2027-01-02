package dev.airi.core

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.path
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.util.AttributeKey
import io.modelcontextprotocol.kotlin.sdk.server.mcpStatelessStreamableHttp
import dev.airi.core.tools.ToolContext
import java.security.MessageDigest

data class AiriHttpConfig(
    /** Bearer token every MCP request must present. */
    val token: String,
    /** "127.0.0.1" by default; "0.0.0.0" only when LAN mode is enabled. */
    val host: String = "127.0.0.1",
    val port: Int = 8765,
    /** Extra Host header values allowed past DNS-rebinding protection (e.g. LAN IP). */
    val extraAllowedHosts: List<String> = emptyList(),
    /** Limited tokens, for triggered runs and trip planning. Read on every request, so changes apply at once. */
    val limited: () -> List<LimitedAccess> = { emptyList() },
)

/** A token that only opens [LimitedAccess.tools], and only while [LimitedAccess.active]. */
class LimitedAccess(
    val token: String,
    val tools: Set<String>,
    val active: Boolean,
    /** Phone numbers it may text or look up with contact_recent. */
    val people: Set<String> = emptySet(),
    /** Shown in the audit log. */
    val caller: String = "trigger",
)

private val LimitedKey = AttributeKey<LimitedAccess>("AiriLimitedAccess")

/** Ktor module: `/healthz` (open) and `/mcp` (bearer-protected, stateless Streamable HTTP). */
fun Application.airiModule(config: AiriHttpConfig, ctx: ToolContext) {
    require(config.token.length >= 32) { "token must be at least 32 chars" }
    val expected = "Bearer ${config.token}".toByteArray()

    install(
        createApplicationPlugin("AiriBearerAuth") {
            onCall { call ->
                if (!call.request.path().startsWith("/mcp")) return@onCall
                val got = call.request.headers[HttpHeaders.Authorization]?.toByteArray() ?: ByteArray(0)
                if (MessageDigest.isEqual(got, expected)) return@onCall
                val limited = config.limited().firstOrNull {
                    it.token.length >= 32 && MessageDigest.isEqual(got, "Bearer ${it.token}".toByteArray())
                }
                if (limited == null) {
                    call.response.headers.append(HttpHeaders.WWWAuthenticate, "Bearer realm=\"airi\"")
                    call.respondText("unauthorized", status = HttpStatusCode.Unauthorized)
                } else if (!limited.active) {
                    // 403, not 401: the token is genuine, so it must not count as a brute-force attempt.
                    call.respondText("this token only works shortly after a trigger fires", status = HttpStatusCode.Forbidden)
                } else {
                    call.attributes.put(LimitedKey, limited)
                }
            }
        },
    )

    routing {
        get("/healthz") { call.respondText("ok") }
    }

    mcpStatelessStreamableHttp(
        path = "/mcp",
        allowedHosts = listOf("localhost", "127.0.0.1", "[::1]") + config.extraAllowedHosts,
        // Browsers send Origin; MCP clients usually don't. Only allow local origins.
        allowedOrigins = listOf("http://localhost", "http://127.0.0.1", "http://[::1]"),
    ) {
        val limited = call.attributes.getOrNull(LimitedKey)
        createAiriMcpServer(if (limited == null) ctx else ctx.limitedTo(limited.tools, limited.people, limited.caller))
    }
}

fun startAiriHttpServer(config: AiriHttpConfig, ctx: ToolContext): EmbeddedServer<*, *> =
    embeddedServer(CIO, host = config.host, port = config.port) {
        airiModule(config, ctx)
    }.start(wait = false)
