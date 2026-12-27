package com.xaytag.app.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.BlockedNumberContract.BlockedNumbers
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.Telephony.Mms
import android.provider.Telephony.Sms
import android.provider.Telephony.Threads
import com.xaytag.app.core.*
import java.io.IOException

data class Who(val name: String, val photo: String?, val number: String, val label: String, val contact: Long, val key: String)
class Code(val msg: Msg, val address: String, val code: String)
class Overview(val chats: List<Chat>, val codes: List<Code>, val count: Int)

/** Der gemeinsame Speicher von Android für SMS und MMS. Ändern darf ihn nur die eingestellte Nachrichten-App. */
class Mailbox(private val context: Context) {
    private val resolver = context.contentResolver
    private val mms: Uri = Mms.CONTENT_URI
    private val partTable = Uri.parse("content://mms/part")
    fun partUri(id: Long): Uri = ContentUris.withAppendedId(partTable, id)
    fun uri(m: Msg): Uri = ContentUris.withAppendedId(if (m.mms) mms else Sms.CONTENT_URI, m.id)

    private fun state(type: Int, status: Int) = when (type) { 1 -> State.IN; 2 -> if (status == 0) State.DELIVERED else State.SENT; 5 -> State.FAILED; else -> State.SENDING }
    private val smsColumns = arrayOf(Sms._ID, Sms.THREAD_ID, Sms.DATE, Sms.TYPE, Sms.STATUS, Sms.BODY, Sms.READ, Sms.SUBSCRIPTION_ID, Sms.ADDRESS)
    private fun sms(c: android.database.Cursor) = Msg(c.getLong(0), false, c.getLong(2), state(c.getInt(3), c.getInt(4)), c.getString(5).orEmpty(), c.getInt(6) != 0, c.getInt(7), c.getString(8).orEmpty(), thread = c.getLong(1))
    private val mmsColumns = arrayOf(Mms._ID, Mms.THREAD_ID, Mms.DATE, Mms.MESSAGE_BOX, Mms.MESSAGE_TYPE, Mms.READ, Mms.SUBSCRIPTION_ID, Mms.SUBJECT)
    private fun mms(c: android.database.Cursor) = Msg(c.getLong(0), true, c.getLong(2) * 1000, if (c.getInt(4) == 130) State.WAITING else state(c.getInt(3), -1), "", c.getInt(5) != 0, c.getInt(6), thread = c.getLong(1), subject = c.getString(7).orEmpty())

    /** Alle Gespräche mit ihrer letzten Nachricht, in wenigen Abfragen. */
    fun overview(): Overview {
        val names = HashMap<Long, String>()
        resolver.query(Uri.parse("content://mms-sms/canonical-addresses"), null, null, null, null)?.use { c -> val i = c.getColumnIndex("_id"); val a = c.getColumnIndex("address"); while (c.moveToNext()) names[c.getLong(i)] = c.getString(a).orEmpty() }
        val who = HashMap<Long, List<String>>()
        resolver.query(Threads.CONTENT_URI.buildUpon().appendQueryParameter("simple", "true").build(), arrayOf(Threads._ID, Threads.RECIPIENT_IDS), null, null, null)?.use { c ->
            while (c.moveToNext()) who[c.getLong(0)] = c.getString(1).orEmpty().split(' ').mapNotNull { names[it.toLongOrNull()] }.filter { it.isNotBlank() }
        }
        val last = HashMap<Long, Msg>(); val unread = HashMap<Long, Int>(); val codes = ArrayList<Code>()
        val recent = System.currentTimeMillis() - 3 * DAY_MS
        var count = 0
        resolver.query(Sms.CONTENT_URI, smsColumns, "${Sms.TYPE}<>${Sms.MESSAGE_TYPE_DRAFT}", null, "${Sms.DATE} DESC")?.use { c ->
            while (c.moveToNext()) {
                count++
                val t = c.getLong(1)
                if (t !in last) last[t] = sms(c)
                if (c.getInt(6) == 0 && c.getInt(3) == 1) unread.merge(t, 1, Int::plus)
                if (c.getLong(2) > recent && c.getInt(3) == 1) sms(c).let { m -> findCode(m.text)?.let { codes += Code(m, m.from, it) } }
            }
        } ?: throw IOException("Messages can't be read")
        val pictures = ArrayList<Msg>()
        resolver.query(mms, mmsColumns, "${Mms.MESSAGE_BOX}<>3 AND ${Mms.MESSAGE_TYPE} IN (128,130,132)", null, "${Mms.DATE} DESC")?.use { c ->
            val seen = HashSet<Long>()
            while (c.moveToNext()) {
                count++
                val t = c.getLong(1)
                if (c.getInt(5) == 0 && c.getInt(3) == 1) unread.merge(t, 1, Int::plus)
                if (seen.add(t)) mms(c).let { m -> if (m.time > (last[t]?.time ?: 0)) pictures += m }
            }
        }
        withParts(pictures).forEach { last[it.thread] = it }
        val chats = last.mapNotNull { (t, m) ->
            val a = who[t].orEmpty().ifEmpty { listOf(m.from) }.filter { it.isNotBlank() }
            if (a.isEmpty()) null else Chat(t, a, m, unread[t] ?: 0)
        }.sortedByDescending { it.last.time }
        return Overview(chats, codes, count)
    }

    private fun withParts(list: List<Msg>): List<Msg> {
        if (list.isEmpty()) return list
        val texts = HashMap<Long, StringBuilder>(); val files = HashMap<Long, ArrayList<Attachment>>()
        list.chunked(300).forEach { some ->
            resolver.query(partTable, arrayOf("_id", "mid", "ct", "cl", "name", "text"), "mid IN (${some.joinToString(",") { "${it.id}" }})", null, "_id")?.use { c ->
                while (c.moveToNext()) {
                    val type = c.getString(2).orEmpty(); val mid = c.getLong(1)
                    if (type == "text/plain") texts.getOrPut(mid) { StringBuilder() }.let { if (it.isNotEmpty()) it.append('\n'); it.append(c.getString(5).orEmpty()) }
                    else if (type != "application/smil") files.getOrPut(mid) { ArrayList() } += Attachment(c.getLong(0), type, c.getString(3)?.ifBlank { null } ?: c.getString(4).orEmpty())
                }
            }
        }
        return list.map { it.copy(text = texts[it.id]?.toString().orEmpty(), files = files[it.id].orEmpty()) }
    }

    fun addresses(id: Long): List<Pair<String, Int>> = resolver.query(Uri.parse("content://mms/$id/addr"), arrayOf("address", "type"), null, null, null)?.use { c ->
        generateSequence { if (c.moveToNext()) c.getString(0).orEmpty() to c.getInt(1) else null }.filter { it.first.isNotBlank() && it.first != "insert-address-token" }.toList()
    }.orEmpty()

    /** Die neuesten [limit] Nachrichten, neueste zuerst. */
    fun messages(thread: Long, limit: Int, group: Boolean): List<Msg> {
        fun take(uri: Uri, columns: Array<String>, where: String, order: String, make: (android.database.Cursor) -> Msg) = resolver.query(uri, columns, where, arrayOf("$thread"), order)?.use { c -> generateSequence { if (c.moveToNext()) make(c) else null }.take(limit).toList() }.orEmpty()
        val s = take(Sms.CONTENT_URI, smsColumns, "${Sms.THREAD_ID}=? AND ${Sms.TYPE}<>3", "${Sms.DATE} DESC", ::sms)
        val m = take(mms, mmsColumns, "${Mms.THREAD_ID}=? AND ${Mms.MESSAGE_BOX}<>3 AND ${Mms.MESSAGE_TYPE} IN (128,130,132)", "${Mms.DATE} DESC", ::mms)
        val both = (s + m).sortedByDescending { it.time }.take(limit)
        val full = withParts(both.filter { it.mms }).associateBy { it.id }
        return both.map { x -> if (!x.mms) x else full.getValue(x.id).let { if (group && !it.mine) it.copy(from = addresses(it.id).firstOrNull { a -> a.second == 137 }?.first.orEmpty()) else it } }
    }

    fun search(text: String): List<Msg> {
        val like = "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        val s = resolver.query(Sms.CONTENT_URI, smsColumns, "${Sms.TYPE}<>3 AND ${Sms.BODY} LIKE ? ESCAPE '\\'", arrayOf(like), "${Sms.DATE} DESC")?.use { c -> generateSequence { if (c.moveToNext()) sms(c) else null }.take(100).toList() }.orEmpty()
        val ids = resolver.query(partTable, arrayOf("mid"), "ct='text/plain' AND text LIKE ? ESCAPE '\\'", arrayOf(like), null)?.use { c -> generateSequence { if (c.moveToNext()) c.getLong(0) else null }.take(100).toList() }.orEmpty()
        val m = if (ids.isEmpty()) emptyList() else resolver.query(mms, mmsColumns, "${Mms._ID} IN (${ids.joinToString(",")})", null, null)?.use { c -> generateSequence { if (c.moveToNext()) mms(c) else null }.toList() }.orEmpty()
        return (s + withParts(m)).sortedByDescending { it.time }
    }

    fun thread(addresses: List<String>): Long = Threads.getOrCreateThreadId(context, addresses.toSet())

    // Schreiben

    fun addSms(address: String, text: String, time: Long, box: Int, read: Boolean, sub: Int = -1, sent: Long = 0, status: Int = -1, thread: Long = thread(listOf(address)), center: String? = null): Uri =
        resolver.insert(Sms.CONTENT_URI, ContentValues().apply {
            put(Sms.ADDRESS, address); put(Sms.BODY, text); put(Sms.DATE, time); put(Sms.DATE_SENT, sent); put(Sms.TYPE, box); put(Sms.READ, if (read) 1 else 0); put(Sms.SEEN, if (read) 1 else 0); put(Sms.STATUS, status); put(Sms.THREAD_ID, thread)
            if (sub >= 0) put(Sms.SUBSCRIPTION_ID, sub)
            if (center != null) put(Sms.SERVICE_CENTER, center)
        }) ?: throw IOException("Could not save the message")

    /** [box] wie bei Android: 1 empfangen, 2 gesendet, 4 wird gesendet, 5 fehlgeschlagen. */
    fun addMms(addresses: List<String>, from: String?, time: Long, box: Int, read: Boolean, subject: String, parts: List<MmsPart>, sub: Int = -1, id: String = "", thread: Long = thread(addresses)): Uri {
        val row = resolver.insert(mms, ContentValues().apply {
            put(Mms.THREAD_ID, thread); put(Mms.DATE, time / 1000); put(Mms.MESSAGE_BOX, box); put(Mms.READ, if (read) 1 else 0); put(Mms.SEEN, if (read) 1 else 0); put(Mms.MESSAGE_TYPE, if (box == 1) 132 else 128); put(Mms.MMS_VERSION, 18)
            put(Mms.CONTENT_TYPE, "application/vnd.wap.multipart.related"); if (subject.isNotEmpty()) { put(Mms.SUBJECT, subject); put(Mms.SUBJECT_CHARSET, 106) }
            if (id.isNotEmpty()) put(Mms.MESSAGE_ID, id); if (sub >= 0) put(Mms.SUBSCRIPTION_ID, sub)
        }) ?: throw IOException("Could not save the message")
        val n = ContentUris.parseId(row)
        try {
            parts.forEachIndexed { i, p ->
                val name = p.name.ifEmpty { "part$i" }
                val made = resolver.insert(Uri.parse("content://mms/$n/part"), ContentValues().apply {
                    put(Mms.Part.SEQ, if (p.isLayout) -1 else i); put(Mms.Part.CONTENT_TYPE, p.type); put(Mms.Part.NAME, name); put(Mms.Part.CONTENT_LOCATION, name); put(Mms.Part.CONTENT_ID, "<${p.id.ifEmpty { name }}>")
                    if (p.isText || p.isLayout) { put(Mms.Part.CHARSET, 106); put(Mms.Part.TEXT, p.text) }
                }) ?: throw IOException("Could not save the attachment")
                if (!p.isText && !p.isLayout) (resolver.openOutputStream(made) ?: throw IOException("Could not save the attachment")).use { it.write(p.data) }
            }
            fun address(a: String, type: Int) = resolver.insert(Uri.parse("content://mms/$n/addr"), ContentValues().apply { put(Mms.Addr.ADDRESS, a); put(Mms.Addr.TYPE, type); put(Mms.Addr.CHARSET, 106) })
            address(if (box == 1) from.orEmpty().ifEmpty { addresses[0] } else "insert-address-token", 137)
            addresses.filter { box != 1 || addressKey(it) != addressKey(from.orEmpty().ifEmpty { addresses[0] }) }.forEach { address(it, 151) }
        } catch (e: Exception) { resolver.delete(row, null, null); throw e }
        return row
    }

    /** Ankündigung einer MMS, die noch geladen werden muss. null, wenn sie schon da ist. */
    fun addWaiting(p: MmsPdu, sub: Int): Uri? {
        if (resolver.query(mms, arrayOf(Mms._ID), "${Mms.MESSAGE_TYPE}=130 AND ${Mms.CONTENT_LOCATION}=?", arrayOf(p.location), null)?.use { it.count > 0 } == true) return null
        return resolver.insert(mms, ContentValues().apply {
            put(Mms.THREAD_ID, thread(listOf(p.from))); put(Mms.DATE, System.currentTimeMillis() / 1000); put(Mms.MESSAGE_BOX, 1); put(Mms.READ, 0); put(Mms.SEEN, 0); put(Mms.MESSAGE_TYPE, 130); put(Mms.MMS_VERSION, 18)
            put(Mms.CONTENT_LOCATION, p.location); put(Mms.TRANSACTION_ID, p.transaction); put(Mms.EXPIRY, p.expiry); put(Mms.MESSAGE_SIZE, p.size); if (sub >= 0) put(Mms.SUBSCRIPTION_ID, sub)
        })?.also { resolver.insert(Uri.parse("content://mms/${ContentUris.parseId(it)}/addr"), ContentValues().apply { put(Mms.Addr.ADDRESS, p.from); put(Mms.Addr.TYPE, 137); put(Mms.Addr.CHARSET, 106) }) }
    }

    /** Adresse zum Laden, Kennung und SIM einer wartenden MMS. */
    fun waiting(id: Long): Triple<String, String, Int>? = resolver.query(ContentUris.withAppendedId(mms, id), arrayOf(Mms.CONTENT_LOCATION, Mms.TRANSACTION_ID, Mms.SUBSCRIPTION_ID), "${Mms.MESSAGE_TYPE}=130", null, null)?.use { c -> if (c.moveToFirst()) Triple(c.getString(0).orEmpty(), c.getString(1).orEmpty(), c.getInt(2)) else null }

    fun smsState(uri: Uri, box: Int? = null, status: Int? = null, where: String? = null) = resolver.update(uri, ContentValues().apply { if (box != null) put(Sms.TYPE, box); if (status != null) put(Sms.STATUS, status) }, where, null)
    fun mmsState(uri: Uri, box: Int, id: String = "") = resolver.update(uri, ContentValues().apply { put(Mms.MESSAGE_BOX, box); if (id.isNotEmpty()) put(Mms.MESSAGE_ID, id) }, null, null)
    /** Mailadressen der Kontakte, je eine. */
    fun mails(contacts: List<Long>): List<String> = contacts.distinct().mapNotNull { id ->
        runCatching { resolver.query(Email.CONTENT_URI, arrayOf(Email.ADDRESS), "contact_id=$id", null, "is_super_primary DESC, is_primary DESC")?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()?.takeIf { '@' in it }
    }
    fun remove(uri: Uri) = resolver.delete(uri, null, null)

    fun read(thread: Long) {
        val v = ContentValues().apply { put("read", 1); put("seen", 1) }
        resolver.update(Sms.CONTENT_URI, v, "thread_id=$thread AND read=0", null)
        resolver.update(mms, v, "thread_id=$thread AND read=0", null)
    }
    fun unread(m: Msg) { resolver.update(uri(m), ContentValues().apply { put("read", 0) }, null, null) }

    /** Was beim Beenden mitten im Senden hängen blieb. */
    fun unstick() {
        val old = System.currentTimeMillis() - 3_600_000
        resolver.update(Sms.CONTENT_URI, ContentValues().apply { put(Sms.TYPE, 5) }, "${Sms.TYPE} IN (4,6) AND ${Sms.DATE}<$old", null)
        resolver.update(mms, ContentValues().apply { put(Mms.MESSAGE_BOX, 5) }, "${Mms.MESSAGE_BOX}=4 AND ${Mms.DATE}<${old / 1000}", null)
    }

    // Sichern

    private fun bytes(id: Long): ByteArray? = runCatching { resolver.openInputStream(partUri(id))?.use { it.readBytes() } }.getOrNull()

    fun save(m: Msg, addresses: List<String>): Saved {
        if (!m.mms) return Saved(listOf(m.from.ifEmpty { addresses.firstOrNull().orEmpty() }), m.time, m.mine, m.text, m.read, m.state == State.FAILED, if (m.state == State.DELIVERED) 0 else -1)
        val from = if (m.mine) "" else this.addresses(m.id).firstOrNull { it.second == 137 }?.first ?: addresses.firstOrNull().orEmpty()
        val parts = (if (m.text.isNotEmpty()) listOf(SavedPart("text/plain", "text.txt", m.text, null)) else emptyList()) + m.files.map { SavedPart(it.type, it.name, null, bytes(it.id) ?: throw IOException("An attachment can't be read")) }
        return Saved(addresses, m.time, m.mine, m.text, m.read, m.state == State.FAILED, mms = true, from = from, subject = m.subject, parts = parts)
    }

    fun restore(s: Saved, read: Boolean = s.read) {
        val box = if (!s.mine) 1 else if (s.failed) 5 else 2
        if (!s.mms) addSms(s.addresses[0], s.text, s.time, box, read, sent = s.sent, status = s.status)
        else addMms(s.addresses, s.from.ifEmpty { null }, s.time, box, read, s.subject, s.parts.map { p -> MmsPart(p.type, p.name, p.data ?: p.text.orEmpty().toByteArray()) })
    }

    /** Alle Nachrichten nacheinander, damit nie mehr als ein Bild im Speicher liegt. Wartende MMS fehlen. */
    fun each(chats: List<Chat>, work: (Saved) -> Unit) {
        val who = chats.associate { it.thread to it.addresses }
        resolver.query(Sms.CONTENT_URI, smsColumns, "${Sms.TYPE}<>3", null, Sms.DATE)?.use { c -> while (c.moveToNext()) { val m = sms(c); work(save(m, who[m.thread].orEmpty())) } }
        val list = resolver.query(mms, mmsColumns, "${Mms.MESSAGE_BOX}<>3 AND ${Mms.MESSAGE_TYPE} IN (128,132)", null, Mms.DATE)?.use { c -> generateSequence { if (c.moveToNext()) mms(c) else null }.toList() }.orEmpty()
        withParts(list).forEach { m -> who[m.thread]?.let { a -> runCatching { save(m, a) }.onSuccess(work) } }
    }

    /** Zum Vergleichen beim Import. */
    fun known(chats: List<Chat>): HashSet<String> {
        val who = chats.associate { it.thread to it.addresses }
        val out = HashSet<String>()
        resolver.query(Sms.CONTENT_URI, smsColumns, null, null, null)?.use { c -> while (c.moveToNext()) { val m = sms(c); out += Saved(listOf(m.from), m.time, m.mine, m.text).same } }
        resolver.query(mms, mmsColumns, null, null, null)?.use { c -> while (c.moveToNext()) { val m = mms(c); out += Saved(who[m.thread].orEmpty(), m.time, m.mine, "", mms = true).same } }
        return out
    }

    // Kontakte und Sperren

    fun people(): List<Who> = resolver.query(Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME_PRIMARY, Phone.PHOTO_URI, Phone.NUMBER, Phone.TYPE, Phone.LABEL, Phone.CONTACT_ID, Phone.LOOKUP_KEY), null, null, Phone.SORT_KEY_PRIMARY)?.use { c ->
        generateSequence { if (c.moveToNext()) c else null }.map { Who(it.getString(0).orEmpty(), it.getString(1), it.getString(2).orEmpty(), Phone.getTypeLabel(context.resources, it.getInt(3), it.getString(4)).toString(), it.getLong(5), it.getString(6).orEmpty()) }
            .filter { it.number.isNotBlank() }.distinctBy { it.contact to numberKey(it.number) }.toList()
    }.orEmpty()

    /** Die Sperrliste von Android. NFD Phone benutzt dieselbe. Gesperrte SMS wirft schon das System weg. */
    fun blocked(): List<String> = resolver.query(BlockedNumbers.CONTENT_URI, arrayOf(BlockedNumbers.COLUMN_ORIGINAL_NUMBER), null, null, "${BlockedNumbers.COLUMN_ID} DESC")?.use { c -> generateSequence { if (c.moveToNext()) c.getString(0).orEmpty() else null }.toList() }.orEmpty()
    fun block(number: String) { resolver.insert(BlockedNumbers.CONTENT_URI, ContentValues().apply { put(BlockedNumbers.COLUMN_ORIGINAL_NUMBER, number) }) }
    fun unblock(number: String) { resolver.delete(BlockedNumbers.CONTENT_URI, "${BlockedNumbers.COLUMN_ORIGINAL_NUMBER}=?", arrayOf(number)) }
}
