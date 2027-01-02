package dev.airi.app

import dev.airi.core.policy.AuditEntry
import dev.airi.core.policy.AuditSink
import dev.airi.core.policy.MemoryAuditSink
import java.io.File

/** Keeps recent entries in memory and appends every entry to a rotating TSV file. */
class FileAuditSink(dir: File) : AuditSink {
    private val memory = MemoryAuditSink()
    private val file = File(dir, "audit.tsv")
    private val old = File(dir, "audit.1.tsv")

    @Synchronized
    override fun record(entry: AuditEntry) {
        memory.record(entry)
        runCatching {
            if (file.length() > MAX_BYTES) file.renameTo(old.also { it.delete() })
            file.appendText("${entry.timeMs}\t${entry.tool}\t${entry.argsHash}\t${entry.outcome}\t${entry.durationMs}\t${entry.caller}\n")
        }
    }

    override fun recent(limit: Int) = memory.recent(limit)

    private companion object {
        const val MAX_BYTES = 1_000_000L
    }
}
