package dev.airi.app.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import dev.airi.app.AiriAccessibilityService
import dev.airi.core.AiriToolException
import dev.airi.core.data.CallLogEntry
import dev.airi.core.data.PhoneController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidPhoneController(private val context: Context) : PhoneController {

    override suspend fun callLog(limit: Int): List<CallLogEntry> = withContext(Dispatchers.IO) {
        if (context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            throw AiriToolException("NO_PERMISSION", "Call log access is not granted")
        }
        val out = ArrayList<CallLogEntry>()
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
            null, null, "${CallLog.Calls.DATE} DESC",
        )?.use { c ->
            while (c.moveToNext() && out.size < limit) {
                out += CallLogEntry(
                    number = c.getString(0).orEmpty(),
                    name = c.getString(1),
                    type = when (c.getInt(2)) {
                        CallLog.Calls.INCOMING_TYPE -> "incoming"
                        CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                        CallLog.Calls.MISSED_TYPE -> "missed"
                        CallLog.Calls.REJECTED_TYPE -> "rejected"
                        CallLog.Calls.BLOCKED_TYPE -> "blocked"
                        CallLog.Calls.VOICEMAIL_TYPE -> "voicemail"
                        else -> "other"
                    },
                    dateMs = c.getLong(3),
                    durationSec = c.getLong(4),
                )
            }
        }
        out
    }

    override suspend fun dial(number: String) {
        if (context.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            throw AiriToolException("NO_PERMISSION", "airi is not allowed to place calls")
        }
        val intent = Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val launcher: Context = AiriAccessibilityService.instance ?: context
        AiriAccessibilityService.instance?.markAgentAction(1_000)
        withContext(Dispatchers.Main) { launcher.startActivity(intent) }
    }
}
