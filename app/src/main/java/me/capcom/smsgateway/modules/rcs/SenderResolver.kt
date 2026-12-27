package me.capcom.smsgateway.modules.rcs

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.PhoneLookup
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil
import me.capcom.smsgateway.modules.filter.SenderMatcher
import java.util.Locale

/**
 * Finds the phone number behind a notification, so that RCS and SMS from one person have the same
 * `sender`. Falls back to the displayed name.
 */
class SenderResolver(private val context: Context) {
    fun resolve(message: NotificationMessage): String {
        val uri = message.senderUri?.let(Uri::parse)
        if (uri?.scheme == "tel") return normalize(uri.schemeSpecificPart)
        if (SenderMatcher.isPhone(message.senderName)) return normalize(message.senderName)

        val number = when (uri?.scheme) {
            "content" -> lookupByContact(uri)
            else -> null
        } ?: lookupByName(message.senderName)

        return number?.let(::normalize) ?: message.senderName
    }

    /** The name of a number in the contacts, or null. */
    fun nameOf(number: String): String? {
        if (!SenderMatcher.isPhone(number) || !canReadContacts()) return null
        return try {
            context.contentResolver.query(
                Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)),
                arrayOf(PhoneLookup.DISPLAY_NAME),
                null, null, null
            )?.use { if (it.moveToFirst()) it.getString(0)?.ifBlank { null } else null }
        } catch (e: Exception) {
            null
        }
    }

    private fun lookupByContact(uri: Uri): String? {
        // content://com.android.contacts/contacts/lookup/<key>/<id>
        val segments = uri.pathSegments
        val index = segments.indexOf("lookup")
        val key = segments.getOrNull(index + 1)?.takeIf { index >= 0 } ?: return null
        return queryUniqueNumber("${Phone.LOOKUP_KEY} = ?", key)
    }

    private fun lookupByName(name: String): String? =
        queryUniqueNumber("${Phone.DISPLAY_NAME_PRIMARY} = ?", name)

    /** With several numbers there is no telling which one sent the message. */
    private fun queryUniqueNumber(selection: String, argument: String): String? {
        if (!canReadContacts()) return null

        val numbers = try {
            context.contentResolver.query(
                Phone.CONTENT_URI,
                arrayOf(Phone.NUMBER),
                selection,
                arrayOf(argument),
                null
            )?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) cursor.getString(0)?.let { add(normalize(it)) }
                }
            }.orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        return numbers.distinct().singleOrNull()
    }

    private fun canReadContacts() = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.READ_CONTACTS
    ) == PackageManager.PERMISSION_GRANTED

    private fun normalize(number: String): String {
        if (SenderMatcher.isShortCode(number)) return SenderMatcher.digits(number)

        val telephony = context.getSystemService(TelephonyManager::class.java)
        val region = telephony?.simCountryIso?.ifEmpty { null } ?: Locale.getDefault().country
        return try {
            val util = PhoneNumberUtil.getInstance()
            util.format(
                util.parse(number, region.uppercase(Locale.ROOT)),
                PhoneNumberUtil.PhoneNumberFormat.E164
            )
        } catch (e: NumberParseException) {
            number
        }
    }
}
