package com.xaytag.app.sms

import android.app.RemoteInput
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PersistableBundle
import android.provider.Telephony
import android.telephony.SubscriptionManager
import com.xaytag.app.App
import com.xaytag.app.core.*
import com.xaytag.app.data.Reminder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Eine neue SMS. Android gibt sie nur der eingestellten Nachrichten-App, und die muss sie speichern. */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent)?.filterNotNull().orEmpty()
        val first = parts.firstOrNull() ?: return
        val from = first.displayOriginatingAddress.orEmpty().ifBlank { "Unknown" }
        val text = parts.joinToString("") { it.displayMessageBody.orEmpty() }
        val sub = intent.getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, -1)
        withApp(context) { app ->
            // Zuerst speichern, alles andere darf danach schiefgehen.
            withContext(Dispatchers.IO + NonCancellable) { app.store.box.addSms(from, text, System.currentTimeMillis(), 1, false, sub, first.timestampMillis, center = first.serviceCenterAddress) }
            app.arrived(chatKey(listOf(from)))
        }
    }
}

/** Ankündigung einer MMS. */
class MmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
        val p = intent.getByteArrayExtra("data")?.let { d -> runCatching { readMms(d) }.onFailure { android.util.Log.e("NFD", "WAP", it) }.getOrNull() } ?: return
        if (p.type != MmsPdu.NOTIFY || p.location.isEmpty()) return
        val sub = intent.getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, -1)
        withApp(context) { app ->
            app.store.ready.await()
            // SMS von gesperrten Nummern wirft Android selbst weg, MMS nicht.
            val blocked = withContext(Dispatchers.IO) { runCatching { app.store.box.blocked().any { addressKey(it) == addressKey(p.from) } }.getOrDefault(false) }
            if (blocked) return@withApp
            val row = withContext(Dispatchers.IO + NonCancellable) { app.store.box.addWaiting(p.let { if (it.from.isEmpty()) MmsPdu(it.type, it.transaction, from = "Unknown", location = it.location, expiry = it.expiry, size = it.size) else it }, sub) } ?: return@withApp
            // Die Meldung kommt, wenn das Bild da ist, oder wenn es nicht geladen werden konnte.
            if (!app.store.autoLoad || !withContext(Dispatchers.IO) { Sender.load(app, row) }) app.arrived(chatKey(listOf(p.from.ifEmpty { "Unknown" })))
        }
    }
}

/** Kurze Antworten, die andere Apps beim Ablehnen eines Anrufs schicken. */
class RespondService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        val to = intent?.data?.schemeSpecificPart.orEmpty().substringBefore('?').split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val app = applicationContext as App
        CoroutineScope(Dispatchers.Main).launch {
            if (intent?.action == "android.intent.action.RESPOND_VIA_MESSAGE" && text.isNotBlank()) to.forEach { runCatching { Sender.send(app, listOf(it), text) } }
            stopSelf(id)
        }
        return START_NOT_STICKY
    }
}

/** Knöpfe in den Benachrichtigungen. Nicht exportiert, sonst könnte jede App Nachrichten schicken. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.data?.schemeSpecificPart.orEmpty()
        val typed = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY)?.toString().orEmpty()
        val code = intent.getStringExtra("code").orEmpty()
        val action = intent.action
        if (action == COPY) copyCode(context, code)
        withApp(context) { app ->
            app.store.ready.await()
            val store = app.store
            when (action) {
                READ, COPY -> { store.chat(key)?.let { store.read(listOf(it)) }; app.notifier.clear(key) }
                REPLY -> store.chat(key)?.let { c ->
                    if (typed.isNotBlank()) { Sender.send(app, c.addresses, typed, sub = c.last.sub); store.read(listOf(c)); store.reload() }
                    app.notifier.clear(key)
                }
                LATER -> { store.reminders.firstOrNull { it.id == key }?.let { r -> store.remind(Reminder(r.id, r.addresses, r.text, System.currentTimeMillis() + 600_000)) }; app.notifier.clearReminder(key) }
                DONE -> { store.reminders.firstOrNull { it.id == key }?.let(store::reminded); app.notifier.clearReminder(key) }
            }
        }
    }

    companion object {
        const val READ = "com.xaytag.app.READ"; const val COPY = "com.xaytag.app.COPY"; const val REPLY = "com.xaytag.app.REPLY"; const val LATER = "com.xaytag.app.LATER"; const val DONE = "com.xaytag.app.DONE"

        /** Als vertraulich markiert, damit die Tastatur den Code nicht als Vorschau zeigt. */
        fun copyCode(context: Context, code: String) {
            val clip = ClipData.newPlainText("Code", code)
            if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        }
    }
}
