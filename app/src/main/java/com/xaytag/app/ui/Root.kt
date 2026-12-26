package com.xaytag.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xaytag.app.R
import java.time.LocalDate
import java.time.LocalTime

@Composable
fun Root(model: MsgModel) {
    val snack = remember { SnackbarHostState() }
    val message = model.message
    LaunchedEffect(message) {
        if (message == null) return@LaunchedEffect
        val result = snack.showSnackbar(message.text, message.action.takeIf { message.undo != null }, duration = SnackbarDuration.Short)
        if (result == SnackbarResult.ActionPerformed) message.undo?.invoke()
        if (model.message === message) model.message = null
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            if (!model.isDefault) SetupScreen(model) else when (val s = model.screen) {
                null -> Home(model)
                is Screen.Talk -> key(s) { TalkScreen(model, s) }
                is Screen.New -> NewScreen(model, s)
                is Screen.Info -> InfoScreen(model, s)
                is Screen.Picture -> PictureScreen(model, s)
                Screen.Search -> SearchScreen(model)
                Screen.Blocked -> BlockedScreen(model)
                Screen.Trash -> TrashScreen(model)
                Screen.Settings -> SettingsScreen(model)
            }
        }
        BackHandler(model.isDefault && (model.selected.isNotEmpty() || model.stack.isNotEmpty())) { if (model.selected.isNotEmpty()) model.selected = emptySet() else model.back() }
        model.busy?.let { Row(Modifier.align(Alignment.Center).background(MaterialTheme.colorScheme.inverseSurface, MaterialTheme.shapes.large).padding(20.dp, 14.dp)) { Text(it, color = MaterialTheme.colorScheme.inverseOnSurface) } }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().imePadding().padding(bottom = 76.dp))
    }
    TimeDialogs(model)
    model.importing?.let { u -> ConfirmDialog("Add these messages?", "Messages you already have stay as they are.", "Add", onDismiss = { model.importing = null }) { model.importFile(u) } }
}

/** Erst Vorschläge, dann auf Wunsch Tag und Uhrzeit. */
@Composable
private fun TimeDialogs(model: MsgModel) {
    val (title, work) = model.pickTime ?: return
    val context = LocalContext.current
    var own by remember(title, work) { mutableStateOf(false) }
    var day by remember(title, work) { mutableStateOf<LocalDate?>(null) }
    val d = day
    if (d != null) PickTime(LocalTime.now().plusHours(1).withMinute(0), { model.pickTime = null }) { t ->
        val time = millis(d.atTime(t))
        if (time <= System.currentTimeMillis()) model.message = Message("This time is already over") else work(time)
    }
    else if (own) PickDate(LocalDate.now(), "Next", { model.pickTime = null }) { day = it; model.pickTime = title to work } else AlertDialog({ model.pickTime = null }, title = { Text(title) }, text = {
        Column { laterTimes(context).forEach { (time, name) -> Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { if (time == 0L) own = true else { model.pickTime = null; work(time) } }.padding(8.dp, 13.dp)) { Text(name) } } }
    }, confirmButton = {}, dismissButton = { TextButton({ model.pickTime = null }) { Text("Cancel") } })
}

@Composable
private fun Home(model: MsgModel) = Column(Modifier.fillMaxSize()) {
    Box(Modifier.weight(1f)) {
        when (model.tab) {
            Tab.CHATS -> ChatsView(model, false)
            Tab.SERVICES -> ServicesView(model)
            Tab.SCHEDULED -> ScheduledView(model)
            Tab.ARCHIVE -> ChatsView(model, true)
        }
    }
    // Beide Leisten sind gleich hoch, damit beim Auswählen nichts verrutscht.
    if (model.selected.isEmpty()) Actions { Tab.entries.forEach { t -> Action(t.icon, t.label, if (t == model.tab) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, t == model.tab) { model.show(t) } } }
}

/** Kopf jeder Hauptansicht. */
@Composable
fun MainHeader(model: MsgModel, title: String, sub: String) = Header(title, sub) {
    IconButton({ model.open(Screen.Search) }) { Icon(painterResource(R.drawable.search), "Search") }
    IconButton({ model.open(Screen.Settings) }) { Icon(painterResource(R.drawable.settings), "Settings") }
}

/** Links in der Leiste: wie viele gewählt sind, antippen hebt die Auswahl auf. */
@Composable
fun RowScope.Selected(model: MsgModel) = Action(R.drawable.close, "${model.selected.size} selected", MaterialTheme.colorScheme.primary) { model.selected = emptySet() }

@Composable
fun Plus(name: String, modifier: Modifier, onClick: () -> Unit) = Box(
    modifier.padding(16.dp).size(60.dp).clip(RoundedCornerShape(21.dp)).background(MaterialTheme.colorScheme.primaryContainer).clickable(onClick = onClick).semantics { contentDescription = name }, Alignment.Center,
) { Icon(painterResource(R.drawable.plus), null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer) }
