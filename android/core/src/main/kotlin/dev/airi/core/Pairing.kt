package dev.airi.core

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What an MCP client needs to connect. Rendered as a QR code and as copyable snippets. */
data class PairingInfo(val url: String, val token: String, val deviceName: String) {

    /** QR payload. Versioned so the step 4 relay pairing can extend it. */
    fun qrPayload(): String = buildJsonObject {
        put("airi", 1)
        put("name", deviceName)
        put("url", url)
        put("token", token)
    }.toString()

    /** `claude mcp add` command for Claude Code. */
    fun claudeCodeCommand(serverName: String = "airi"): String =
        "claude mcp add --transport http $serverName $url --header \"Authorization: Bearer $token\""

    /** Generic `mcpServers` JSON entry (Claude Desktop, Cursor and similar clients). */
    fun mcpJson(serverName: String = "airi"): String = buildJsonObject {
        putJsonObject("mcpServers") {
            putJsonObject(serverName) {
                put("type", "http")
                put("url", url)
                putJsonObject("headers") { put("Authorization", "Bearer $token") }
            }
        }
    }.toString()
}
