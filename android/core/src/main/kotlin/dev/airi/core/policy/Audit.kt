package dev.airi.core.policy

import java.util.ArrayDeque

data class AuditEntry(
    val timeMs: Long,
    val tool: String,
    /** Short SHA-256 of the arguments; raw arguments are never stored. */
    val argsHash: String,
    /** "ok" or an error code such as DENIED, STALE_REF, ERROR. */
    val outcome: String,
    val durationMs: Long,
    /** Which token was used: "agent" (full) or "trigger" (limited). */
    val caller: String = "agent",
)

interface AuditSink {
    fun record(entry: AuditEntry)
    fun recent(limit: Int = 100): List<AuditEntry>
}

class MemoryAuditSink(private val capacity: Int = 500) : AuditSink {
    private val buf = ArrayDeque<AuditEntry>()

    @Synchronized
    override fun record(entry: AuditEntry) {
        buf.addLast(entry)
        while (buf.size > capacity) buf.removeFirst()
    }

    @Synchronized
    override fun recent(limit: Int): List<AuditEntry> = buf.toList().takeLast(limit).reversed()
}
