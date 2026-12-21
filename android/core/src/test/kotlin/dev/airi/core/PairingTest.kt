package dev.airi.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class PairingTest {
    private val p = PairingInfo("http://127.0.0.1:8765/mcp", "abc", "Pixel 9")

    @Test
    fun qrPayloadIsVersionedJson() {
        val o = Json.parseToJsonElement(p.qrPayload()).jsonObject
        assertEquals(1, o["airi"]!!.jsonPrimitive.int)
        assertEquals("abc", o["token"]!!.jsonPrimitive.content)
    }

    @Test
    fun snippets() {
        assertEquals(
            "claude mcp add --transport http airi http://127.0.0.1:8765/mcp --header \"Authorization: Bearer abc\"",
            p.claudeCodeCommand(),
        )
        val o = Json.parseToJsonElement(p.mcpJson()).jsonObject["mcpServers"]!!.jsonObject["airi"]!!.jsonObject
        assertEquals("Bearer abc", o["headers"]!!.jsonObject["Authorization"]!!.jsonPrimitive.content)
    }
}
