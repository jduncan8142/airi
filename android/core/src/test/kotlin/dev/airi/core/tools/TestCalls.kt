package dev.airi.core.tools

import dev.airi.core.AiriHttpConfig
import dev.airi.core.startAiriHttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Calls one tool over real HTTP against a throwaway server. Returns (isError, joined text). */
suspend fun createTestServerCall(ctx: ToolContext, name: String, args: JsonObject): Pair<Boolean, String> {
    val token = "x".repeat(40)
    val server = startAiriHttpServer(AiriHttpConfig(token = token, port = 0), ctx)
    val client = HttpClient(CIO)
    try {
        val port = server.engine.resolvedConnectors().single().port
        val body = buildJsonObject {
            put("jsonrpc", "2.0"); put("id", 1); put("method", "tools/call")
            put("params", buildJsonObject { put("name", name); put("arguments", args) })
        }
        val res = client.post("http://127.0.0.1:$port/mcp") {
            header(HttpHeaders.Authorization, "Bearer $token")
            header(HttpHeaders.Accept, "application/json, text/event-stream")
            contentType(ContentType.Application.Json)
            setBody(body.toString())
        }.bodyAsText()
        val result = Json.parseToJsonElement(res).jsonObject["result"]?.jsonObject ?: error("no result: $res")
        val isError = result["isError"]?.jsonPrimitive?.content == "true"
        val text = result["content"]!!.jsonArray.joinToString("\n") {
            it.jsonObject["text"]?.jsonPrimitive?.content ?: "<${it.jsonObject["type"]!!.jsonPrimitive.content}>"
        }
        return isError to text
    } finally {
        client.close()
        server.stop(50, 200)
    }
}
