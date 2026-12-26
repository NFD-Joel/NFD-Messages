package com.xaytag.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xaytag.app.R
import com.xaytag.app.core.*
import com.xaytag.app.core.State
import com.xaytag.app.data.*
import java.time.LocalDate

/** Zeile einer Liste mit Überschriften. [chat] null: Überschrift. */
class Item(val key: String, val title: String = "", val chat: Chat? = null, val first: Boolean = false, val last: Boolean = false)

private fun MutableList<Item>.section(title: String, list: List<Chat>) {
    if (list.isEmpty()) return
    if (title.isNotEmpty()) add(Item("title $title", title))
    list.forEachIndexed { i, c -> add(Item(c.key, chat = c, first = i == 0, last = i == list.lastIndex)) }
}

/** Angepinnte zuerst und ohne Überschrift, dann nach Tagen. */
private fun byDay(list: List<Chat>, flags: (String) -> Flags): List<Item> = buildList {
    val today = LocalDate.now()
    val (pinned, rest) = list.partition { flags(it.key).pinned }
    section("", pinned)
    rest.groupBy { dayOf(it.last.time).let { d -> if (d > today.minusDays(7)) dayName(d, today) else "Older" } }.forEach { (d, l) -> section(d, l) }
}

@Composable
fun ChatsView(model: MsgModel, archive: Boolean) {
    val store = model.store
    val chats = store.chats
    val shown = remember(chats, store.flags, store.people) { chats.orEmpty().filter { c -> store.flag(c.key).archived == archive && (archive || !store.service(c.addresses)) } }
    val list = remember(shown, store.flags, LocalDate.now()) { byDay(shown, store::flag) }
    val state = rememberLazyListState()
    val unread = shown.sumOf { it.unread }
    // Kommt oben etwas dazu, soll man es sehen. Wer weiter unten liest, bleibt dort.
    LaunchedEffect(shown.firstOrNull()?.last?.key) { if (state.firstVisibleItemIndex < 4 && !state.isScrollInProgress && model.selected.isEmpty()) state.scrollToItem(0) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            MainHeader(model, if (archive) "Archive" else "Messages", if (archive) plural(shown.size, "chat") else if (unread > 0) "$unread unread" else "All read")
            LazyColumn(
                Modifier.weight(1f).dragSelect(state, remember(list) { list.mapNotNull { it.chat?.key } }, model.selected, { at -> state.indexAt(at)?.let { list.getOrNull(it)?.chat?.key } }) { model.selected = it },
                state, PaddingValues(12.dp, 0.dp, 12.dp, if (archive) 16.dp else 92.dp),
            ) {
                items(list, { it.key }, { it.chat == null }) { i -> if (i.chat == null) SectionTitle(i.title) else ChatRow(model, i.chat, i.first, i.last) }
                if (chats != null && list.isEmpty()) item { if (archive) Empty("The archive is empty", "Put chats here to get them out of the way. They come back when someone writes.") else Empty("No messages yet", "Write the first one, or bring your messages over from a backup.", "Write") { model.open(Screen.New()) } }
            }
            if (model.selected.isNotEmpty()) ChatActions(model, shown)
        }
        if (!archive && model.selected.isEmpty()) Plus("New message", Modifier.align(Alignment.BottomEnd)) { model.open(Screen.New()) }
    }
}

@Composable
private fun ChatActions(model: MsgModel, shown: List<Chat>) = Actions {
    val store = model.store
    val chosen = shown.filter { it.key in model.selected }
    Selected(model)
    Action(R.drawable.check, if (chosen.any { it.unread > 0 }) "Read" else "Unread") { model.read(chosen) }
    Action(R.drawable.pin, if (chosen.isNotEmpty() && chosen.all { store.flag(it.key).pinned }) "Unpin" else "Pin") { model.pin(chosen) }
    Action(R.drawable.archive, if (chosen.isNotEmpty() && chosen.all { store.flag(it.key).archived }) "Move back" else "Archive") { model.archive(chosen) }
    Action(R.drawable.trash, "Delete", MaterialTheme.colorScheme.error) { model.delete(chosen) }
}

/** Gewählt oder nicht, einmal für alle Zeilen. */
@Composable
private fun Modifier.row(model: MsgModel, key: String, first: Boolean, last: Boolean, open: () -> Unit): Modifier {
    val colors = MaterialTheme.colorScheme
    val on = key in model.selected
    return fillMaxWidth().part(first, last).background(if (on) colors.primary.copy(alpha = 0.18f).compositeOver(colors.surfaceContainerLow) else colors.surfaceContainerLow)
        .selectable({ if (model.selected.isEmpty()) open() else model.selected = if (on) model.selected - key else model.selected + key }) { model.selected += key }.semantics { selected = on }
}

@Composable
fun ChatRow(model: MsgModel, c: Chat, first: Boolean, last: Boolean) {
    val store = model.store
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val flags = store.flag(c.key)
    val who = c.addresses.singleOrNull()?.let(store::who)
    val title = store.title(c.addresses)
    val new = c.unread > 0
    Row(Modifier.row(model, c.key, first, last) { model.talk(c.addresses) }.padding(14.dp, 10.dp, 16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Face(title, who?.photo, store.accents, known = who != null || c.addresses.size > 1)
        Column(Modifier.weight(1f).padding(start = 13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), fontWeight = if (new) FontWeight.Bold else FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (flags.muted) Icon(painterResource(R.drawable.mute), "Muted", Modifier.padding(start = 6.dp).size(16.dp), tint = colors.onSurfaceVariant)
                if (flags.pinned) Icon(painterResource(R.drawable.pin), "Pinned", Modifier.padding(start = 6.dp).size(16.dp), tint = colors.onSurfaceVariant)
                Text(shortTime(context, c.last.time), Modifier.padding(start = 6.dp), color = if (new) colors.primary else colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val failed = c.last.state == State.FAILED
                Text(
                    when { flags.draft.isNotBlank() -> "Draft: ${flags.draft}"; failed -> "Not sent: ${c.last.shown}"; c.last.mine -> "You: ${c.last.shown}"; else -> c.last.shown }.replace('\n', ' '), Modifier.weight(1f),
                    color = if (failed && flags.draft.isBlank()) colors.error else if (new) colors.onSurface else colors.onSurfaceVariant, fontWeight = if (new) FontWeight.Medium else null, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (new) Box(Modifier.padding(start = 8.dp).height(20.dp).widthIn(min = 20.dp).background(colors.primaryContainer, RoundedCornerShape(10.dp)).padding(horizontal = 6.dp).semantics { contentDescription = "${c.unread} unread" }, Alignment.Center) {
                    Text("${c.unread}", color = colors.onPrimaryContainer, fontSize = 13.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
fun ServicesView(model: MsgModel) {
    val store = model.store
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val shown = remember(store.chats, store.flags, store.people) { store.chats.orEmpty().filter { !store.flag(it.key).archived && store.service(it.addresses) } }
    val codes = remember(store.codes, store.flags, store.people) { store.codes.filter { store.service(listOf(it.address)) }.take(4) }
    val state = rememberLazyListState()
    val before = codes.size + if (codes.isEmpty()) 0 else 1
    Column(Modifier.fillMaxSize()) {
        MainHeader(model, "Services", "Codes and companies")
        LazyColumn(
            Modifier.weight(1f).dragSelect(state, remember(shown) { shown.map { it.key } }, model.selected, { at -> state.indexAt(at)?.let { shown.getOrNull(it - before - if (codes.isEmpty()) 0 else 1)?.key } }) { model.selected = it },
            state, PaddingValues(12.dp, 0.dp, 12.dp, 16.dp),
        ) {
            if (codes.isNotEmpty()) {
                item("codes") { SectionTitle("Codes") }
                items(codes, { "code ${it.msg.key}" }) { c ->
                    Column(Modifier.fillMaxWidth().part(c === codes.first(), c === codes.last()).background(colors.surfaceContainerLow).clickable { model.talk(listOf(c.address)) }.padding(16.dp, 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) { Text(store.nameOf(c.address), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(dayTime(context, c.msg.time), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                        Text(c.msg.text.replace('\n', ' '), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        CodeBar(model, c.code, Modifier.padding(top = 8.dp))
                    }
                }
                item("others") { SectionTitle("Other messages") }
            }
            items(shown, { it.key }) { c ->
                val new = c.unread > 0
                Column(Modifier.row(model, c.key, c === shown.first(), c === shown.last()) { model.talk(c.addresses) }.padding(16.dp, 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(store.title(c.addresses), Modifier.weight(1f), fontWeight = if (new) FontWeight.Bold else FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(shortTime(context, c.last.time), color = if (new) colors.primary else colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(c.last.shown, color = if (new) colors.onSurface else colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (store.chats != null && shown.isEmpty()) item { Empty("Nothing here", "Messages from short numbers and companies land here, so your chats stay tidy. You can move a sender in its details.") }
        }
        if (model.selected.isNotEmpty()) ChatActions(model, shown)
    }
}

@Composable
fun CodeBar(model: MsgModel, code: String, modifier: Modifier = Modifier) = Row(modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.background).clickable { model.copyCode(code) }.semantics(true) { contentDescription = "Copy code $code" }.padding(14.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(niceCode(code), Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, style = MaterialTheme.typography.titleLarge)
    Icon(painterResource(R.drawable.copy), null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.primary)
    Text("Copy", Modifier.padding(start = 7.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
}

@Composable
fun ScheduledView(model: MsgModel) {
    val store = model.store
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var picked by remember { mutableStateOf<Planned?>(null) }
    Column(Modifier.fillMaxSize()) {
        MainHeader(model, "Scheduled", if (store.planned.isEmpty()) "Nothing planned" else plural(store.planned.size, "message") + " to send")
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 16.dp)) {
            if (store.planned.isNotEmpty()) item("send") { SectionTitle("Send later") }
            items(store.planned, { it.id }) { p ->
                Column(Modifier.part(p === store.planned.first(), p === store.planned.last()).background(colors.surfaceContainerLow)) {
                    Line(R.drawable.clock, store.title(p.addresses), (if (p.missed) "Not sent, your phone was off. ${dayTime(context, p.time)}" else dayTime(context, p.time)) + "\n" + p.text, onClick = { picked = p })
                }
            }
            if (store.reminders.isNotEmpty()) item("remind") { SectionTitle("Reminders") }
            items(store.reminders, { it.id }) { r ->
                Column(Modifier.part(r === store.reminders.first(), r === store.reminders.last()).background(colors.surfaceContainerLow)) {
                    Line(R.drawable.bell, store.title(r.addresses), (if (r.time == 0L) "Now" else dayTime(context, r.time)) + "\n" + r.text, onClick = { model.talk(r.addresses) }) { IconButton({ model.done(r) }) { Icon(painterResource(R.drawable.check), "Done", tint = colors.onSurfaceVariant) } }
                }
            }
            if (store.planned.isEmpty() && store.reminders.isEmpty()) item { Empty("Nothing planned", "Hold the send button in a chat to send a message later. Your phone must be on at that time.") }
        }
    }
    picked?.let { p ->
        Choice(store.title(p.addresses), listOf("now" to "Send now", "time" to "Change time", "text" to "Edit text", "delete" to "Delete"), null, { picked = null }) {
            when (it) { "now" -> model.sendNow(p); "time" -> model.change(p); "delete" -> model.drop(p); else -> { model.drop(p); model.talk(p.addresses, p.text) } }
        }
    }
}
