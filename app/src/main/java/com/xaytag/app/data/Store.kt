package com.xaytag.app.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.xaytag.app.core.*
import java.io.File
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*

const val DAY_MS = 86_400_000L
private const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
private val BACKUP = Regex("NFD Messages \\d{4}-\\d\\d-\\d\\d\\.xml")
private const val KEEP = 7

/** Gespräche, Kontakte und Einstellungen. Nur vom Hauptthread benutzen, gelesen und geschrieben wird im Hintergrund. */
class Store(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val disk = Dispatchers.IO.limitedParallelism(1)
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val db = Database(context)
    private val trashDir = File(context.filesDir, "trash")
    val box = Mailbox(context)
    val ready = CompletableDeferred<Unit>()
    var onChanged: () -> Unit = {}
    var onError: (String) -> Unit = {}

    /** null, solange noch geladen wird. */
    var chats by mutableStateOf<List<Chat>?>(null); private set
    var codes by mutableStateOf<List<Code>>(emptyList()); private set
    private var count = 0
    /** Zählt hoch, wenn sich im Speicher etwas geändert hat, damit offene Gespräche neu laden. */
    var version by mutableStateOf(0); private set
    var people by mutableStateOf<List<Who>>(emptyList()); private set
    private var byNumber by mutableStateOf<Map<String, Who>>(emptyMap())
    var flags by mutableStateOf<Map<String, Flags>>(emptyMap()); private set
    var planned by mutableStateOf<List<Planned>>(emptyList()); private set
    var reminders by mutableStateOf<List<Reminder>>(emptyList()); private set
    var trash by mutableStateOf<List<Gone>>(emptyList()); private set
    var blocked by mutableStateOf<List<String>>(emptyList()); private set
    var sims by mutableStateOf<List<SubscriptionInfo>>(emptyList()); private set

    var accents by mutableStateOf(prefs.getBoolean("accents", true)); private set
    var startView by mutableStateOf(prefs.getString("start", "chats")!!); private set
    var reports by mutableStateOf(prefs.getBoolean("reports", true)); private set
    var groupMms by mutableStateOf(prefs.getBoolean("groupMms", true)); private set
    /** Aus: Bilder gehen über WhatsApp oder Mail, und Gruppen bekommen einzelne SMS. So wird nie eine MMS gesendet. */
    var sendMms by mutableStateOf(prefs.getBoolean("sendMms", false)); private set
    /** Ob eine Gruppe wirklich als Gruppe schreibt. Das geht nur mit MMS. */
    val asGroup get() = sendMms && groupMms
    var autoLoad by mutableStateOf(prefs.getBoolean("autoLoad", true)); private set
    var quietServices by mutableStateOf(prefs.getBoolean("quietServices", false)); private set
    var trashDays by mutableStateOf(prefs.getInt("trashDays", 30)); private set
    var backupFolder by mutableStateOf(prefs.getString("backup", null)?.let(Uri::parse)); private set
    var lastBackup by mutableStateOf(prefs.getLong("lastBackup", 0)); private set
    var backupError by mutableStateOf<String?>(null); private set
    var backingUp by mutableStateOf(false); private set

    fun may(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    val isDefault get() = context.getSystemService(android.app.role.RoleManager::class.java).isRoleHeld(android.app.role.RoleManager.ROLE_SMS)

    init {
        scope.launch {
            val old = System.currentTimeMillis()
            withContext(disk) { flags = db.flags(); planned = db.planned(); reminders = db.reminders(); trash = db.trash(); if (isDefault) runCatching { box.unstick() } }
            if (trashDays > 0) deleteForever(trash.filter { it.time < old - trashDays * DAY_MS })
            loadPeople(); reload()
            ready.complete(Unit)
            onChanged()
        }
    }

    // Laden

    private val watched = HashSet<Uri>()
    private val waiting = HashMap<Uri, Job>()
    private fun watch(uri: Uri, load: suspend () -> Unit) {
        if (uri in watched) return
        runCatching {
            context.contentResolver.registerContentObserver(uri, true, object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(self: Boolean) { waiting[uri]?.cancel(); waiting[uri] = scope.launch { delay(250); load() } }
            })
            watched += uri
        }
    }

    private suspend fun loadPeople() {
        if (!may(Manifest.permission.READ_CONTACTS)) return
        watch(ContactsContract.AUTHORITY_URI, ::loadPeople)
        val list = withContext(Dispatchers.IO) { runCatching { box.people() }.onFailure { android.util.Log.e("NFD", "Kontakte", it) }.getOrNull() } ?: return
        if (list != people) { byNumber = HashMap<String, Who>().also { m -> list.forEach { m.putIfAbsent(numberKey(it.number), it) } }; people = list; if (ready.isCompleted) onChanged() }
    }

    suspend fun reload() {
        if (!may(Manifest.permission.READ_SMS)) { chats = null; return }
        watch(Telephony.MmsSms.CONTENT_URI, ::reload)
        val o = withContext(Dispatchers.IO) { runCatching { box.overview().also { o -> o.chats.forEach { c -> c.addresses.forEach(::pretty) } } }.onFailure { android.util.Log.e("NFD", "Nachrichten", it) }.getOrNull() } ?: return
        chats = o.chats; codes = o.codes; count = o.count
        version++
        if (ready.isCompleted) onChanged()
    }

    /** Beim Öffnen der App und nach neuen Berechtigungen. */
    fun refresh() {
        scope.launch {
            if (!ready.isCompleted) return@launch
            sims = if (may(Manifest.permission.READ_PHONE_STATE)) runCatching { context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList.orEmpty() }.getOrDefault(emptyList()) else emptyList()
            loadPeople(); reload(); loadBlocked()
        }
    }
    private suspend fun loadBlocked() { blocked = withContext(Dispatchers.IO) { runCatching { box.blocked() }.getOrDefault(emptyList()) } }

    fun chat(key: String): Chat? = chats?.firstOrNull { it.key == key }
    fun flag(key: String): Flags = flags[key] ?: Flags()
    fun who(address: String): Who? = if (address.any { it.isLetter() }) null else byNumber[numberKey(address)]
    /** Dienste sind Kurznummern und Kennungen, die nicht in den Kontakten stehen. Von Hand geht es auch. */
    fun service(addresses: List<String>): Boolean = when (flag(chatKey(addresses)).kind) { "chat" -> false; "service" -> true; else -> addresses.size == 1 && isService(addresses[0]) && who(addresses[0]) == null }

    private val country = context.getSystemService(TelephonyManager::class.java).let { t -> listOf(runCatching { t?.networkCountryIso }.getOrNull(), runCatching { t?.simCountryIso }.getOrNull(), Locale.getDefault().country).firstOrNull { !it.isNullOrBlank() }?.uppercase(Locale.ROOT) ?: "PY" }
    private val formatted = ConcurrentHashMap<String, String>()
    /** Nummer für WhatsApp: mit Land, ohne Plus. */
    fun international(address: String): String? = PhoneNumberUtils.formatNumberToE164(address, country)?.removePrefix("+")
    fun pretty(address: String): String = if (address.isBlank()) "Unknown sender" else formatted.getOrPut(address) { if (!canReply(address) || '@' in address || digits(address).length < 7) address else PhoneNumberUtils.formatNumber(address, country) ?: address }
    fun nameOf(address: String): String = who(address)?.name ?: pretty(address)
    fun title(addresses: List<String>): String = if (addresses.size == 1) nameOf(addresses[0]) else addresses.joinToString(", ") { nameOf(it).substringBefore(' ').ifEmpty { nameOf(it) } }
    fun sim(sub: Int): SubscriptionInfo? = sims.firstOrNull { it.subscriptionId == sub }

    // Ändern

    fun setFlags(keys: Collection<String>, change: (Flags) -> Flags) {
        val now = flags.toMutableMap()
        keys.forEach { now[it] = change(now[it] ?: Flags()) }
        flags = now
        val rows = keys.map { it to now.getValue(it) }
        scope.launch(disk) { rows.forEach { (k, f) -> db.put(k, f) } }
        onChanged()
    }

    fun draft(key: String, text: String) { if (flag(key).draft != text) setFlags(listOf(key)) { it.copy(draft = text) } }

    fun read(list: List<Chat>) {
        val ids = list.filter { it.unread > 0 }.mapTo(HashSet()) { it.thread }
        if (ids.isEmpty()) return
        chats = chats?.map { if (it.thread in ids) it.copy(unread = 0) else it }
        onChanged()
        scope.launch(disk) { runCatching { ids.forEach(box::read) } }
    }
    fun unread(list: List<Chat>) { scope.launch(disk) { runCatching { list.filter { it.unread == 0 && !it.last.mine }.forEach { box.unread(it.last) } } } }

    fun block(addresses: List<String>, on: Boolean) {
        scope.launch {
            withContext(disk) { runCatching { addresses.forEach { a -> if (on) box.block(a) else blocked.filter { addressKey(it) == addressKey(a) }.forEach(box::unblock) } } }.onFailure { onError("Only the message app can block numbers") }
            loadBlocked()
        }
    }
    fun isBlocked(address: String) = addressKey(address).let { k -> blocked.any { addressKey(it) == k } }

    // Papierkorb. Der Inhalt liegt im selben Format wie die Sicherung in einer eigenen Datei.

    suspend fun delete(title: String, sub: String, list: List<Pair<Msg, List<String>>>): Gone? {
        val g = Gone(UUID.randomUUID().toString(), title, sub, System.currentTimeMillis())
        return try {
            withContext(disk) {
                trashDir.mkdirs()
                val file = File(trashDir, "${g.id}.xml")
                // Wartende MMS bestehen nur aus einer Adresse und lassen sich nicht aufheben.
                val keep = list.filter { it.first.state != State.WAITING }
                file.bufferedWriter().use { w -> SmsXmlWriter(w).run { start(keep.size); keep.forEach { (m, a) -> add(box.save(m, a)) }; end() } }
                var n = 0
                file.bufferedReader().use { r -> n = readSmsXml(r) {} }
                if (n != keep.size) { file.delete(); throw java.io.IOException("This can't be saved to the trash, so it was not deleted") }
                db.put(g)
                list.forEach { box.remove(box.uri(it.first)) }
            }
            trash = listOf(g) + trash
            reload()
            g
        } catch (e: Exception) { android.util.Log.e("NFD", "Löschen", e); onError(e.message ?: "This can't be deleted"); reload(); null }
    }

    suspend fun delete(list: List<Chat>): Gone? {
        val all = withContext(Dispatchers.IO) { list.map { c -> c to box.messages(c.thread, Int.MAX_VALUE, false) } }
        val n = all.sumOf { it.second.size }
        val gone = delete(if (list.size == 1) title(list[0].addresses) else plural(list.size, "chat"), plural(n, "message"), all.flatMap { (c, l) -> l.map { it to c.addresses } })
        if (gone != null) setFlags(list.map { it.key }) { it.copy(pinned = false, archived = false) }
        return gone
    }

    suspend fun restore(list: List<Gone>) {
        withContext(disk) {
            list.forEach { g ->
                runCatching {
                    val file = File(trashDir, "${g.id}.xml")
                    file.bufferedReader().use { r -> readSmsXml(r) { box.restore(it, true) } }
                    file.delete(); db.remove("trash", g.id)
                }.onSuccess { withContext(Dispatchers.Main) { trash = trash - g } }.onFailure { android.util.Log.e("NFD", "Zurückholen", it); withContext(Dispatchers.Main) { onError("Not everything could be restored. The rest is still in the trash.") } }
            }
        }
        reload()
    }

    fun deleteForever(list: List<Gone>) { trash = trash - list.toSet(); scope.launch(disk) { list.forEach { File(trashDir, "${it.id}.xml").delete(); db.remove("trash", it.id) } } }

    /** Warum etwas nicht gesendet wurde, für die Anzeige unter der Nachricht. */
    var reasons by mutableStateOf(context.getSharedPreferences("reasons", Context.MODE_PRIVATE).all.mapValues { "${it.value}" }); private set
    fun reason(key: String, text: String?) {
        // Nur die neuesten, sonst wächst es für immer.
        reasons = (if (text == null) reasons - key else reasons + (key to text)).let { m -> if (m.size > 100) m.entries.toList().takeLast(50).associate { it.toPair() } else m }
        val now = reasons
        context.getSharedPreferences("reasons", Context.MODE_PRIVATE).edit { clear(); now.forEach { (k, v) -> putString(k, v) } }
    }

    // Später senden und erinnern

    fun plan(p: Planned) { planned = (planned.filter { it.id != p.id } + p).sortedBy { it.time }; scope.launch(disk) { db.put(p) }; onChanged() }
    fun unplan(p: Planned) { planned = planned.filter { it.id != p.id }; scope.launch(disk) { db.remove("planned", p.id) }; onChanged() }
    fun remind(r: Reminder) { reminders = (reminders.filter { it.id != r.id } + r).sortedBy { if (it.time == 0L) Long.MIN_VALUE else it.time }; scope.launch(disk) { db.put(r) }; onChanged() }
    fun reminded(r: Reminder) { reminders = reminders.filter { it.id != r.id }; scope.launch(disk) { db.remove("reminders", r.id) }; onChanged() }
    suspend fun flush() = withContext(disk) {}

    // Einstellungen

    fun showAccents(on: Boolean) { accents = on; prefs.edit { putBoolean("accents", on) }; onChanged() }
    fun startWith(view: String) { startView = view; prefs.edit { putString("start", view) } }
    var lastView: String
        get() = prefs.getString("lastView", "chats")!!
        set(v) = prefs.edit { putString("lastView", v) }
    fun askReports(on: Boolean) { reports = on; prefs.edit { putBoolean("reports", on) } }
    fun useMms(on: Boolean) { sendMms = on; prefs.edit { putBoolean("sendMms", on) } }
    fun useGroupMms(on: Boolean) { groupMms = on; prefs.edit { putBoolean("groupMms", on) } }
    fun loadAlone(on: Boolean) { autoLoad = on; prefs.edit { putBoolean("autoLoad", on) } }
    fun hushServices(on: Boolean) { quietServices = on; prefs.edit { putBoolean("quietServices", on) } }
    fun keepTrash(days: Int) { trashDays = days; prefs.edit { putInt("trashDays", days) } }

    // Sicherung

    fun chooseBackup(uri: Uri?) {
        val old = backupFolder
        if (uri != null) runCatching { context.contentResolver.takePersistableUriPermission(uri, READ_WRITE) }
        if (old != null && old != uri) runCatching { context.contentResolver.releasePersistableUriPermission(old, READ_WRITE) }
        backupFolder = uri; backupError = null; lastBackup = 0
        prefs.edit { putString("backup", uri?.toString()); putLong("lastBackup", 0) }
        backup(true)
    }

    /** Höchstens einmal am Tag von selbst, denn mit Bildern dauert es. Auch wenn die App nie geöffnet wird, eine neue SMS reicht. */
    fun backup(force: Boolean = false) {
        val folder = backupFolder ?: return
        val list = chats ?: return
        val today = LocalDate.now().toString()
        val now = "$count ${list.firstOrNull()?.last?.time}"
        if (backingUp || list.isEmpty() || !force && (prefs.getString("backupDay", "") == today || prefs.getString("backupState", "") == now)) return
        backingUp = true
        val time = System.currentTimeMillis()
        scope.launch {
            backupError = withContext(Dispatchers.IO) {
                try {
                    // Erst hier fertig schreiben, damit im Ordner nie eine halbe Datei liegt.
                    val temp = File(context.cacheDir, "backup.xml")
                    temp.bufferedWriter().use { w -> SmsXmlWriter(w).run { start(count); box.each(list) { add(it) }; end() } }
                    val tree = SafTree(context, folder)
                    tree.store(listOf("NFD Messages $today.xml")) { o -> temp.inputStream().use { it.copyTo(o) } }
                    temp.delete()
                    tree.list(emptyList()).filter { !it.dir && BACKUP.matches(it.name) }.map { it.name }.sortedDescending().drop(KEEP).forEach { tree.delete(listOf(it)) }
                    null
                } catch (e: Exception) { android.util.Log.e("NFD", "Sicherung", e); e.message ?: "The backup folder can't be written" }
            }
            backingUp = false
            if (backupError == null) { lastBackup = time; prefs.edit { putLong("lastBackup", time); putString("backupDay", today); putString("backupState", now) } }
        }
    }

    suspend fun import(uri: Uri): String {
        var new = 0; var known = 0; var failed = 0
        withContext(disk) {
            val seen = box.known(chats.orEmpty())
            (context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("This file can't be read")).bufferedReader().use { r ->
                readSmsXml(r) { s -> if (!seen.add(s.same)) known++ else runCatching { box.restore(s, true) }.onSuccess { new++ }.onFailure { failed++; if (failed < 3) android.util.Log.e("NFD", "Import", it) } }
            }
        }
        reload()
        if (new + known + failed == 0) return "There are no messages in this file"
        return listOfNotNull(if (new == 0) "Nothing new" else "${plural(new, "message")} added", known.takeIf { it > 0 }?.let { "$it already here" }, failed.takeIf { it > 0 }?.let { "$it could not be added" }).joinToString(", ")
    }
}

fun plural(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"
