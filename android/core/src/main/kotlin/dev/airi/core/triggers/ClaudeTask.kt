package dev.airi.core.triggers

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.nio.channels.UnresolvedAddressException

/** The "fire" URL and token of one Claude scheduled task. The token can only start that task. */
class ClaudeTask(url: String, token: String) {
    val url = url.trim()
    val token = token.trim()

    init {
        // Pinned to Anthropic's endpoint, so a mistyped or malicious URL never receives the token.
        require(URL.matches(this.url)) { "Expected https://api.anthropic.com/v1/claude_code/routines/trig_…/fire" }
        require(this.token.length in 20..500 && this.token.none { it.isWhitespace() || it.isISOControl() }) { "That doesn't look like a token" }
    }

    private companion object {
        val URL = Regex("https://api\\.anthropic\\.com/v1/claude_code/routines/[A-Za-z0-9_-]+/fire")
    }
}

sealed interface FireResult {
    data class Started(val sessionUrl: String?) : FireResult

    /** [maybeStarted]: the request was sent but no answer came back. */
    data class Failed(val reason: String, val maybeStarted: Boolean = false) : FireResult
}

/**
 * Starts a run. The endpoint has no idempotency key, so this retries only when no run can have
 * started (no connection) or the service asked for a retry. A lost answer is never retried.
 */
class ClaudeTaskClient(
    private val endpoint: (ClaudeTask) -> String = { it.url },
    private val giveUpAfterMs: Long = 600_000,
    private val firstRetryMs: Long = 5_000,
    private val answerTimeoutMs: Long = 60_000,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun fire(task: ClaudeTask, text: String): FireResult = HttpClient(CIO) {
        followRedirects = false
        install(HttpTimeout) { connectTimeoutMillis = 15_000; requestTimeoutMillis = answerTimeoutMs }
    }.use { client ->
        val deadline = now() + giveUpAfterMs
        var wait = firstRetryMs
        while (true) {
            var retryIn = wait
            val reason = try {
                val res = client.post(endpoint(task)) {
                    header(HttpHeaders.Authorization, "Bearer ${task.token}")
                    header("anthropic-version", "2026-10-21")
                    contentType(ContentType.Application.Json)
                    setBody(buildJsonObject { put("text", text) }.toString())
                }
                val status = res.status.value
                if (status == 200) {
                    val body = runCatching { Json.parseToJsonElement(res.bodyAsText()).jsonObject }.getOrNull()
                    return@use FireResult.Started(body?.get("claude_code_session_url")?.jsonPrimitive?.contentOrNull)
                }
                if (status != 429 && status != 503) return@use FireResult.Failed(explain(status))
                res.headers[HttpHeaders.RetryAfter]?.toLongOrNull()?.let { retryIn = maxOf(wait, it * 1000) }
                explain(status)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!neverConnected(e)) return@use FireResult.Failed("no answer from Claude", maybeStarted = true)
                "no connection"
            }
            if (now() + retryIn > deadline) return@use FireResult.Failed(reason)
            delay(retryIn)
            wait = (wait * 2).coerceAtMost(60_000)
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    private fun explain(status: Int) = when (status) {
        400 -> "Claude refused the request (is the task paused?)"
        401 -> "Claude rejected the token"
        403 -> "this account can't use task triggers"
        404 -> "the task no longer exists"
        429 -> "hourly limit reached"
        503 -> "Claude is overloaded"
        else -> "HTTP $status"
    }

    private fun neverConnected(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(5).any {
        it is ConnectException || it is ConnectTimeoutException || it is UnknownHostException ||
            it is UnresolvedAddressException || it is NoRouteToHostException
    }
}
