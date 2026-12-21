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
)

/** Ktor module: `/healthz` (open) and `/mcp` (bearer-protected, stateless Streamable HTTP). */
fun Application.airiModule(config: AiriHttpConfig, ctx: ToolContext) {
    require(config.token.length >= 32) { "token must be at least 32 chars" }
    val expected = "Bearer ${config.token}".toByteArray()

    install(
        createApplicationPlugin("AiriBearerAuth") {
            onCall { call ->
                if (!call.request.path().startsWith("/mcp")) return@onCall
                val got = call.request.headers[HttpHeaders.Authorization]?.toByteArray() ?: ByteArray(0)
                if (!MessageDigest.isEqual(got, expected)) {
                    call.response.headers.append(HttpHeaders.WWWAuthenticate, "Bearer realm=\"airi\"")
                    call.respondText("unauthorized", status = HttpStatusCode.Unauthorized)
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
        createAiriMcpServer(ctx)
    }
}

fun startAiriHttpServer(config: AiriHttpConfig, ctx: ToolContext): EmbeddedServer<*, *> =
    embeddedServer(CIO, host = config.host, port = config.port) {
        airiModule(config, ctx)
    }.start(wait = false)
