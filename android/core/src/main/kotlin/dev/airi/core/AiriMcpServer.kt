package dev.airi.core

import dev.airi.core.policy.ToolRisk
import dev.airi.core.tools.ToolContext
import dev.airi.core.tools.airiTool
import dev.airi.core.tools.registerAppTools
import dev.airi.core.tools.registerDataTools
import dev.airi.core.tools.registerScreenTools
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

const val AIRI_VERSION = "0.3.0"

/**
 * Builds the MCP [Server] with every tool currently available. The HTTP layer is stateless and
 * calls this per request, so tool visibility tracks permissions and policy live.
 */
fun createAiriMcpServer(ctx: ToolContext): Server {
    val server = Server(
        Implementation(name = "airi", version = AIRI_VERSION),
        ServerOptions(
            capabilities = ServerCapabilities(
                tools = ServerCapabilities.Tools(listChanged = true),
            ),
        ),
    )

    server.airiTool(
        ctx, "device_info", "Device info",
        "Battery, network, screen state, foreground app, airi mode and granted capabilities. " +
            "Call this first to learn what the device can do.",
        ToolRisk.READ,
    ) {
        val info = ctx.bridge.deviceInfo() + mapOf(
            "mode" to ctx.bridge.mode.name.lowercase(),
            "screen_tools" to (ctx.bridge.screen != null),
            "notifications" to (ctx.bridge.notifications != null),
            "sms" to (ctx.bridge.sms != null),
            "contacts" to (ctx.bridge.contacts != null),
            "phone" to (ctx.bridge.phone != null),
            "location" to (ctx.bridge.location != null),
            "files" to (ctx.bridge.files?.rootLabel),
            "trips" to (ctx.bridge.trips != null),
            "in_call" to ctx.bridge.inCall,
            "owner_active" to ctx.policy.ownerActive(),
            "airi_version" to AIRI_VERSION,
        )
        val json = info.toJsonObject()
        CallToolResult(content = listOf(TextContent(json.toString())), structuredContent = json)
    }

    server.registerScreenTools(ctx)
    server.registerAppTools(ctx)
    server.registerDataTools(ctx)
    return server
}

internal fun Map<String, Any?>.toJsonObject(): JsonObject = buildJsonObject {
    for ((k, v) in this@toJsonObject) {
        put(
            k,
            when (v) {
                null -> JsonNull
                is Number -> JsonPrimitive(v)
                is Boolean -> JsonPrimitive(v)
                else -> JsonPrimitive(v.toString())
            },
        )
    }
}
