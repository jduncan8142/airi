package dev.airi.core.triggers

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.net.ServerSocket
import java.time.ZoneId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TriggerEngineTest {
    private class Store : TriggerStore {
        override var lastFired = emptyMap<String, Long>()
        override var accessUntilMs = 0L
        val events = mutableListOf<TriggerEvent>()
        override fun log(event: TriggerEvent) { events += event }
    }

    private val task = ClaudeTask("https://api.anthropic.com/v1/claude_code/routines/trig_abc/fire", "sk-ant-oat01-" + "x".repeat(20))
    private val work = Place("w", "Work", 39.123456, -94.654321, cooldownMin = 30)
    private val store = Store()
    private val sent = mutableListOf<String>()
    private var clock = 1_798_900_000_000L
    private var paused = false
    private var result: FireResult = FireResult.Started("https://claude.ai/code/session_1")
    private val engine = TriggerEngine(store, { task }, { paused }, { _, t -> sent += t; result }, { clock }, { ZoneId.of("America/Chicago") })

    private val servers = mutableListOf<EmbeddedServer<*, *>>()

    @AfterTest
    fun stop() = servers.forEach { it.stop(0, 200) }

    @Test
    fun sendsNameEventAndTimeButNoCoordinates() = runBlocking {
        engine.onCrossing(work, Crossing.ARRIVE)
        val text = sent.single()
        assertContains(text, "place: Work\nevent: arrived\ntime: 2027-01-02T")
        assertContains(text, "-06:00")
        for (s in listOf("39.1", "94.6", "-94")) assertFalse(s in text + store.events, s)
        assertContains(store.events.single().outcome, "started")
        assertEquals(clock + TriggerEngine.ACCESS_MS, store.accessUntilMs)
    }

    @Test
    fun ignoresUnwantedDirection() = runBlocking {
        engine.onCrossing(work, Crossing.LEAVE)
        assertTrue(sent.isEmpty() && store.events.isEmpty())
    }

    @Test
    fun cooldownHoldsBackRepeats() = runBlocking {
        engine.onCrossing(work, Crossing.ARRIVE)
        clock += 29 * 60_000
        engine.onCrossing(work, Crossing.ARRIVE)
        assertEquals(1, sent.size)
        assertEquals("skipped: cooldown", store.events.last().outcome)
        clock += 60_000
        engine.onCrossing(work, Crossing.ARRIVE)
        assertEquals(2, sent.size)
    }

    @Test
    fun pausedSendsNothingAndKeepsAccessClosed() = runBlocking {
        paused = true
        engine.onCrossing(work, Crossing.ARRIVE)
        assertIs<FireResult.Failed>(engine.test())
        assertTrue(sent.isEmpty())
        assertEquals(0, store.accessUntilMs)
    }

    @Test
    fun definiteFailureFreesTheCooldownButALostAnswerDoesNot() = runBlocking {
        result = FireResult.Failed("no connection")
        engine.onCrossing(work, Crossing.ARRIVE)
        assertEquals(0, store.accessUntilMs)
        result = FireResult.Failed("no answer", maybeStarted = true)
        engine.onCrossing(work, Crossing.ARRIVE)
        assertEquals(2, sent.size)
        assertTrue(store.accessUntilMs > clock)
        engine.onCrossing(work, Crossing.ARRIVE)
        assertEquals(2, sent.size)
    }

    @Test
    fun taskUrlIsPinnedToAnthropic() {
        val t = "x".repeat(40)
        for (u in listOf(
            "http://api.anthropic.com/v1/claude_code/routines/trig_a/fire",
            "https://api.anthropic.com.evil.example/v1/claude_code/routines/trig_a/fire",
            "https://api.anthropic.com/v1/claude_code/routines/a/../../x/fire",
            "https://evil.example/?https://api.anthropic.com/v1/claude_code/routines/trig_a/fire",
        )) assertFailsWith<IllegalArgumentException>(u) { ClaudeTask(u, t) }
        assertFailsWith<IllegalArgumentException> { ClaudeTask(task.url, "a b".repeat(20)) }
    }

    // -- HTTP client --

    private class Hit(val auth: String?, val version: String?, val body: String)

    private fun client(port: Int, giveUp: Long = 5_000, answer: Long = 5_000) =
        ClaudeTaskClient({ "http://127.0.0.1:$port/fire" }, giveUpAfterMs = giveUp, firstRetryMs = 50, answerTimeoutMs = answer)

    private fun serve(hits: MutableList<Hit>, port: Int = 0, statuses: List<Int>, hangMs: Long = 0): Int {
        val s = embeddedServer(CIO, port = port, host = "127.0.0.1") {
            routing {
                post("/fire") {
                    hits += Hit(call.request.headers["Authorization"], call.request.headers["anthropic-version"], call.receiveText())
                    delay(hangMs)
                    val status = statuses[minOf(hits.size - 1, statuses.lastIndex)]
                    if (status == 302) call.response.header("Location", "/fire")
                    call.respondText(
                        """{"type":"routine_fire","claude_code_session_url":"https://claude.ai/code/session_9"}""",
                        ContentType.Application.Json, HttpStatusCode.fromValue(status),
                    )
                }
            }
        }.start(wait = false)
        servers += s
        return runBlocking { s.engine.resolvedConnectors().single().port }
    }

    @Test
    fun firesWithTokenAndText() = runBlocking {
        val hits = mutableListOf<Hit>()
        val r = client(serve(hits, statuses = listOf(200))).fire(task, "a \"b\"\nc")
        assertEquals(FireResult.Started("https://claude.ai/code/session_9"), r)
        assertEquals("Bearer ${task.token}", hits.single().auth)
        assertEquals("2026-10-21", hits.single().version)
        assertEquals("""{"text":"a \"b\"\nc"}""", hits.single().body)
    }

    @Test
    fun retriesOnlyWhenAsked() = runBlocking {
        val busy = mutableListOf<Hit>()
        assertIs<FireResult.Started>(client(serve(busy, statuses = listOf(503, 429, 200))).fire(task, "x"))
        assertEquals(3, busy.size)
        for (status in listOf(401, 500, 302)) {
            val hits = mutableListOf<Hit>()
            assertIs<FireResult.Failed>(client(serve(hits, statuses = listOf(status))).fire(task, "x"))
            assertEquals(1, hits.size, "status $status")
        }
    }

    @Test
    fun lostAnswerIsNotRetried() = runBlocking {
        val hits = mutableListOf<Hit>()
        val r = client(serve(hits, statuses = listOf(200), hangMs = 2_000), answer = 300).fire(task, "x")
        assertTrue((r as FireResult.Failed).maybeStarted)
        assertEquals(1, hits.size)
    }

    @Test
    fun noConnectionRetriesThenGivesUp() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val r = client(port, giveUp = 400).fire(task, "x")
        assertEquals(FireResult.Failed("no connection"), r)
    }
}
