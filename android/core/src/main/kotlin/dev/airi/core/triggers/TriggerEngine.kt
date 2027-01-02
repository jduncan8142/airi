package dev.airi.core.triggers

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** One line in the trigger log. Holds the place's name, never its position. */
data class TriggerEvent(val timeMs: Long, val place: String, val what: String, val outcome: String)

/** Persistence, implemented by the app. */
interface TriggerStore {
    /** Last time each "placeId/CROSSING" started a run. */
    var lastFired: Map<String, Long>

    /** The limited token works until this time. */
    var accessUntilMs: Long

    fun log(event: TriggerEvent)
}

/** Decides whether a crossing starts a Claude run, starts it, and opens the limited token's window. */
class TriggerEngine(
    private val store: TriggerStore,
    private val task: () -> ClaudeTask?,
    private val paused: () -> Boolean,
    private val fire: suspend (ClaudeTask, String) -> FireResult,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val lock = Any()

    suspend fun onCrossing(place: Place, crossing: Crossing) {
        if (!place.wants(crossing)) return
        val at = now()
        val key = "${place.id}/${crossing.name}"
        val blocked = synchronized(lock) {
            val last = store.lastFired[key]
            when {
                paused() -> "skipped: airi is paused"
                task() == null -> "skipped: no Claude task set"
                last != null && at - last in 0 until place.cooldownMin * 60_000L -> "skipped: cooldown"
                else -> {
                    store.lastFired = store.lastFired + (key to at)
                    null
                }
            }
        }
        if (blocked != null) {
            store.log(TriggerEvent(at, place.name, crossing.word, blocked))
            return
        }
        val result = send(place.name, crossing.word, at)
        // Nothing started, so the next crossing shouldn't be held back.
        if (result is FireResult.Failed && !result.maybeStarted) {
            synchronized(lock) { if (store.lastFired[key] == at) store.lastFired = store.lastFired - key }
        }
    }

    /** From the "Send a test" button. */
    suspend fun test(): FireResult {
        if (paused()) return FireResult.Failed("airi is paused")
        return send("Test", "test", now())
    }

    private suspend fun send(place: String, what: String, at: Long): FireResult {
        val task = task() ?: return FireResult.Failed("no Claude task set")
        val result = fire(task, payload(place, what, at))
        // Opened after the answer: a run takes longer than this to reach its first tool call, and a
        // retry that lasted minutes must not eat into the window.
        if (result is FireResult.Started || (result as FireResult.Failed).maybeStarted) store.accessUntilMs = now() + ACCESS_MS
        store.log(
            TriggerEvent(
                at, place, what,
                when (result) {
                    is FireResult.Started -> "started" + result.sessionUrl?.let { " $it" }.orEmpty()
                    is FireResult.Failed -> "failed: ${result.reason}"
                },
            ),
        )
        return result
    }

    private fun payload(place: String, what: String, at: Long): String {
        val time = Instant.ofEpochMilli(at).atZone(zone()).truncatedTo(ChronoUnit.SECONDS)
        return "airi location trigger\nplace: $place\nevent: $what\ntime: ${DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(time)}"
    }

    companion object {
        const val ACCESS_MS = 3_600_000L
    }
}
