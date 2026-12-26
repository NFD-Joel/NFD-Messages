package com.xaytag.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xaytag.app.R
import com.xaytag.app.core.*
import com.xaytag.app.core.State
import com.xaytag.app.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SearchField(value: String, hint: String, modifier: Modifier = Modifier, focus: FocusRequester = remember { FocusRequester() }, onChange: (String) -> Unit) = TextField(
    value, onChange, modifier.fillMaxWidth().focusRequester(focus), placeholder = { Text(hint) }, singleLine = true, shape = RoundedCornerShape(18.dp),
    colors = TextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
    trailingIcon = { if (value.isNotEmpty()) IconButton({ onChange(""); focus.requestFocus() }) { Icon(painterResource(R.drawable.close), "Clear") } },
)

/** Empfänger wählen. Antippen öffnet das Gespräch, halten wählt mehrere für eine Gruppe. */
@Composable
fun NewScreen(model: MsgModel, s: Screen.New) {
    val store = model.store
    val colors = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val list = remember(query, store.people) {
        val words = plain(query).split(' ').filter { it.isNotEmpty() }; val d = digits(query)
        if (words.isEmpty()) store.people else store.people.filter { w -> val n = plain(w.name); words.all { it in n } || d.length >= 2 && query.none { it.isLetter() } && d in digits(w.number) }
    }
    fun key(w: Who) = "${w.contact} ${w.number}"
    val state = rememberLazyListState()
    val number = query.trim().takeIf { q -> digits(q).length >= 3 && q.all { it.isDigit() || it in " +-()*#" } }
    val top = if (number != null && s.insert == null) 1 else 0
    fun choose(addresses: List<String>, name: String = "") {
        val into = s.insert
        if (into != null) { into.text = (into.text.trimEnd() + "\n$name: ${addresses[0]}").trim(); model.back() } else { model.stack.remove(s); model.talk(addresses, s.text.ifEmpty { null }, s.files) }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        BackHeader(if (s.insert != null) "Add contact" else if (s.text.isNotEmpty() || s.files.isNotEmpty()) "Send to" else "New message", if (s.insert != null) "Name and number go into your message" else "Hold to choose several people", model::back)
        SearchField(query, if (s.insert != null) "Name" else "Name or number", Modifier.padding(horizontal = 12.dp), focus) { query = it }
        LazyColumn(
            Modifier.weight(1f).then(if (s.insert != null) Modifier else Modifier.dragSelect(state, remember(list) { list.map(::key) }, model.selected, { at -> state.indexAt(at)?.let { list.getOrNull(it - top)?.let(::key) } }) { model.selected = it }),
            state, PaddingValues(12.dp, 10.dp, 12.dp, 16.dp),
        ) {
            if (top == 1) item("number") { Card(Modifier.padding(bottom = 10.dp)) { Line(R.drawable.message, "Write to ${store.pretty(number!!.filter { it.isDigit() || it in "+*#" })}", onClick = { choose(listOf(number.filter { it.isDigit() || it in "+*#" })) }) } }
            items(list, ::key) { w ->
                val on = key(w) in model.selected
                PersonRow(w.name, w.photo, store.accents, true, Modifier.part(w === list.first(), w === list.last()).selectable({ if (model.selected.isEmpty()) choose(listOf(w.number), w.name) else model.selected = if (on) model.selected - key(w) else model.selected + key(w) }) { model.selected += key(w) }.semantics { selected = on }, on, sub = { Soft("${store.pretty(w.number)}, ${w.label}") })
            }
            if (list.isEmpty() && top == 0) item { Text(if (store.people.isEmpty()) "No contacts yet. Type a number." else "Nobody found", Modifier.padding(8.dp), color = colors.onSurfaceVariant) }
        }
        if (model.selected.isNotEmpty()) Actions {
            Selected(model)
            Action(R.drawable.message, if (model.selected.size == 1) "Write" else if (store.groupMms) "Write to group" else "Write to each", colors.primary) { val chosen = store.people.filter { key(it) in model.selected }.map { it.number }; if (chosen.isNotEmpty()) choose(chosen.distinctBy(::addressKey)) }
        }
    }
}

@Composable
fun InfoScreen(model: MsgModel, s: Screen.Info) {
    val store = model.store
    val colors = MaterialTheme.colorScheme
    val key = chatKey(s.addresses)
    val flags = store.flag(key)
    val single = s.addresses.singleOrNull()
    val who = single?.let(store::who)
    val chat = store.chat(key)
    val service = store.service(s.addresses)
    Column(Modifier.fillMaxSize()) {
        BackHeader(store.title(s.addresses), if (single == null) "Group of ${s.addresses.size}" else if (store.isBlocked(single)) "Blocked" else null, model::back)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 16.dp)) {
            item { Box(Modifier.fillMaxWidth().padding(bottom = 14.dp), Alignment.Center) { Face(store.title(s.addresses), who?.photo, store.accents, 92, who != null || single == null) } }
            item {
                Card(Modifier.padding(bottom = 10.dp)) {
                    s.addresses.forEach { a ->
                        val w = store.who(a)
                        Line(R.drawable.person, w?.name ?: store.pretty(a), if (w != null) "${store.pretty(a)}, ${w.label}" else null, onClick = if (single == null) ({ model.talk(listOf(a)) }) else null) { if (canReply(a)) IconButton({ model.call(a) }) { Icon(painterResource(R.drawable.call), "Call ${w?.name ?: a}", tint = colors.primary) } }
                    }
                    if (single != null && canReply(single)) if (who != null) Line(null, "Open contact", onClick = { model.contact(who) }) else Line(R.drawable.plus, "Add to contacts", onClick = { model.addContact(single) })
                }
            }
            item {
                Card {
                    Line(R.drawable.mute, "Mute", "No notifications from this chat", Modifier.toggleable(flags.muted, role = Role.Switch) { on -> store.setFlags(listOf(key)) { it.copy(muted = on) } }) { Switch(flags.muted, null, Modifier.padding(start = 12.dp)) }
                    if (single != null) Line(R.drawable.service, "Show under Services", "Keeps your chats free from codes and companies", Modifier.toggleable(service, role = Role.Switch) { on -> store.setFlags(listOf(key)) { it.copy(kind = if (on) "service" else "chat") } }) { Switch(service, null, Modifier.padding(start = 12.dp)) }
                }
            }
        }
        Actions {
            if (chat != null) {
                Action(R.drawable.pin, if (flags.pinned) "Unpin" else "Pin") { model.pin(listOf(chat)) }
                Action(R.drawable.archive, if (flags.archived) "Move back" else "Archive") { model.archive(listOf(chat)) }
            }
            if (single != null) Action(R.drawable.block, if (store.isBlocked(single)) "Unblock" else "Block") { model.block(listOf(single)) }
            if (chat != null) Action(R.drawable.trash, "Delete", colors.error) { model.delete(listOf(chat)) }
        }
    }
}

@Composable
fun PictureScreen(model: MsgModel, s: Screen.Picture) {
    val context = LocalContext.current
    val uri = remember(s) { model.store.box.partUri(s.file.id) }
    val image by produceState(Pictures.cached(uri, 900), uri) { value = withContext(Dispatchers.IO) { Pictures.load(context, uri, 2400) } ?: value }
    var scale by remember { mutableFloatStateOf(1f) }
    var move by remember { mutableStateOf(Offset.Zero) }
    Column(Modifier.fillMaxSize()) {
        BackHeader("Photo", null, model::back)
        Box(
            Modifier.weight(1f).fillMaxWidth().clipToBounds().pointerInput(Unit) { detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; move = Offset.Zero } else scale = 2.5f }) }
                .pointerInput(Unit) { detectTransformGestures { _, pan, zoom, _ -> scale = (scale * zoom).coerceIn(1f, 8f); val x = size.width * (scale - 1) / 2; val y = size.height * (scale - 1) / 2; move = Offset((move.x + pan.x).coerceIn(-x, x), (move.y + pan.y).coerceIn(-y, y)) } },
            Alignment.Center,
        ) { image?.let { Image(it, "Photo", Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = move.x; translationY = move.y }) } }
        Actions { Action(R.drawable.download, "Save") { model.savePicture(s.file) }; Action(R.drawable.share, "Share") { model.share(s.file) } }
    }
}

@Composable
fun SearchScreen(model: MsgModel) {
    val store = model.store
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (model.query.isEmpty()) focus.requestFocus() }
    val chats = remember(model.query, store.chats) { val q = plain(model.query.trim()); val d = digits(q); if (q.isEmpty()) emptyList() else store.chats.orEmpty().filter { c -> q in plain(store.title(c.addresses)) || d.length >= 3 && q.none { it.isLetter() } && c.addresses.any { d in digits(it) } } }
    val found = model.found
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.statusBarsPadding().padding(4.dp, 8.dp, 12.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(model::back) { Icon(painterResource(R.drawable.back), "Back") }
            SearchField(model.query, "Name, number or text", Modifier.weight(1f), focus) { model.query = it; model.search() }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 24.dp)) {
            if (chats.isNotEmpty()) { item("chats") { SectionTitle("Chats") }; items(chats, { "c" + it.key }) { ChatRow(model, it, it === chats.first(), it === chats.last()) } }
            if (!found.isNullOrEmpty()) {
                item("messages") { SectionTitle("Messages") }
                items(found, { it.key }) { m ->
                    val c = store.chats.orEmpty().firstOrNull { it.thread == m.thread }
                    Column(Modifier.fillMaxWidth().part(m === found.first(), m === found.last()).background(colors.surfaceContainerLow).clickable { if (c != null) model.talk(c.addresses) }.padding(16.dp, 10.dp)) {
                        Row { Text((if (m.mine) "You to " else "") + store.title(c?.addresses ?: listOf(m.from)), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1); Soft(shortTime(context, m.time)) }
                        // Die Fundstelle soll zu sehen sein, auch wenn sie weit hinten steht.
                        val at = m.text.indexOf(model.query.trim(), ignoreCase = true)
                        Text((if (at > 60) "…" + m.text.substring(at - 40) else m.text).replace('\n', ' '), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                    }
                }
            }
            if (model.query.trim().length > 1 && chats.isEmpty() && found != null && found.isEmpty()) item { Text("Nothing found", Modifier.padding(8.dp), color = colors.onSurfaceVariant) }
        }
    }
}

@Composable
fun BlockedScreen(model: MsgModel) {
    val store = model.store
    var add by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        BackHeader("Blocked numbers", "Android's own list, for calls and messages", model::back)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 16.dp)) {
            if (store.blocked.isEmpty()) item { Text("No numbers blocked", Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(store.blocked) { a -> Card(Modifier.padding(bottom = 8.dp)) { Line(R.drawable.block, store.nameOf(a), if (store.who(a) != null) store.pretty(a) else null) { TextButton({ model.block(listOf(a)) }) { Text("Unblock", color = MaterialTheme.colorScheme.primary) } } } }
        }
        Actions { Action(R.drawable.plus, "Add number", MaterialTheme.colorScheme.primary) { add = true } }
    }
    if (add) NameDialog("Block a sender", "", "Block", "Number or name of the sender", { add = false }) { if (!store.isBlocked(it)) model.block(listOf(it)) }
}

@Composable
fun TrashScreen(model: MsgModel) {
    val store = model.store
    val list = store.trash
    var picked by remember { mutableStateOf<Gone?>(null) }
    var gone by remember { mutableStateOf<Gone?>(null) }
    var empty by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        BackHeader("Trash", if (store.trashDays > 0) "Emptied after ${store.trashDays} days" else null, model::back)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (list.isEmpty()) item { Text("The trash is empty", Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(list, { it.id }) { g -> val days = ((System.currentTimeMillis() - g.time) / DAY_MS).toInt(); Card { Line(R.drawable.message, g.title, "${g.sub}\n" + if (days == 0) "Deleted today" else "Deleted ${plural(days, "day")} ago", onClick = { picked = g }) } }
        }
        if (list.isNotEmpty()) Actions { Action(R.drawable.restore, "Restore all") { model.restore(list) }; Action(R.drawable.trash, "Empty trash", MaterialTheme.colorScheme.error) { empty = true } }
    }
    picked?.let { g -> Choice(g.title, listOf(true to "Restore", false to "Delete forever"), null, { picked = null }) { if (it) model.restore(listOf(g)) else gone = g } }
    gone?.let { g -> ConfirmDialog("Delete forever?", "This can't be undone.", "Delete", true, { gone = null }) { store.deleteForever(listOf(g)) } }
    if (empty) ConfirmDialog("Empty trash?", "This can't be undone.", "Delete", true, { empty = false }) { store.deleteForever(list) }
}
