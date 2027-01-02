package dev.airi.core.tools

import dev.airi.core.AiriToolException
import dev.airi.core.DeviceBridge
import dev.airi.core.policy.AuditEntry
import dev.airi.core.policy.AuditSink
import dev.airi.core.policy.PolicyEngine
import dev.airi.core.policy.ToolRisk
import dev.airi.core.screen.ScreenSnapshot
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.security.MessageDigest

/** Remembers the latest snapshot so refs can be validated across stateless requests. */
class ScreenSession {
    @Volatile
    var latest: ScreenSnapshot? = null

    /** Geometry of the last screenshot, for ui_* calls with space="screenshot". */
    @Volatile
    var lastShot: ShotGeometry? = null
}

data class ShotGeometry(val width: Int, val height: Int, val screenWidth: Int, val screenHeight: Int) {
    fun toScreen(x: Int, y: Int): Pair<Int, Int> =
        Math.round(x * screenWidth.toDouble() / width).toInt() to Math.round(y * screenHeight.toDouble() / height).toInt()
}

/** Everything a tool needs. One instance lives for the app's lifetime. */
class ToolContext(
    val bridge: DeviceBridge,
    val policy: PolicyEngine,
    val audit: AuditSink,
    val session: ScreenSession = ScreenSession(),
    val now: () -> Long = System::currentTimeMillis,
    /** Delay after an action before observing, so the UI can settle. */
    val settleMs: Long = 350,
    /** When set, only these tools exist for the caller. Policy still applies on top. */
    val onlyTools: Set<String>? = null,
    /** When set, sms_send and contact_recent work only for these numbers. */
    val onlyPeople: Set<String>? = null,
    /** Recorded in the audit log. */
    val caller: String = "agent",
) {
    /** Same device and policy, but limited to [tools] and [people]. */
    fun limitedTo(tools: Set<String>, people: Set<String>, caller: String) =
        ToolContext(bridge, policy, audit, session, now, settleMs, tools, people, caller)
}

/** Typed accessors over tool arguments. Missing or mistyped values become BAD_ARGS. */
class Args(val raw: JsonObject) {
    private fun prim(name: String) = raw[name] as? JsonPrimitive

    fun string(name: String): String? = prim(name)?.takeIf { it.isString }?.content
    fun int(name: String): Int? = prim(name)?.intOrNull
    fun long(name: String): Long? = prim(name)?.longOrNull
    fun bool(name: String): Boolean? = prim(name)?.booleanOrNull

    fun requireString(name: String) = string(name) ?: badArgs("'$name' (string) is required")
    fun requireInt(name: String) = int(name) ?: badArgs("'$name' (integer) is required")

    companion object {
        fun badArgs(msg: String): Nothing = throw AiriToolException("BAD_ARGS", msg)
    }
}

/** Small DSL for JSON-schema properties. */
class SchemaBuilder {
    internal val props = mutableListOf<Pair<String, JsonObjectBuilder.() -> Unit>>()
    internal val required = mutableListOf<String>()

    private fun prop(name: String, type: String, desc: String, req: Boolean, extra: JsonObjectBuilder.() -> Unit = {}) {
        props += name to {
            put("type", type)
            put("description", desc)
            extra()
        }
        if (req) required += name
    }

    fun string(name: String, desc: String, req: Boolean = false) = prop(name, "string", desc, req)
    fun integer(name: String, desc: String, req: Boolean = false) = prop(name, "integer", desc, req)
    fun boolean(name: String, desc: String, req: Boolean = false) = prop(name, "boolean", desc, req)
    fun enum(name: String, desc: String, values: List<String>, req: Boolean = false) =
        prop(name, "string", desc, req) { putJsonArray("enum") { values.forEach { add(JsonPrimitive(it)) } } }

    /** An array of objects. */
    fun objects(name: String, desc: String, req: Boolean = false, item: SchemaBuilder.() -> Unit) {
        val b = SchemaBuilder().apply(item)
        prop(name, "array", desc, req) {
            putJsonObject("items") {
                put("type", "object")
                putJsonObject("properties") { b.props.forEach { (n, p) -> putJsonObject(n) { p() } } }
                putJsonArray("required") { b.required.forEach { add(JsonPrimitive(it)) } }
            }
        }
    }

    fun build() = ToolSchema(
        properties = buildJsonObject { props.forEach { (n, b) -> putJsonObject(n) { b() } } },
        required = required.toList(),
    )
}

fun schema(block: SchemaBuilder.() -> Unit) = SchemaBuilder().apply(block).build()

fun text(s: String) = CallToolResult(content = listOf(TextContent(s)))

fun errorResult(code: String, message: String, extra: String? = null) = CallToolResult(
    content = listOfNotNull(TextContent("$code: $message"), extra?.let { TextContent(it) }),
    isError = true,
)

private fun hashArgs(args: JsonObject): String {
    val d = MessageDigest.getInstance("SHA-256").digest(args.toString().toByteArray())
    return d.take(6).joinToString("") { "%02x".format(it) }
}

/**
 * Registers a tool with policy gating, audit logging and uniform error mapping.
 * Tools the policy denies are not registered, so they never appear in tools/list.
 */
fun Server.airiTool(
    ctx: ToolContext,
    name: String,
    title: String,
    description: String,
    risk: ToolRisk,
    input: ToolSchema = ToolSchema(),
    summary: (Args) -> String = { name },
    handler: suspend (Args) -> CallToolResult,
) {
    require(ToolCatalog.risk(name) == risk) { "Tool '$name' must be in ToolCatalog with risk $risk" }
    if (ctx.onlyTools?.contains(name) == false) return
    if (!ctx.policy.isVisible(name, risk)) return
    addTool(
        name = name,
        title = title,
        description = description,
        inputSchema = input,
        toolAnnotations = ToolAnnotations(
            title = title,
            readOnlyHint = risk == ToolRisk.READ,
            destructiveHint = risk == ToolRisk.MODIFY || risk == ToolRisk.SENSITIVE || risk == ToolRisk.CRITICAL,
            openWorldHint = false,
        ),
    ) { request ->
        val raw = request.arguments ?: JsonObject(emptyMap())
        val args = Args(raw)
        val start = ctx.now()
        var outcome = "ok"
        try {
            ctx.policy.gate(name, risk, summary(args))
            handler(args).also { if (it.isError == true) outcome = "ERROR" }
        } catch (e: CancellationException) {
            outcome = "CANCELLED"
            throw e
        } catch (e: AiriToolException) {
            outcome = e.code
            errorResult(e.code, e.message ?: e.code, e.extra)
        } catch (e: Exception) {
            outcome = "ERROR"
            errorResult("ERROR", e.message ?: e::class.simpleName ?: "error")
        } finally {
            ctx.audit.record(AuditEntry(start, name, hashArgs(raw), outcome, ctx.now() - start, ctx.caller))
        }
    }
}

private val AiriToolException.extra: String? get() = (this as? StaleRefException)?.observation

/** STALE_REF carries a fresh observation so the agent can retry without another round trip. */
class StaleRefException(message: String, val observation: String?) : AiriToolException("STALE_REF", message)
