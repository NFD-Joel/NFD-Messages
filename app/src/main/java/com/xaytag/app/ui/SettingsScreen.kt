package com.xaytag.app.ui

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.xaytag.app.BuildConfig
import com.xaytag.app.R
import com.xaytag.app.data.plural

private fun ago(time: Long): String {
    val m = ((System.currentTimeMillis() - time) / 60_000).toInt()
    return when { m < 1 -> "just now"; m < 60 -> "${plural(m, "minute")} ago"; m < 1440 -> "${plural(m / 60, "hour")} ago"; else -> "${plural(m / 1440, "day")} ago" }
}

@Composable
fun SetupScreen(model: MsgModel) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { model.started() }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Text("NFD Messages", Modifier.padding(4.dp, 28.dp, 4.dp, 6.dp), style = MaterialTheme.typography.headlineLarge)
        Text("SMS and picture messages. No internet access, no Google services.", Modifier.padding(horizontal = 4.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(24.dp))
        Card {
            Line(R.drawable.message, "Your messages stay", "They are in Android's own storage. You can switch back to another app at any time.")
            Line(R.drawable.service, "Chats stay tidy", "Codes and companies get their own place")
            Line(R.drawable.lock, "SMS is not encrypted", "Your phone company can read it. For private things use an encrypted messenger.")
        }
        Spacer(Modifier.height(24.dp))
        Button({
            val roles = context.getSystemService(RoleManager::class.java)
            if (roles.isRoleAvailable(RoleManager.ROLE_SMS)) launcher.launch(roles.createRequestRoleIntent(RoleManager.ROLE_SMS)) else model.message = Message("This device can't send messages")
        }, Modifier.fillMaxWidth().height(58.dp), shape = RoundedCornerShape(18.dp), colors = blueButton()) { Text("Use as message app", style = MaterialTheme.typography.titleMedium) }
        Text("Android only lets the chosen message app receive and delete messages.", Modifier.padding(4.dp, 12.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Toggle(icon: Int?, title: String, sub: String?, on: Boolean, change: (Boolean) -> Unit) = Line(icon, title, sub, Modifier.toggleable(on, role = Role.Switch, onValueChange = change)) { Switch(on, null, Modifier.padding(start = 12.dp)) }

@Composable
fun SettingsScreen(model: MsgModel) {
    val store = model.store
    val context = LocalContext.current
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { if (it != null) store.chooseBackup(it) }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) model.importing = it }
    var start by remember { mutableStateOf(false) }
    var trash by remember { mutableStateOf(false) }
    var stop by remember { mutableStateOf(false) }
    fun files(launch: () -> Unit) = try { launch() } catch (_: ActivityNotFoundException) { model.message = Message("Android's file picker is not available") }
    val views = listOf("last" to "Last used") + Tab.entries.map { it.id to it.label }
    Column(Modifier.fillMaxSize()) {
        BackHeader("Settings", null, model::back)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 80.dp)) {
            item { SectionTitle("Appearance") }
            item {
                Card {
                    Line(R.drawable.clock, "Start view", views.first { it.first == store.startView }.second, onClick = { start = true })
                    Toggle(null, "Color accents", "Colored letters for your contacts. Turn off to keep everything grey.", store.accents, store::showAccents)
                    val icon = rememberAppIcon("com.xaytag.app.MainActivity", "com.xaytag.app.Icon")
                    var now by remember { mutableStateOf(icon.current) }
                    IconPicker("App icon", R.drawable.ic_fg, icon, now) { now = it }
                }
            }
            item { SectionTitle("Messages") }
            item {
                Card {
                    Toggle(R.drawable.check, "Delivery reports", "Shows when a message has arrived. Some networks charge for this.", store.reports, store::askReports)
                    Toggle(R.drawable.photo, "Send pictures as MMS", if (store.sendMms) "Needs mobile data and a phone company that offers it" else "Off. Pictures go through WhatsApp or mail.", store.sendMms, store::useMms)
                    if (store.sendMms) Toggle(R.drawable.person, "Group messages", if (store.groupMms) "Everyone sees all replies. Sent as MMS." else "Everyone gets their own SMS", store.groupMms, store::useGroupMms)
                    Toggle(R.drawable.photo, "Load pictures automatically", "Picture messages need mobile data", store.autoLoad, store::loadAlone)
                    Line(R.drawable.block, "Blocked numbers", if (store.blocked.isEmpty()) "None" else plural(store.blocked.size, "number"), onClick = { model.open(Screen.Blocked) })
                }
            }
            item { SectionTitle("Notifications") }
            item {
                Card {
                    Toggle(R.drawable.service, "Quiet services", "Companies don't ring. Codes still do.", store.quietServices, store::hushServices)
                    Line(R.drawable.bell, "Sounds and vibration", "Opens Android's settings", onClick = { model.start(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName), "Android's settings can't be opened") })
                }
            }
            item { SectionTitle("Quick settings tiles") }
            item { TileList { model.message = Message(it) } }
            item { SectionTitle("Backup") }
            item {
                Card {
                    val status = when {
                        store.backupFolder == null -> "Off. Your messages are only on this phone."
                        store.backupError != null -> "Problem: ${store.backupError}"
                        store.backingUp -> "Saving…"
                        else -> "${store.backupFolder!!.lastPathSegment?.substringAfter(':').orEmpty().ifEmpty { "Chosen folder" }}. " + if (store.lastBackup > 0) "Last backup ${ago(store.lastBackup)}" else "Not saved yet"
                    }
                    Line(R.drawable.copy, if (store.backupFolder == null) "Choose backup folder" else "Backup folder", status, onClick = { files { folder.launch(null) } })
                    if (store.backupFolder != null) {
                        Line(null, "Back up now", "Also happens once a day when something is new", onClick = { store.backup(true) })
                        Line(null, "Turn off backup", onClick = { stop = true })
                    }
                    Line(R.drawable.restore, "Import a backup", "Also reads files from the app SMS Backup & Restore", onClick = { files { file.launch(arrayOf("text/xml", "application/xml", "application/octet-stream", "text/plain")) } })
                }
            }
            item { Text("One file per day with all messages and pictures, the last 7 are kept. It is not encrypted, so choose a folder that only you can read.", Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
            item { SectionTitle("Trash") }
            item {
                Card {
                    Line(R.drawable.trash, "Trash", if (store.trash.isEmpty()) "Empty" else plural(store.trash.size, "entry", "entries"), onClick = { model.open(Screen.Trash) })
                    Line(null, "Empty trash automatically", if (store.trashDays == 0) "Never" else "After ${store.trashDays} days", onClick = { trash = true })
                }
            }
            item { SectionTitle("About") }
            item { Card { Line(null, "NFD Messages ${BuildConfig.VERSION_NAME}", "No internet access, no Google services. Android sends and loads messages for this app.") } }
        }
    }
    if (start) Choice("Start view", views, store.startView, { start = false }, store::startWith)
    if (trash) Choice("Empty trash", listOf(7, 30, 90, 0).map { it to if (it == 0) "Never" else "After $it days" }, store.trashDays, { trash = false }, store::keepTrash)
    if (stop) ConfirmDialog("Turn off backup?", "The files already in the folder stay there.", "Turn off", onDismiss = { stop = false }) { store.chooseBackup(null) }
}
