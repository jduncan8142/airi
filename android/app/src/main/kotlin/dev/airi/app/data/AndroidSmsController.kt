package dev.airi.app.data

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import dev.airi.core.AiriToolException
import dev.airi.core.data.SmsController
import dev.airi.core.data.SmsMessage
import dev.airi.core.data.SmsThread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class AndroidSmsController(
    private val context: Context,
    private val contacts: AndroidContactsController?,
) : SmsController {

    private val cr get() = context.contentResolver

    private data class Row(
        val id: Long, val threadId: Long, val address: String, val body: String,
        val date: Long, val type: Int, val read: Boolean,
    )

    /** Newest-first scan of the SMS provider, stopping when [stop] says so. */
    private fun scan(maxRows: Int, selection: String? = null, args: Array<String>? = null, stop: (Row) -> Boolean = { false }): List<Row> {
        val out = ArrayList<Row>()
        cr.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(
                Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
                Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.READ,
            ),
            selection, args, "${Telephony.Sms.DATE} DESC",
        )?.use { c ->
            while (c.moveToNext() && out.size < maxRows) {
                val r = Row(
                    c.getLong(0), c.getLong(1), c.getString(2).orEmpty(), c.getString(3).orEmpty(),
                    c.getLong(4), c.getInt(5), c.getInt(6) != 0,
                )
                out += r
                if (stop(r)) break
            }
        }
        return out
    }

    override suspend fun threads(limit: Int): List<SmsThread> = withContext(Dispatchers.IO) {
        val seen = LinkedHashMap<Long, MutableList<Row>>()
        scan(5_000) { r ->
            seen.getOrPut(r.threadId) { mutableListOf() } += r
            seen.size > limit
        }
        seen.values.take(limit).map { rows ->
            val last = rows.first()
            SmsThread(
                threadId = last.threadId,
                address = last.address,
                contactName = contacts?.nameFor(last.address),
                snippet = last.body,
                dateMs = last.date,
                unread = rows.count { !it.read && it.type == Telephony.Sms.MESSAGE_TYPE_INBOX },
                messageCount = rows.size,
            )
        }
    }

    override suspend fun read(threadId: Long?, address: String?, limit: Int): List<SmsMessage> = withContext(Dispatchers.IO) {
        val rows = if (threadId != null) {
            scan(limit, "${Telephony.Sms.THREAD_ID} = ?", arrayOf(threadId.toString()))
        } else {
            scan(20_000).filter { sameNumber(it.address, address!!) }.take(limit)
        }
        rows.reversed().map {
            SmsMessage(it.id, it.threadId, it.address, it.body, it.date, boxName(it.type), it.read)
        }
    }

    private fun sameNumber(a: String, b: String): Boolean =
        if (Build.VERSION.SDK_INT >= 31) {
            val iso = context.getSystemService(android.telephony.TelephonyManager::class.java)
                ?.networkCountryIso?.takeIf { it.isNotBlank() } ?: Locale.getDefault().country.lowercase()
            PhoneNumberUtils.areSamePhoneNumber(a, b, iso)
        } else {
            @Suppress("DEPRECATION")
            PhoneNumberUtils.compare(a, b)
        }

    private fun boxName(type: Int) = when (type) {
        Telephony.Sms.MESSAGE_TYPE_INBOX -> "inbox"
        Telephony.Sms.MESSAGE_TYPE_SENT -> "sent"
        Telephony.Sms.MESSAGE_TYPE_DRAFT -> "draft"
        Telephony.Sms.MESSAGE_TYPE_OUTBOX -> "outbox"
        Telephony.Sms.MESSAGE_TYPE_FAILED -> "failed"
        Telephony.Sms.MESSAGE_TYPE_QUEUED -> "queued"
        else -> "other"
    }

    override suspend fun send(address: String, text: String): Int {
        if (context.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            throw AiriToolException("NO_PERMISSION", "airi is not allowed to send SMS")
        }
        val sms = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        val parts = sms.divideMessage(text)
        val action = "dev.airi.app.SMS_SENT." + UUID.randomUUID()
        val remaining = AtomicInteger(parts.size)
        val done = CompletableDeferred<Int>() // first failing result code, or RESULT_OK
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (resultCode != Activity.RESULT_OK) done.complete(resultCode)
                else if (remaining.decrementAndGet() == 0) done.complete(Activity.RESULT_OK)
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val sent = ArrayList(
                parts.indices.map { i ->
                    PendingIntent.getBroadcast(
                        context, i, Intent(action).setPackage(context.packageName),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
                    )
                },
            )
            sms.sendMultipartTextMessage(address, null, parts, sent, null)
            val code = withTimeoutOrNull(60_000) { done.await() }
                ?: throw AiriToolException("SMS_TIMEOUT", "No send confirmation within 60s; the message may still go out")
            if (code != Activity.RESULT_OK) {
                val why = when (code) {
                    SmsManager.RESULT_ERROR_NO_SERVICE -> "no service"
                    SmsManager.RESULT_ERROR_RADIO_OFF -> "radio off (airplane mode?)"
                    SmsManager.RESULT_ERROR_NULL_PDU -> "invalid message"
                    else -> "error code $code"
                }
                throw AiriToolException("SMS_FAILED", "Send failed: $why")
            }
            return parts.size
        } finally {
            context.unregisterReceiver(receiver)
        }
    }
}
