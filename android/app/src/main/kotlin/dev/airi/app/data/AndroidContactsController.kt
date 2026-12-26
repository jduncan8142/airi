package dev.airi.app.data

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import dev.airi.core.data.Contact
import dev.airi.core.data.ContactsController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidContactsController(private val context: Context) : ContactsController {

    override suspend fun search(query: String, limit: Int): List<Contact> = withContext(Dispatchers.IO) {
        val q = "%${query.trim()}%"
        val byId = LinkedHashMap<Long, Triple<String, MutableSet<String>, MutableSet<String>>>()
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.CONTACT_ID, ContactsContract.Data.DISPLAY_NAME, ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1),
            "(${ContactsContract.Data.MIMETYPE} = ? OR ${ContactsContract.Data.MIMETYPE} = ?) AND " +
                "(${ContactsContract.Data.DISPLAY_NAME} LIKE ? OR ${ContactsContract.Data.DATA1} LIKE ?)",
            arrayOf(Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE, q, q),
            "${ContactsContract.Data.DISPLAY_NAME} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                if (id !in byId && byId.size >= limit) continue
                val entry = byId.getOrPut(id) { Triple(c.getString(1).orEmpty(), linkedSetOf(), linkedSetOf()) }
                val value = c.getString(3) ?: continue
                if (c.getString(2) == Phone.CONTENT_ITEM_TYPE) entry.second += value else entry.third += value
            }
        }
        byId.map { (id, e) -> Contact(id, e.first, e.second.toList(), e.third.toList()) }
    }

    /** Display name for a phone number, or null. */
    fun nameFor(number: String): String? = runCatching {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()
}
