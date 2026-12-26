package com.xaytag.app.sms

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import com.xaytag.app.App
import com.xaytag.app.AppActivity
import com.xaytag.app.R
import com.xaytag.app.core.*
import com.xaytag.app.data.Photos
import com.xaytag.app.data.Reminder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Benachrichtigungen, Erinnerungen und geplantes Senden. Es ist immer nur ein Wecker gestellt. Nur vom Hauptthread benutzen. */
class Notifier(private val app: App) {
    private val store get() = app.store
    private val center = app.getSystemService(NotificationManager::class.java)
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private var planned: Long? = null
    /** Dieses Gespräch ist gerade offen. */
    var open: String? = null
        set(v) { field = v; if (v != null) clear(v) }
    /** Bis hierhin gemeldet, damit dieselbe Nachricht nicht noch einmal klingelt. */
    private val told = HashMap<String, Long>()

    init {
        center.createNotificationChannel(NotificationChannel(CHATS, "Messages", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) })
        center.createNotificationChannel(NotificationChannel(CODES, "Codes", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) })
        center.createNotificationChannel(NotificationChannel(SERVICES, "Services", NotificationManager.IMPORTANCE_DEFAULT))
        center.createNotificationChannel(NotificationChannel(QUIET, "Quiet services", NotificationManager.IMPORTANCE_LOW))
        center.createNotificationChannel(NotificationChannel(REMIND, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) })
        center.createNotificationChannel(NotificationChannel(FAILED, "Not sent", NotificationManager.IMPORTANCE_HIGH))
    }

    private fun act(action: String, key: String, mutable: Boolean = false, code: String = "") = PendingIntent.getBroadcast(app, 0, Intent(app, ActionReceiver::class.java).setAction(action).setData(Uri.fromParts("nfd", key, null)).putExtra("code", code), (if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE) or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun button(icon: Int, text: String, action: String, key: String, code: String = "") = Notification.Action.Builder(Icon.createWithResource(app, icon), text, act(action, key, code = code)).build()
    fun openChat(addresses: List<String>): PendingIntent = PendingIntent.getActivity(app, 0, Intent(app, AppActivity::class.java).setAction(AppActivity.CHAT).setData(Uri.fromParts("nfd", addresses.joinToString(","), null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Zeigt alles Ungelesene. [sound] false aktualisiert nur. */
    suspend fun show(sound: Boolean = true) {
        val unread = store.chats.orEmpty().filter { it.unread > 0 }
        val keys = unread.mapTo(HashSet()) { it.key }
        center.activeNotifications.filter { it.id == ID && it.tag !in keys }.forEach { clear(it.tag) }
        for (c in unread) {
            val last = told[c.key] ?: 0
            if (c.last.mine || c.last.time <= last || store.flag(c.key).muted) continue
            if (c.key == open) { store.read(listOf(c)); continue }
            // Nach einem Neustart der App nicht alles Alte noch einmal melden.
            if (last == 0L && System.currentTimeMillis() - c.last.time > 15 * 60_000) continue
            told[c.key] = c.last.time
            post(c, sound)
        }
    }

    private suspend fun post(c: Chat, sound: Boolean) {
        val group = c.addresses.size > 1
        val messages = withContext(Dispatchers.IO) { runCatching { store.box.messages(c.thread, 8, group) }.getOrDefault(listOf(c.last)) }.filter { !it.mine && !it.read }.ifEmpty { listOf(c.last) }.take(6).reversed()
        val newest = messages.last()
        val code = findCode(newest.text)
        val service = store.service(c.addresses)
        val channel = if (code != null) CODES else if (service) (if (store.quietServices) QUIET else SERVICES) else CHATS
        val title = store.title(c.addresses)
        val photo = c.addresses.singleOrNull()?.let(store::who)?.photo?.let { withContext(Dispatchers.IO) { Photos.load(app, it, 160) } }?.let { Photos.rounded(it, 0.5f) }
        fun person(address: String) = Person.Builder().setName(store.nameOf(address)).setKey(address).apply { if (!group && photo != null) setIcon(Icon.createWithBitmap(photo)) }.build()
        val style = Notification.MessagingStyle(Person.Builder().setName("You").build())
        if (group) style.setConversationTitle(title).setGroupConversation(true)
        messages.forEach { m -> style.addMessage(m.shown, m.time, person(m.from.ifEmpty { c.addresses[0] })) }
        val b = Notification.Builder(app, channel).setSmallIcon(R.drawable.message).setStyle(style).setWhen(newest.time).setShowWhen(true).setAutoCancel(true).setOnlyAlertOnce(!sound).setCategory(Notification.CATEGORY_MESSAGE).setColor(app.getColor(R.color.widget_pill))
            .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(Notification.Builder(app, channel).setSmallIcon(R.drawable.message).setContentTitle(if (c.unread > 1) "${c.unread} new messages" else "New message").build())
            .setContentIntent(openChat(c.addresses)).setGroup("messages").setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
        if (photo != null) b.setLargeIcon(photo)
        // Den Knopf zum Kopieren gibt es schon, sonst stünde er doppelt da.
        if (code != null) b.setAllowSystemGeneratedContextualActions(false)
        if (code != null) b.addAction(button(R.drawable.copy, "Copy ${niceCode(code)}", ActionReceiver.COPY, c.key, code))
        else if (c.addresses.all(::canReply)) b.addAction(Notification.Action.Builder(Icon.createWithResource(app, R.drawable.message), "Reply", act(ActionReceiver.REPLY, c.key, true)).addRemoteInput(RemoteInput.Builder(ActionReceiver.REPLY).setLabel("Message").build()).setAllowGeneratedReplies(false).build())
        b.addAction(button(R.drawable.check, "Mark as read", ActionReceiver.READ, c.key))
        if (code == null && !group && !service && canReply(c.addresses[0])) b.addAction(Notification.Action.Builder(Icon.createWithResource(app, R.drawable.call), "Call", PendingIntent.getActivity(app, 0, Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", c.addresses[0], null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)).build())
        send(c.key, ID, b.build())
        summary()
    }

    private fun summary() {
        if (center.activeNotifications.count { it.id == ID } < 2) return
        send(null, SUM, Notification.Builder(app, CHATS).setSmallIcon(R.drawable.message).setGroup("messages").setGroupSummary(true).setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN).setAutoCancel(true).setColor(app.getColor(R.color.widget_pill)).build())
    }

    fun failed() {
        val c = store.chats.orEmpty().firstOrNull { it.last.state == State.FAILED } ?: return
        if (c.key == open) return
        send(c.key, FAILED_ID, Notification.Builder(app, FAILED).setSmallIcon(R.drawable.message).setContentTitle("Message to ${store.title(c.addresses)} not sent").setContentText("Tap to try again").setContentIntent(openChat(c.addresses)).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build())
    }

    private fun send(tag: String?, id: Int, n: Notification) { runCatching { center.notify(tag, id, n) }.onFailure { android.util.Log.e("NFD", "Meldung", it) } }
    /** Die Zusammenfassung erst mit der letzten Meldung, denn mit ihr nimmt Android auch alle anderen weg. */
    fun clear(key: String) { center.cancel(key, ID); center.cancel(key, FAILED_ID); if (center.activeNotifications.none { it.id == ID && it.tag != key }) center.cancel(SUM) }
    fun clearReminder(id: String) = center.cancel(id, REMIND_ID)

    // Wecker

    fun plan() {
        val keys = store.reminders.mapTo(HashSet()) { it.id }
        center.activeNotifications.filter { it.id == REMIND_ID && it.tag !in keys }.forEach { center.cancel(it.tag, REMIND_ID) }
        val next = (store.reminders.map { it.time } + store.planned.filter { !it.missed }.map { it.time }).filter { it > 0 }.minOrNull()
        if (next == planned) return
        planned = next
        val intent = PendingIntent.getBroadcast(app, 0, Intent(app, AlarmReceiver::class.java).setAction(AlarmReceiver.CHECK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (next == null) alarms.cancel(intent)
        else if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent)
    }

    suspend fun fire() {
        val now = System.currentTimeMillis()
        store.reminders.filter { it.time in 1..now }.forEach { r ->
            val title = "Reminder: ${store.title(r.addresses)}"
            send(r.id, REMIND_ID, Notification.Builder(app, REMIND).setSmallIcon(R.drawable.bell).setContentTitle(title).setContentText(r.text).setStyle(Notification.BigTextStyle().bigText(r.text)).setCategory(Notification.CATEGORY_REMINDER)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(Notification.Builder(app, REMIND).setSmallIcon(R.drawable.bell).setContentTitle("Reminder").build()).setContentIntent(openChat(r.addresses)).setAutoCancel(true)
                .addAction(button(R.drawable.bell, "In 10 minutes", ActionReceiver.LATER, r.id)).addAction(button(R.drawable.check, "Done", ActionReceiver.DONE, r.id)).build())
            // Bleibt in der Liste stehen, bis man es abhakt.
            store.remind(Reminder(r.id, r.addresses, r.text, 0))
        }
        store.planned.filter { !it.missed && it.time <= now }.forEach { p ->
            if (now - p.time > LATE) {
                // Das Handy war aus. Ein "Bin gleich da" von gestern soll niemand bekommen.
                store.plan(p.copy(missed = true))
                send(p.id, FAILED_ID, Notification.Builder(app, FAILED).setSmallIcon(R.drawable.clock).setContentTitle("Not sent on time to ${store.title(p.addresses)}").setContentText("Your phone was off. Tap to decide.").setAutoCancel(true)
                    .setContentIntent(PendingIntent.getActivity(app, 0, Intent(app, AppActivity::class.java).setAction(AppActivity.SCHEDULED).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)).setVisibility(Notification.VISIBILITY_PRIVATE).build())
            } else {
                // Erst aus der Liste, dann senden: lieber einmal zu wenig als doppelt.
                store.unplan(p)
                store.flush()
                if (!Sender.send(app, p.addresses, p.text, sub = p.sub)) { store.reload(); failed() }
            }
        }
        planned = null
        plan()
    }

    companion object {
        const val CHATS = "chats"; const val CODES = "codes"; const val SERVICES = "services"; const val QUIET = "quiet"; const val REMIND = "reminders"; const val FAILED = "failed"
        const val ID = 1; const val SUM = 2; const val FAILED_ID = 3; const val REMIND_ID = 4
        const val LATE = 3_600_000L
    }
}

/** Vom Wecker, nach einem Neustart, nach einem Update der App und wenn sich Uhr oder Zeitzone ändern. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = withApp(context) { it.store.ready.await(); it.notifier.fire() }
    companion object { const val CHECK = "com.xaytag.app.CHECK" }
}
