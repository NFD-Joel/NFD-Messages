package com.xaytag.app.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.compose.runtime.*
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xaytag.app.App
import com.xaytag.app.R
import com.xaytag.app.core.*
import com.xaytag.app.core.State
import com.xaytag.app.data.*
import com.xaytag.app.sms.ActionReceiver
import com.xaytag.app.sms.Outgoing
import com.xaytag.app.sms.Sender
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Tab(val id: String, val label: String, val icon: Int) {
    CHATS("chats", "Chats", R.drawable.message), SERVICES("services", "Services", R.drawable.service), SCHEDULED("scheduled", "Scheduled", R.drawable.clock), ARCHIVE("archive", "Archive", R.drawable.archive)
}

sealed interface Screen {
    /** Ein Gespräch mit allem, was gerade getippt wird. */
    class Talk(val addresses: List<String>, text: String = "", files: List<Outgoing> = emptyList()) : Screen {
        val key = chatKey(addresses)
        var messages by mutableStateOf<List<Msg>?>(null)
        var limit by mutableIntStateOf(60)
        var text by mutableStateOf(text)
        var files by mutableStateOf(files)
        var sub by mutableIntStateOf(-1)
        var working by mutableStateOf(false)
    }
    /** Empfänger wählen. [text] und [files] kommen vom Weiterleiten oder Teilen. [insert]: nur einen Kontakt in den Text einfügen. */
    class New(val text: String = "", val files: List<Outgoing> = emptyList(), val insert: Talk? = null) : Screen
    data class Info(val addresses: List<String>) : Screen
    data class Picture(val file: Attachment) : Screen
    data object Search : Screen
    data object Blocked : Screen
    data object Trash : Screen
    data object Settings : Screen
}

class Message(val text: String, val action: String = "Undo", val undo: (() -> Unit)? = null)

class MsgModel(application: Application) : AndroidViewModel(application) {
    private val app = application as App
    val store = app.store
    var tab by mutableStateOf(Tab.entries.firstOrNull { it.id == if (store.startView == "last") store.lastView else store.startView } ?: Tab.CHATS); private set
    val stack = mutableStateListOf<Screen>()
    val screen: Screen? get() = stack.lastOrNull()
    var message by mutableStateOf<Message?>(null)
    var selected by mutableStateOf<Set<String>>(emptySet())
    var query by mutableStateOf("")
    var found by mutableStateOf<List<Msg>?>(null)
    var checked by mutableIntStateOf(0); private set
    var busy by mutableStateOf<String?>(null); private set
    var importing by mutableStateOf<Uri?>(null)
    /** Zeitpunkt wählen. null im zweiten Teil: noch die Vorschläge. */
    var pickTime by mutableStateOf<Pair<String, (Long) -> Unit>?>(null)
    private var visible = false

    val isDefault: Boolean get() { checked; return store.isDefault }

    init { store.onError = { message = Message(it) } }

    fun started() { checked++; visible = true; store.refresh(); app.notifier.plan(); opened() }
    fun stopped() { visible = false; (screen as? Screen.Talk)?.let { store.draft(it.key, it.text) }; opened() }
    /** Sagt den Benachrichtigungen, welches Gespräch man gerade sieht. */
    private fun opened() { app.notifier.open = (screen as? Screen.Talk)?.key?.takeIf { visible } }

    fun show(t: Tab) { selected = emptySet(); tab = t; store.lastView = t.id }
    fun open(s: Screen) { leave(); selected = emptySet(); stack += s; opened() }
    private fun leave() { (screen as? Screen.Talk)?.let { store.draft(it.key, it.text) } }
    fun back() {
        if (stack.isEmpty()) return
        leave()
        selected = emptySet()
        if (stack.removeLastOrNull() == Screen.Search) { query = ""; found = null }
        opened()
    }
    /** Von außen, aus dem Widget oder einer Benachrichtigung. */
    fun fresh(work: () -> Unit) { leave(); stack.clear(); selected = emptySet(); work(); opened() }

    fun talk(addresses: List<String>, text: String? = null, files: List<Outgoing> = emptyList()) {
        val key = chatKey(addresses)
        // Dieselbe Nummer anders geschrieben landet im vorhandenen Gespräch.
        val known = store.chat(key)
        val t = Screen.Talk(known?.addresses ?: addresses, text ?: store.flag(key).draft, files)
        t.sub = known?.last?.sub?.takeIf { s -> store.sims.any { it.subscriptionId == s } } ?: -1
        stack.removeAll { it is Screen.New || it is Screen.Talk && it.key == key }
        open(t)
    }

    suspend fun load(t: Screen.Talk) {
        val chat = store.chat(t.key)
        t.messages = if (chat == null) emptyList() else withContext(Dispatchers.IO) { runCatching { store.box.messages(chat.thread, t.limit, t.addresses.size > 1) }.getOrNull() } ?: t.messages
        if (visible && screen === t && chat != null && chat.unread > 0) store.read(listOf(chat))
    }

    // Senden

    private fun able(): Boolean { if (!store.isDefault) message = Message("Make NFD Messages your message app first"); return store.isDefault }

    fun send(t: Screen.Talk) {
        val text = t.text.trim(); val files = t.files
        if (text.isEmpty() && files.isEmpty() || t.working || !able()) return
        t.text = ""; t.files = emptyList()
        store.draft(t.key, "")
        t.working = true
        viewModelScope.launch {
            val ok = runCatching { Sender.send(app, t.addresses, text, files, t.sub) }.onFailure { android.util.Log.e("NFD", "Senden", it); t.text = text; t.files = files }.getOrDefault(false)
            t.working = false
            if (store.flag(t.key).archived) store.setFlags(listOf(t.key)) { it.copy(archived = false) }
            store.reload()
            if (!ok) message = Message("Not sent. Check your SIM card and the network.")
        }
    }

    fun again(t: Screen.Talk, m: Msg) {
        if (!able()) return
        viewModelScope.launch {
            val files = withContext(Dispatchers.IO) { outgoing(m) }
            withContext(Dispatchers.IO) { store.box.remove(store.box.uri(m)) }
            Sender.send(app, t.addresses, m.text, files, m.sub)
            store.reload()
        }
    }

    fun download(m: Msg) {
        if (Sender.load(app, store.box.uri(m))) message = Message("Loading. This needs mobile data.") else message = Message("This message can't be loaded")
    }

    fun schedule(t: Screen.Talk) {
        val text = t.text.trim()
        if (t.files.isNotEmpty()) { message = Message("Messages with pictures can't be scheduled"); return }
        if (text.isEmpty()) return
        pickTime = "Send later" to { time -> val p = Planned(UUID.randomUUID().toString(), t.addresses, text, time, t.sub); t.text = ""; store.draft(t.key, ""); store.plan(p); message = Message("Will be sent ${dayTime(app, time)}") { store.unplan(p); t.text = text } }
    }
    fun sendNow(p: Planned) { if (!able()) return; store.unplan(p); viewModelScope.launch { val ok = Sender.send(app, p.addresses, p.text, sub = p.sub); store.reload(); message = Message(if (ok) "Sent" else "Not sent. Check your SIM card and the network.") } }
    fun change(p: Planned) { pickTime = "Send later" to { time -> store.plan(p.copy(time = time, missed = false)); message = Message("Will be sent ${dayTime(app, time)}") { store.plan(p) } } }
    fun drop(p: Planned) { store.unplan(p); message = Message("Deleted") { store.plan(p) } }

    fun attach(t: Screen.Talk, uris: List<Uri>) {
        t.working = true
        viewModelScope.launch {
            val room = Sender.maxSize(app, t.sub) - 12_000 - t.files.sumOf { it.data.size }
            val made = withContext(Dispatchers.IO) { runCatching { uris.mapIndexed { i, u -> Pictures.shrink(app, u, room / uris.size, "photo${System.currentTimeMillis() % 100000}$i") } } }
            made.onSuccess { t.files = t.files + it }.onFailure { android.util.Log.e("NFD", "Bild", it); message = Message(it.message ?: "This picture can't be sent") }
            t.working = false
        }
    }

    /** Ein geteiltes Bild. Wie klein es werden muss, hängt vom Netz ab. */
    fun shared(text: String, uri: Uri) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { Pictures.shrink(app, uri, Sender.maxSize(app, -1) - 12_000, "photo") } }
                .onSuccess { f -> fresh { open(Screen.New(text, listOf(f))) } }.onFailure { message = Message("This picture can't be sent") }
        }
    }

    private fun outgoing(m: Msg) = m.files.map { f -> Outgoing(f.type, f.name, app.contentResolver.openInputStream(store.box.partUri(f.id))!!.use { it.readBytes() }) }

    // Auswahl

    fun pin(list: List<Chat>) = flag(list, list.any { !store.flag(it.key).pinned }, "Pinned", "Unpinned", { it.pinned }) { f, on -> f.copy(pinned = on) }
    fun archive(list: List<Chat>) = flag(list, list.any { !store.flag(it.key).archived }, "Archived", "Moved back", { it.archived }) { f, on -> f.copy(archived = on) }
    private fun flag(list: List<Chat>, on: Boolean, yes: String, no: String, now: (Flags) -> Boolean, change: (Flags, Boolean) -> Flags) {
        val keys = list.map { it.key }.filter { now(store.flag(it)) != on }
        selected = emptySet()
        store.setFlags(keys) { change(it, on) }
        message = Message(if (on) yes else no) { store.setFlags(keys) { change(it, !on) } }
    }
    fun read(list: List<Chat>) { selected = emptySet(); if (list.any { it.unread > 0 }) store.read(list) else store.unread(list) }

    fun delete(list: List<Chat>) {
        if (list.isEmpty() || busy != null || !able()) return
        selected = emptySet(); busy = "Deleting…"
        viewModelScope.launch {
            val before = store.flags
            val gone = store.delete(list)
            busy = null
            if (gone == null) return@launch
            val keys = list.mapTo(HashSet()) { it.key }
            stack.removeAll { it is Screen.Talk && it.key in keys || it is Screen.Info && chatKey(it.addresses) in keys }
            opened()
            message = Message("${gone.title} moved to trash") { viewModelScope.launch { store.restore(listOf(gone)); keys.forEach { k -> before[k]?.let { old -> store.setFlags(listOf(k)) { old } } } } }
        }
    }

    fun delete(t: Screen.Talk, list: List<Msg>) {
        if (list.isEmpty() || !able()) return
        selected = emptySet()
        viewModelScope.launch {
            val gone = store.delete(store.title(t.addresses), if (list.size == 1) list[0].shown.take(80) else plural(list.size, "message"), list.map { it to t.addresses }) ?: return@launch
            message = Message(if (list.size == 1) "Message deleted" else "${list.size} messages deleted") { viewModelScope.launch { store.restore(listOf(gone)) } }
        }
    }

    fun forward(list: List<Msg>) {
        viewModelScope.launch { val files = withContext(Dispatchers.IO) { runCatching { list.flatMap(::outgoing) }.getOrDefault(emptyList()) }; open(Screen.New(list.map { it.text }.filter { it.isNotBlank() }.joinToString("\n"), files)) }
    }

    fun remind(addresses: List<String>, m: Msg) {
        selected = emptySet()
        pickTime = "Remind me" to { time -> val r = Reminder(UUID.randomUUID().toString(), addresses, m.shown.take(300), time); store.remind(r); message = Message("Reminder set: ${dayTime(app, time)}") { store.reminded(r) } }
    }
    fun done(r: Reminder) { store.reminded(r); message = Message("Done") { store.remind(r) } }

    fun block(addresses: List<String>) {
        if (!able()) return
        val on = !addresses.all(store::isBlocked)
        store.block(addresses, on)
        message = Message(if (on) "Blocked for calls and messages" else "Unblocked") { store.block(addresses, !on) }
    }

    fun search() {
        val q = query.trim()
        if (q.length < 2) { found = null; return }
        viewModelScope.launch { val r = withContext(Dispatchers.IO) { runCatching { store.box.search(q) }.getOrDefault(emptyList()) }; if (query.trim() == q) found = r }
    }

    // Nach außen

    fun start(intent: Intent, missing: String) { runCatching { app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { message = Message(missing) } }
    fun call(address: String) = start(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", address, null)), "There is no app for calls")
    fun contact(w: Who) = start(Intent(Intent.ACTION_VIEW).setDataAndType(ContactsContract.Contacts.getLookupUri(w.contact, w.key), ContactsContract.Contacts.CONTENT_ITEM_TYPE), "There is no app for contacts")
    fun addContact(address: String) = start(Intent(Intent.ACTION_INSERT_OR_EDIT).setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE).putExtra(ContactsContract.Intents.Insert.PHONE, address), "There is no app for contacts")
    fun link(l: TextLink) = when (l.kind) {
        LinkKind.WEB -> start(Intent(Intent.ACTION_VIEW, Uri.parse(l.target)).addCategory(Intent.CATEGORY_BROWSABLE), "There is no browser")
        LinkKind.MAIL -> start(Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", l.target, null)), "There is no app for mail")
        LinkKind.PHONE -> call(l.target)
        LinkKind.PLACE -> start(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(l.target)}")), "There is no app for maps")
    }
    fun copy(text: String) { app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Message", text)); if (android.os.Build.VERSION.SDK_INT < 33) message = Message("Copied") }
    fun copyCode(code: String) { ActionReceiver.copyCode(app, code); message = Message("Code copied") }

    private suspend fun export(f: Attachment): Uri = withContext(Dispatchers.IO) {
        val end = f.name.substringAfterLast('.', "").takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) } ?: android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(f.type) ?: "bin"
        val dir = File(app.cacheDir, "open").apply { mkdirs(); listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > DAY_MS }?.forEach { it.delete() } }
        val file = File(dir, "message-${f.id}.$end")
        app.contentResolver.openInputStream(store.box.partUri(f.id))!!.use { i -> file.outputStream().use { i.copyTo(it) } }
        FileProvider.getUriForFile(app, app.packageName + ".files", file)
    }
    fun openFile(f: Attachment) {
        viewModelScope.launch { runCatching { export(f) }.onSuccess { start(Intent(Intent.ACTION_VIEW).setDataAndType(it, f.type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "There is no app for this file") }.onFailure { message = Message("This file can't be opened") } }
    }
    fun share(f: Attachment) {
        viewModelScope.launch { runCatching { export(f) }.onSuccess { u -> start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(f.type).putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri("", u) }, null), "Nothing to share with") }.onFailure { message = Message("This file can't be shared") } }
    }
    fun savePicture(f: Attachment) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val u = app.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, "Message ${f.id}"); put(MediaStore.MediaColumns.MIME_TYPE, f.type); put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Messages") })!!
                    app.contentResolver.openOutputStream(u)!!.use { o -> app.contentResolver.openInputStream(store.box.partUri(f.id))!!.use { it.copyTo(o) } }
                }
            }.onSuccess { message = Message("Saved to Pictures, Messages") }.onFailure { android.util.Log.e("NFD", "Bild sichern", it); message = Message("The picture can't be saved") }
        }
    }

    fun importFile(uri: Uri) {
        if (busy != null || !able()) return
        busy = "Importing…"
        viewModelScope.launch { message = Message(runCatching { store.import(uri) }.getOrElse { android.util.Log.e("NFD", "Import", it); "This file can't be read" }); busy = null }
    }
    fun restore(list: List<Gone>) { viewModelScope.launch { store.restore(list) } }

    override fun onCleared() { store.onError = {}; app.notifier.open = null }
}
