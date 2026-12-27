package com.xaytag.app.ui

import com.xaytag.app.core.Msg
import kotlinx.coroutines.delay
import androidx.compose.runtime.produceState
import android.net.Uri
import android.telephony.SmsMessage
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xaytag.app.R
import com.xaytag.app.core.*
import com.xaytag.app.core.State
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Eine Nachricht mit dem, was darunter steht, oder ein Tag. Die Liste läuft von unten nach oben. */
private class Bubble(val key: String, val msg: Msg?, val day: String = "", val meta: Boolean = false, val name: Boolean = false)

private fun bubbles(list: List<Msg>, group: Boolean): List<Bubble> = buildList {
    list.forEachIndexed { i, m ->
        val newer = list.getOrNull(i - 1); val older = list.getOrNull(i + 1)
        val newDay = older == null || dayOf(older.time) != dayOf(m.time)
        // Die Uhrzeit steht nur unter der letzten von mehreren kurz nacheinander.
        val meta = newer == null || newer.mine != m.mine || newer.from != m.from && group || newer.time - m.time > 5 * 60_000 || m.state == State.FAILED || m.state == State.SENDING || dayOf(newer.time) != dayOf(m.time)
        add(Bubble(m.key, m, meta = meta, name = group && !m.mine && (newDay || older == null || older.mine || older.from != m.from)))
        if (newDay) dayOf(m.time).let { add(Bubble("day $it", null, dayName(it))) }
    }
}

/** Dreht die Richtung um, weil diese Liste unten anfängt. */
private class Flipped(private val s: LazyListState) : ScrollableState by s {
    override fun dispatchRawDelta(delta: Float) = -s.dispatchRawDelta(-delta)
    override suspend fun scroll(scrollPriority: MutatePriority, block: suspend ScrollScope.() -> Unit) = s.scroll(scrollPriority) { val inner = this; block(object : ScrollScope { override fun scrollBy(pixels: Float) = -inner.scrollBy(-pixels) }) }
}

private fun LazyListState.fromBottom(at: Offset): Int? {
    val y = layoutInfo.viewportSize.height - at.y + layoutInfo.viewportStartOffset
    return layoutInfo.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }?.index
}

@Composable
fun TalkScreen(model: MsgModel, t: Screen.Talk) {
    val store = model.store
    val colors = MaterialTheme.colorScheme
    val group = t.addresses.size > 1
    val single = t.addresses.singleOrNull()
    LaunchedEffect(store.version, t.limit) { model.load(t) }
    val messages = t.messages
    val list = remember(messages) { bubbles(messages.orEmpty(), group) }
    val state = rememberLazyListState()
    val flipped = remember { Flipped(state) }
    LaunchedEffect(messages?.firstOrNull()?.key) { if (state.firstVisibleItemIndex < 4) state.scrollToItem(0) }
    // Beim Hochscrollen ältere nachladen.
    val end by remember { derivedStateOf { (state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) > state.layoutInfo.totalItemsCount - 12 } }
    LaunchedEffect(end, messages?.size) { if (end && messages != null && messages.size >= t.limit) t.limit += 120 }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(4.dp, 8.dp, 6.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(model::back) { Icon(painterResource(R.drawable.back), "Back") }
            Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = "Details") { model.open(Screen.Info(t.addresses)) }.padding(6.dp, 3.dp)) {
                Text(store.title(t.addresses), fontSize = 24.sp, lineHeight = 29.sp, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (group) "${t.addresses.size} people" else if (store.who(single!!) != null) store.pretty(single) else if (store.service(t.addresses)) "Service" else "Not in your contacts", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            }
            if (single != null && canReply(single)) IconButton({ model.call(single) }) { Icon(painterResource(R.drawable.call), "Call", tint = colors.primary) }
        }
        LazyColumn(
            Modifier.weight(1f).dragSelect(flipped, remember(list) { list.mapNotNull { it.msg?.key } }, model.selected, { at -> state.fromBottom(at)?.let { list.getOrNull(it)?.msg?.key } }) { model.selected = it },
            state, PaddingValues(12.dp, 8.dp), reverseLayout = true,
        ) {
            items(list, { it.key }, { it.msg == null }) { b ->
                if (b.msg == null) Text(b.day, Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 12.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center) else BubbleRow(model, t, b, b.msg)
            }
        }
        if (model.selected.isNotEmpty()) Actions {
            val chosen = messages.orEmpty().filter { it.key in model.selected }.sortedBy { it.time }
            Selected(model)
            if (chosen.any { it.text.isNotBlank() }) Action(R.drawable.copy, "Copy") { model.copy(chosen.map { it.text }.filter { it.isNotBlank() }.joinToString("\n")); model.selected = emptySet() }
            Action(R.drawable.forward, "Forward") { model.forward(chosen) }
            if (chosen.size == 1) if (chosen[0].state == State.FAILED) Action(R.drawable.restore, "Try again") { model.selected = emptySet(); model.again(t, chosen[0]) } else Action(R.drawable.bell, "Remind me") { model.remind(t.addresses, chosen[0]) }
            Action(R.drawable.trash, "Delete", colors.error) { model.delete(t, chosen) }
        } else if (t.addresses.all(::canReply)) Composer(model, t)
        else Text("You can't reply to this sender.", Modifier.fillMaxWidth().background(colors.surfaceContainerLow).navigationBarsPadding().padding(20.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
}

@Composable
private fun BubbleRow(model: MsgModel, t: Screen.Talk, b: Bubble, m: Msg) {
    val store = model.store
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val on = m.key in model.selected
    val choosing = model.selected.isNotEmpty()
    val code = remember(m.text) { if (m.mine) null else findCode(m.text) }
    fun toggle() { model.selected = if (on) model.selected - m.key else model.selected + m.key }
    val base = if (m.mine) (if (colors.background.luminance() > 0.5f) colors.surfaceDim else colors.surfaceVariant) else colors.surfaceContainerLow
    Column(
        Modifier.fillMaxWidth().then(if (choosing) Modifier.clickable { toggle() } else Modifier).semantics { selected = on }.padding(bottom = if (b.meta) 9.dp else 3.dp),
        horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start,
    ) {
        if (b.name) Text(store.nameOf(m.from), Modifier.padding(start = 8.dp, bottom = 3.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        val shape = RoundedCornerShape(20.dp, 20.dp, if (m.mine) 6.dp else 20.dp, if (m.mine) 20.dp else 6.dp)
        Column(
            Modifier.widthIn(max = 310.dp).clip(shape).background(if (on) colors.primary.copy(alpha = 0.18f).compositeOver(base) else base).then(if (on) Modifier.border(2.dp, colors.primary, shape) else Modifier)
                .selectable({ when { choosing -> toggle(); m.state == State.FAILED -> model.again(t, m); m.state == State.WAITING -> model.download(m) } }) { toggle() },
        ) {
            m.files.forEach { f -> if (f.image) Picture(model, f, choosing, ::toggle) else Line(if (f.kind == "Contact") R.drawable.person else if (f.kind == "Audio" || f.kind == "Video") R.drawable.play else R.drawable.file, f.kind, f.name.ifEmpty { null }, onClick = { if (choosing) toggle() else model.openFile(f) }) }
            if (m.state == State.WAITING) Line(R.drawable.download, "Picture message", (store.reasons[m.key]?.let { "$it " } ?: "Needs mobile data. ") + "Tap to load.")
            if (m.subject.isNotBlank()) Text(m.subject, Modifier.padding(14.dp, 10.dp, 14.dp, 0.dp), style = MaterialTheme.typography.titleSmall)
            if (m.text.isNotBlank()) Linked(model, m.text, !choosing, Modifier.padding(14.dp, 10.dp))
            if (code != null) CodeBar(model, code, Modifier.padding(8.dp, 0.dp, 8.dp, 8.dp).width(230.dp))
        }
        if (b.meta) Text(
            when (m.state) { State.SENDING -> if (slow(m)) "Still sending. Your phone gets no connection for picture messages from your phone company. Android keeps trying for up to 30 minutes." else "Sending…"; State.FAILED -> "Not sent. " + (store.reasons[m.key]?.let { "$it " } ?: "") + "Tap to try again."; State.SENT -> clock(context, m.time) + ", sent"; State.DELIVERED -> clock(context, m.time) + ", delivered"; else -> clock(context, m.time) } + if (store.sims.size > 1) store.sim(m.sub)?.let { ", ${it.displayName}" }.orEmpty() else "",
            Modifier.padding(6.dp, 3.dp, 6.dp, 0.dp), color = if (m.state == State.FAILED) colors.error else colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** Eine MMS, die nach vier Minuten noch hängt: Antwortet der Server nicht, gibt Android nach gut drei auf. Länger wartet es nur auf die Verbindung selbst, bis zu 30 Minuten. */
@Composable
private fun slow(m: Msg): Boolean {
    if (!m.key.startsWith("m")) return false
    val late by produceState(System.currentTimeMillis() - m.time > SLOW_MS, m.key) {
        delay((m.time + SLOW_MS - System.currentTimeMillis()).coerceAtLeast(0))
        value = true
    }
    return late
}
private const val SLOW_MS = 4 * 60_000L

@Composable
private fun Linked(model: MsgModel, text: String, active: Boolean, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary
    val shown = remember(text, active, color) {
        val style = SpanStyle(color, fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline)
        buildAnnotatedString {
            var at = 0
            links(text).forEach { l ->
                append(text.substring(at, l.start))
                val part = text.substring(l.start, l.end)
                if (active) withLink(LinkAnnotation.Clickable(l.target, TextLinkStyles(style)) { model.link(l) }) { append(part) } else { pushStyle(style); append(part); pop() }
                at = l.end
            }
            append(text.substring(at))
        }
    }
    // Nur Emojis zeigt man groß.
    val emoji = remember(text) { text.length <= 12 && text.none { it.isLetterOrDigit() || it.code < 0x2000 && !it.isWhitespace() } }
    Text(shown, modifier, fontSize = if (emoji) 34.sp else 17.sp, lineHeight = if (emoji) 42.sp else 23.sp, style = MaterialTheme.typography.bodyLarge)
}

@Composable
private fun Picture(model: MsgModel, f: Attachment, choosing: Boolean, toggle: () -> Unit) {
    val context = LocalContext.current
    val uri = remember(f.id) { model.store.box.partUri(f.id) }
    val image by produceState(Pictures.cached(uri, 900), uri) { if (value == null) value = withContext(Dispatchers.IO) { Pictures.load(context, uri, 900) } }
    val b = image
    Box(Modifier.width(260.dp).then(if (b == null) Modifier.height(180.dp) else Modifier.aspectRatio((b.width.toFloat() / b.height).coerceIn(0.6f, 2.5f))).background(MaterialTheme.colorScheme.secondaryContainer).clickable { if (choosing) toggle() else model.open(Screen.Picture(f)) }.semantics { contentDescription = "Photo" }) {
        if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Composer(model: MsgModel, t: Screen.Talk) {
    val store = model.store
    val colors = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    var plus by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(5)) { uris: List<Uri> -> if (uris.isNotEmpty()) model.attach(t, uris) }
    val mms = store.sendMms && (t.files.isNotEmpty() || t.addresses.size > 1 && store.groupMms)
    Column(Modifier.fillMaxWidth().background(colors.surfaceContainerLow).navigationBarsPadding()) {
        if (t.files.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp, 10.dp, 12.dp, 0.dp), Arrangement.spacedBy(8.dp)) {
            t.files.forEach { f ->
                Box(Modifier.size(76.dp).clip(RoundedCornerShape(16.dp)).background(colors.secondaryContainer)) {
                    val b = remember(f) { if (f.type.startsWith("image/")) runCatching { android.graphics.BitmapFactory.decodeByteArray(f.data, 0, f.data.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 }).asImageBitmap() }.getOrNull() else null }
                    if (b != null) Image(b, "Photo to send", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else Icon(painterResource(R.drawable.file), f.name, Modifier.align(Alignment.Center))
                    Box(Modifier.align(Alignment.TopEnd).padding(4.dp).size(28.dp).clip(RoundedCornerShape(10.dp)).background(colors.surfaceContainerLow).clickable { t.files = t.files - f }, Alignment.Center) { Icon(painterResource(R.drawable.close), "Remove photo", Modifier.size(18.dp)) }
                }
            }
        }
        Row(Modifier.padding(8.dp, 10.dp, 10.dp, 10.dp), verticalAlignment = Alignment.Bottom) {
            IconButton({ plus = true }, Modifier.size(48.dp)) { Icon(painterResource(R.drawable.plus), "Add photo or contact", tint = colors.onSurfaceVariant) }
            Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(18.dp)).background(colors.background), verticalAlignment = Alignment.Bottom) {
                TextField(
                    t.text, { t.text = it }, Modifier.weight(1f), placeholder = { Text("Message") }, maxLines = 6, textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp),
                    colors = TextFieldDefaults.colors(focusedContainerColor = colors.background, unfocusedContainerColor = colors.background, focusedIndicatorColor = colors.background, unfocusedIndicatorColor = colors.background), keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                )
                val count = remember(t.text, t.files.isEmpty()) { if (t.text.isBlank() || t.files.isNotEmpty()) "" else SmsMessage.calculateLength(t.text, false).let { countText(it[0], it[1], it[2]) } }
                if (mms) Text("MMS", Modifier.padding(end = 12.dp, bottom = 18.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium) else if (count.isNotEmpty()) Text(count, Modifier.padding(end = 12.dp, bottom = 18.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            }
            if (store.sims.size > 1) {
                val now = store.sim(t.sub) ?: store.sim(android.telephony.SubscriptionManager.getDefaultSmsSubscriptionId()) ?: store.sims[0]
                TextButton({ t.sub = store.sims[(store.sims.indexOf(now) + 1) % store.sims.size].subscriptionId }, Modifier.height(48.dp), contentPadding = PaddingValues(8.dp, 0.dp)) { Text("SIM ${now.simSlotIndex + 1}", color = colors.primary) }
            } else Spacer(Modifier.width(8.dp))
            val can = (t.text.isNotBlank() || t.files.isNotEmpty()) && !t.working
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(18.dp)).background(if (can) colors.primaryContainer else colors.secondaryContainer)
                    .combinedClickable(can, onLongClickLabel = "Send later", onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); model.schedule(t) }) { model.send(t) }.semantics { contentDescription = "Send" }, Alignment.Center,
            ) { Icon(painterResource(R.drawable.send), null, tint = if (can) colors.onPrimaryContainer else colors.onSurfaceVariant) }
        }
    }
    // Während man andere Bilder anfügt oder wartet, nicht fragen.
    if (t.ask && t.files.isNotEmpty()) Choice(if (t.files.size == 1) "Send picture with" else "Send ${t.files.size} pictures with", remember { model.ways() }, null, { t.ask = false }) { t.ask = false; model.hand(t, it) }
    if (plus) Choice("Add", listOf("photo" to "Photo", "contact" to "Contact"), null, { plus = false }) {
        if (it == "photo") runCatching { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }.onFailure { model.message = Message("There is no app for pictures") } else model.open(Screen.New(insert = t))
    }
}
