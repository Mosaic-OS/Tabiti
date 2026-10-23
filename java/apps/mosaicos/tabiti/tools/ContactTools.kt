/*
 * Copyright (C) 2026 The MosaicOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package apps.mosaicos.tabiti.tools

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import apps.mosaicos.tabiti.R
import apps.mosaicos.tabiti.permission.ContactAccessActivity
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

internal data class ContactPhone(
    val row: Long, val contact: Long, val lookup: String, val name: String,
    val alternate: String, val raw: String, val normalized: String, val type: Int,
    val label: String, val superPrimary: Boolean,
) {
    val number: String? get() = ContactNumbers.ordinary(raw)
}

internal data class ContactMatch(val phones: List<ContactPhone>, val score: Double, val eligible: ContactPhone?)

internal class ContactScope(private val context: Context) {
    private var stamp = ""
    private var query = ""
    private var type = "any"
    private var offered = linkedMapOf<String, ContactPhone>()
    private var automatic: String? = null
    private var capped = false

    // A sheet's re-pick runs on the native worker while the engine thread may search for a newer request.
    @Synchronized fun search(
        name: String, requestedType: String, exactNames: Boolean = false, hungarian: Boolean = false,
    ): JSONArray {
        query = name
        type = requestedType
        stamp = ToolRequests.stamp()
        offered.clear()
        automatic = null
        capped = false
        val candidateIds = linkedSetOf<Long>()
        context.contentResolver.query(Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_FILTER_URI,
            Uri.encode(name)), arrayOf(ContactsContract.Contacts._ID), null, null, null)?.use { cursor ->
            while (cursor.moveToNext() && candidateIds.size < 64) candidateIds += cursor.getLong(0)
        }
        val byRow = linkedMapOf<Long, ContactPhone>()
        if (candidateIds.isNotEmpty()) {
            val selection = "${Phone.CONTACT_ID} IN (${candidateIds.joinToString(",") { "?" }})"
            context.contentResolver.query(Phone.CONTENT_URI, PROJECTION, selection,
                candidateIds.map { it.toString() }.toTypedArray(), "${Phone.CONTACT_ID} ASC")?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (byRow.size == 4096) { capped = true; break }
                    val row = phone(cursor)
                    byRow[row.row] = row
                }
            }
        }
        context.contentResolver.query(
            Phone.CONTENT_URI, PROJECTION, null, null, "${Phone.CONTACT_ID} ASC"
        )?.use { cursor ->
            var scanned = 0
            while (cursor.moveToNext()) {
                if (++scanned > 4096 || byRow.size == 4096) { capped = true; break }
                val row = phone(cursor)
                byRow[row.row] = row
            }
        } ?: error("Contacts unavailable")
        val rows = byRow.values.toList()
        val names = rows.groupBy { it.contact }.mapValues { (_, phones) ->
            mutableListOf(phones.first().name to 1.0, phones.first().alternate to 0.98)
        }
        context.contentResolver.query(ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.CONTACT_ID, ContactsContract.Data.MIMETYPE,
                ContactsContract.Data.DATA1, ContactsContract.Data.DATA2, ContactsContract.Data.DATA3,
                ContactsContract.Data.DATA5, ContactsContract.Data.DATA7, ContactsContract.Data.DATA8,
                ContactsContract.Data.DATA9), "${ContactsContract.Data.MIMETYPE} IN (?, ?)",
            arrayOf(StructuredName.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE),
            "${ContactsContract.Data.CONTACT_ID} ASC")?.use { cursor ->
            var count = 0
            while (cursor.moveToNext()) {
                if (++count > 4096) { capped = true; break }
                val choices = names[cursor.getLong(0)] ?: continue
                if (cursor.getString(1) == StructuredName.CONTENT_ITEM_TYPE) {
                    val given = cursor.getString(3).orEmpty()
                    val family = cursor.getString(4).orEmpty()
                    val middle = cursor.getString(5).orEmpty()
                    choices += listOf(given, middle, family).filter { it.isNotBlank() }.joinToString(" ") to 0.98
                    choices += listOf(family, given, middle).filter { it.isNotBlank() }.joinToString(" ") to 0.98
                    choices += (6..8).map { cursor.getString(it).orEmpty() }
                        .filter { it.isNotBlank() }.joinToString(" ") to 0.75
                } else choices += cursor.getString(2).orEmpty() to 0.97
            }
        } ?: error("Contact names unavailable")
        val ranked = rows.filter { it.number != null && it.name.length in 1..120 && it.label.length <= 80 }
            .groupBy { it.contact }.map { (id, phones) ->
            val distinct = phones.groupBy { it.number }.values.map { duplicates ->
                duplicates.firstOrNull { it.superPrimary } ?: duplicates.first()
            }
            val requested = when (requestedType) {
                "mobile" -> Phone.TYPE_MOBILE
                "home" -> Phone.TYPE_HOME
                "work" -> Phone.TYPE_WORK
                else -> null
            }
            val eligible = ContactChoicePolicy.numberIndex(distinct.map { it.type },
                distinct.map { it.superPrimary }, requested)?.let { distinct[it] }
            ContactMatch(distinct, ContactNames.score(name, names[id].orEmpty(), hungarian), eligible)
        }.filter { it.score > 0 }.sortedByDescending { it.score }
        val best = ranked.firstOrNull()
        if (exactNames && (best == null || best.score < 0.95)) return JSONArray()
        val strong = ContactChoicePolicy.automatic(ranked.map { it.score }, capped, best?.eligible != null)
        val output = JSONArray()
        ranked.take(4).forEach { match ->
            match.phones.sortedByDescending { it == match.eligible }.forEach { row ->
                if (offered.size < 8) {
                    val handle = UUID.randomUUID().toString()
                    offered[handle] = row
                    if (strong && match === best && row == best?.eligible) automatic = handle
                    output.put(JSONObject().put("recipient_id", handle)
                        .put("name", row.name.take(120)).put("type", Phone.getTypeLabel(context.resources,
                            row.type, row.label).toString().take(40))
                        .put("choice_required", !strong || row != best?.eligible))
                }
            }
        }
        return output
    }

    @Synchronized fun prepare(id: String, app: String?): ToolResult {
        if (id.length !in 1..64) return ToolRequests.unavailable()
        val ticket = ToolRequests.ticket() ?: return ToolRequests.unavailable()
        if (stamp != ToolRequests.stamp()) {
            if (query.isBlank()) return ToolRequests.unavailable()
            search(query, type)
            automatic = null
        }
        if (offered.isEmpty()) return ToolRequests.unavailable()
        val rows = if (id == automatic) listOfNotNull(offered[id]) else offered.values.toList()
        val effect = effect(ticket, rows, app, id == automatic)
        return ToolRequests.offer(effect)
    }

    private fun effect(
        ticket: RequestTicket,
        rows: List<ContactPhone>,
        app: String?,
        auto: Boolean,
    ): NativeEffect = NativeEffect(
        ticket,
        context.getString(if (app == null) R.string.contacts_choose_call else R.string.contacts_choose_chat),
        rows.map { row ->
            NativeChoice(row.name, Phone.getTypeLabel(context.resources, row.type, row.label).toString(),
                row.number, prepare = { activity -> dispatch(ticket, row, app, activity) })
        },
        auto,
        true,
        subtitle = context.getString(R.string.contacts_current_profile),
    )

    private fun dispatch(ticket: RequestTicket, row: ContactPhone, app: String?, activity: Activity): NativeResult {
        if (!context.contactAccessAllowed(false)) {
            return NativeResult.Status(context.getString(R.string.contacts_denied))
        }
        val latest = context.contentResolver.query(ContentUris.withAppendedId(Phone.CONTENT_URI, row.row),
            PROJECTION, null, null, null)?.use { if (it.moveToFirst()) phone(it) else null }
        if (latest == null || latest != row) {
            if (!ToolRequests.valid(ticket)) return NativeResult.Status(context.getString(R.string.tools_unavailable))
            val choices = synchronized(this) {
                search(query, type)
                offered.values.toList()
            }
            if (choices.isEmpty()) return NativeResult.Status(context.getString(R.string.tools_unavailable))
            return NativeResult.Pick(effect(ticket, choices, app, false))
        }
        val number = latest.number ?: return NativeResult.Status(context.getString(R.string.tools_unavailable))
        val intent: Intent
        val status: Int
        if (app == null) {
            if (!context.contactAccessAllowed(true)) {
                return NativeResult.Status(context.getString(R.string.contacts_denied))
            }
            val telephony = context.getSystemService(TelephonyManager::class.java)
            val safe = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_CALLING) &&
                runCatching { telephony?.isEmergencyNumber(number) == false }.getOrDefault(false)
            intent = Intent(if (safe) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))
            status = if (safe) R.string.contacts_call_starting else R.string.contacts_dial_handoff
        } else {
            intent = when (app) {
                "sms" -> {
                    val target = Telephony.Sms.getDefaultSmsPackage(context)
                        ?: return NativeResult.Status(context.getString(R.string.tools_unavailable))
                    Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null)).setPackage(target)
                }
                "whatsapp" -> {
                    val telephony = context.getSystemService(TelephonyManager::class.java)
                    val country = runCatching { telephony?.simCountryIso?.takeIf { it.length == 2 }
                        ?: telephony?.networkCountryIso?.takeIf { it.length == 2 } }.getOrNull()
                        ?: Locale.getDefault().country
                    val e164 = PhoneNumberUtils.formatNumberToE164(number, country.uppercase(Locale.ROOT))
                    if (e164 == null || !Regex("\\+[1-9][0-9]{6,14}").matches(e164)) {
                        return NativeResult.Status(context.getString(R.string.contacts_international_required))
                    }
                    Intent(Intent.ACTION_VIEW, Uri.Builder().scheme("https").authority("wa.me")
                        .appendPath(e164.substring(1)).build()).setPackage("com.whatsapp")
                }
                "viber", "messenger" -> context.packageManager.getLaunchIntentForPackage(
                    if (app == "viber") "com.viber.voip" else "com.facebook.orca")
                    ?: return NativeResult.Status(context.getString(R.string.tools_unavailable))
                else -> return NativeResult.Status(context.getString(R.string.tools_unavailable))
            }
            status = if (app == "viber" || app == "messenger") R.string.contacts_app_only else R.string.tools_handoff
        }
        if (!context.canHandle(intent) || !ToolRequests.valid(ticket)) {
            return NativeResult.Status(context.getString(R.string.tools_unavailable))
        }
        return NativeResult.Prepared(NativePrepared {
            if (!context.contactAccessAllowed(app == null)) {
                NativeResult.Status(context.getString(R.string.contacts_denied))
            } else {
                activity.startActivity(intent)
                NativeResult.Status(context.getString(status), dispatched = true)
            }
        })
    }

    private fun phone(cursor: android.database.Cursor) = ContactPhone(cursor.getLong(0), cursor.getLong(1),
        cursor.getString(2).orEmpty(), cursor.getString(3).orEmpty(), cursor.getString(4).orEmpty(),
        cursor.getString(5).orEmpty(), cursor.getString(6).orEmpty(), cursor.getInt(7),
        cursor.getString(8).orEmpty(), cursor.getInt(9) != 0)

    companion object {
        private val PROJECTION = arrayOf(Phone._ID, Phone.CONTACT_ID, Phone.LOOKUP_KEY,
            Phone.DISPLAY_NAME_PRIMARY, Phone.DISPLAY_NAME_ALTERNATIVE, Phone.NUMBER,
            Phone.NORMALIZED_NUMBER, Phone.TYPE, Phone.LABEL, Phone.IS_SUPER_PRIMARY)
    }
}

internal fun Context.granted(permission: String): Boolean =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

internal fun Context.contactAccessAllowed(call: Boolean): Boolean =
    granted(if (call) Manifest.permission.CALL_PHONE else Manifest.permission.READ_CONTACTS) &&
        ToolSettings.enabled(this, ToolSettings.consentKey(call))

internal fun Context.contactPermission(call: Boolean): ToolResult = ToolResult(
    JSONObject().put("error", getString(R.string.contacts_denied)),
    Intent(this, ContactAccessActivity::class.java).putExtra(ContactAccessActivity.EXTRA_CALL, call),
    getString(if (call) R.string.contacts_call_permission else R.string.contacts_read_permission),
    state = ToolState.PERMISSION_REQUIRED)

internal class FindContactsTool(
    private val context: Context, private val scope: ContactScope, private val exactNames: Boolean = false,
    private val hungarian: Boolean = false,
) : Tool {
    override val name = "find_contacts"
    override val description = "Find local contacts and scoped phone choices."
    override val requiresTrustedInput = true
    override val parameters = schema(Triple("query", "string", ""), Triple("type", "string", ""),
        required = listOf("query")).enumValues("type", "any", "mobile", "home", "work")
    override fun execute(arguments: JSONObject): ToolResult {
        if (!context.contactAccessAllowed(false)) return context.contactPermission(false)
        val query = arguments.getString("query")
        if (query.isBlank() || query.length > 120) return ToolRequests.unavailable()
        return ToolResult(JSONObject().put("contacts",
            scope.search(query, arguments.optString("type", "any"), exactNames, hungarian)))
    }
}

internal class CallContactTool(private val context: Context, private val scope: ContactScope) : Tool {
    override val name = "call_contact"
    override val description = "Call a find_contacts recipient."
    override val requiresTrustedInput = true
    override val parameters = schema(Triple("recipient_id", "string", ""), required = listOf("recipient_id"))
    override fun execute(arguments: JSONObject): ToolResult {
        if (!context.contactAccessAllowed(false)) return context.contactPermission(false)
        if (!context.contactAccessAllowed(true)) return context.contactPermission(true)
        return scope.prepare(arguments.getString("recipient_id"), null)
    }
}

internal class OpenChatTool(private val context: Context, private val scope: ContactScope) : Tool {
    override val name = "open_chat"
    override val description = "Open a contact chat; Viber/Messenger open only the app."
    override val requiresTrustedInput = true
    override val parameters = schema(Triple("app", "string", ""), Triple("recipient_id", "string", ""),
        required = listOf("app", "recipient_id")).enumValues("app", "sms", "whatsapp", "viber", "messenger")
    override fun execute(arguments: JSONObject): ToolResult {
        if (!context.contactAccessAllowed(false)) return context.contactPermission(false)
        return scope.prepare(arguments.getString("recipient_id"), arguments.getString("app"))
    }
}
