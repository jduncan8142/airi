package dev.airi.core.data

data class NotificationItem(
    val key: String,
    val packageName: String,
    val appLabel: String?,
    val title: String?,
    val text: String?,
    val subText: String?,
    val postedMs: Long,
    val ongoing: Boolean,
    val clearable: Boolean,
    val category: String?,
    val canReply: Boolean,
    val actions: List<String>,
    /** False for entries kept in the recent history after removal. */
    val active: Boolean = true,
)

interface NotificationController {
    /** Active notifications, or also recently removed ones when [includeRecent]. Newest first. */
    suspend fun list(includeRecent: Boolean, includeOngoing: Boolean): List<NotificationItem>
    suspend fun open(key: String)
    suspend fun dismiss(key: String)
    suspend fun reply(key: String, text: String)
    /** Taps a notification action button by its label (case-insensitive). */
    suspend fun action(key: String, label: String)
}

data class SmsThread(
    val threadId: Long,
    val address: String,
    val contactName: String?,
    val snippet: String,
    val dateMs: Long,
    val unread: Int,
    val messageCount: Int,
)

data class SmsMessage(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val dateMs: Long,
    /** inbox, sent, draft, outbox, failed, queued */
    val box: String,
    val read: Boolean,
)

interface SmsController {
    suspend fun threads(limit: Int): List<SmsThread>
    /** Messages in a thread, oldest first, the most recent [limit]. */
    suspend fun read(threadId: Long?, address: String?, limit: Int): List<SmsMessage>
    /** Sends to a phone number; returns parts sent. Throws on failure. */
    suspend fun send(address: String, text: String): Int
}

data class Contact(val id: Long, val name: String, val phones: List<String>, val emails: List<String>)

interface ContactsController {
    suspend fun search(query: String, limit: Int): List<Contact>
}

data class CallLogEntry(
    val number: String,
    val name: String?,
    /** incoming, outgoing, missed, rejected, blocked, voicemail */
    val type: String,
    val dateMs: Long,
    val durationSec: Long,
)

interface PhoneController {
    suspend fun callLog(limit: Int): List<CallLogEntry>
    suspend fun dial(number: String)
}

data class LocationFix(
    val latitude: Double,
    val longitude: Double,
    val accuracyM: Float?,
    val altitudeM: Double?,
    val speedMps: Float?,
    val bearingDeg: Float?,
    val timeMs: Long,
    val provider: String?,
    val address: String? = null,
    /** Set when a fresh fix was asked for but none arrived in time, so the last known one was returned. */
    val lastKnownFallback: Boolean = false,
)

interface LocationController {
    /** Fresh fix when [fresh], else last known (falling back to fresh if none). */
    suspend fun get(fresh: Boolean, timeoutMs: Long, geocode: Boolean): LocationFix
}

data class FileEntry(val path: String, val isDir: Boolean, val size: Long, val modifiedMs: Long)

sealed interface FileContent {
    val path: String
    val size: Long
    val mime: String

    data class Text(override val path: String, override val size: Long, override val mime: String, val text: String, val truncated: Boolean) : FileContent
    data class Binary(override val path: String, override val size: Long, override val mime: String, val bytes: ByteArray, val truncated: Boolean) : FileContent
}

enum class WriteMode { CREATE, OVERWRITE, APPEND }

interface FileController {
    /** Human-readable description of the accessible root, e.g. "/sdcard". */
    val rootLabel: String
    suspend fun list(path: String, limit: Int): List<FileEntry>
    suspend fun read(path: String, maxBytes: Int): FileContent
    suspend fun write(path: String, bytes: ByteArray, mode: WriteMode): FileEntry
    suspend fun search(query: String, under: String, limit: Int): List<FileEntry>
}
