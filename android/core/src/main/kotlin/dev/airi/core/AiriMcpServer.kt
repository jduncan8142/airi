package dev.airi.core

import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

const val AIRI_VERSION = "0.1.0"

/** Builds the MCP [Server] with every tool the bridge currently supports. */
fun createAiriMcpServer(bridge: DeviceBridge): Server {
    val server = Server(
        Implementation(name = "airi", version = AIRI_VERSION),
        ServerOptions(
            capabilities = ServerCapabilities(
                tools = ServerCapabilities.Tools(listChanged = true),
            ),
        ),
    )

    server.addTool(
        name = "device_info",
        title = "Device info",
        description = "Battery, network, screen state, foreground app, airi mode and granted " +
            "capabilities. Call this first to learn what the device can do.",
        toolAnnotations = ToolAnnotations(readOnlyHint = true, openWorldHint = false),
    ) {
        val info = bridge.deviceInfo() + ("mode" to bridge.mode.name.lowercase())
        val json = info.toJsonObject()
        CallToolResult(
            content = listOf(TextContent(json.toString())),
            structuredContent = json,
        )
    }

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
