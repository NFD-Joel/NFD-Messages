package com.xaytag.app.sms

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SmsMessage
import android.telephony.SubscriptionManager
import androidx.core.content.FileProvider
import com.xaytag.app.App
import com.xaytag.app.core.*
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Bild oder Datei zum Mitschicken. */
class Outgoing(val type: String, val name: String, val data: ByteArray)

/** Senden und Laden über das Netz. Ob es geklappt hat, meldet Android später an [ResultReceiver]. */
object Sender {
    private val next = AtomicInteger((System.currentTimeMillis() / 1000).toInt())

    @Suppress("DEPRECATION")
    fun manager(c: Context, sub: Int): SmsManager {
        val id = if (sub >= 0) sub else SubscriptionManager.getDefaultSmsSubscriptionId()
        return if (Build.VERSION.SDK_INT >= 31) c.getSystemService(SmsManager::class.java).let { if (id >= 0) it.createForSubscriptionId(id) else it } else if (id >= 0) SmsManager.getSmsManagerForSubscriptionId(id) else SmsManager.getDefault()
    }

    /** Android hängt das Ergebnis an den Intent an, deshalb veränderbar. Der Empfänger ist fest und nicht exportiert. */
    private fun result(c: Context, action: String, row: Uri, last: Boolean = true, file: String = "") = PendingIntent.getBroadcast(c, next.incrementAndGet(), Intent(c, ResultReceiver::class.java).setAction(action).setData(row).putExtra("last", last).putExtra("file", file), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_ONE_SHOT)

    fun maxSize(c: Context, sub: Int): Int = runCatching { manager(c, sub).carrierConfigValues?.getInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE, 0) }.getOrNull()?.takeIf { it > 50_000 } ?: 300_000

    /** Mit Anhang oder an eine Gruppe wird es eine MMS, sonst SMS. Gibt zurück, ob alles angenommen wurde. */
    suspend fun send(app: App, addresses: List<String>, text: String, files: List<Outgoing> = emptyList(), sub: Int = -1): Boolean {
        val store = app.store
        val reports = store.reports
        return withContext(Dispatchers.IO) {
            if (files.isEmpty() && (addresses.size == 1 || !store.groupMms)) addresses.map { sms(app, it, text, sub, reports) }.all { it }
            else if (addresses.size > 1 && !store.groupMms) addresses.map { mms(app, listOf(it), text, files, sub) }.all { it }
            else mms(app, addresses, text, files, sub)
        }
    }

    private fun sms(app: App, address: String, text: String, sub: Int, reports: Boolean): Boolean {
        val box = app.store.box
        val m = manager(app, sub)
        val row = box.addSms(address, text, System.currentTimeMillis(), 4, true, sub, status = if (reports) 32 else -1)
        return try {
            val parts = m.divideMessage(text)
            val sent = ArrayList(parts.indices.map { result(app, ResultReceiver.SENT, row, it == parts.lastIndex) })
            val done: ArrayList<PendingIntent?>? = if (reports) ArrayList(parts.indices.map { if (it == parts.lastIndex) result(app, ResultReceiver.DELIVERED, row) else null }) else null
            // Kurznummern verstehen kein Leerzeichen in der Nummer.
            m.sendMultipartTextMessage(if ('@' in address) address else address.filter { it.isDigit() || it in "+*#" }, null, parts, sent, done)
            true
        } catch (e: Exception) { android.util.Log.e("NFD", "SMS", e); box.smsState(row, 5); false }
    }

    private fun file(app: App, name: String) = File(File(app.cacheDir, "mms").apply { mkdirs() }, name)
    private fun shared(app: App, f: File): Uri = FileProvider.getUriForFile(app, app.packageName + ".files", f)

    private fun mms(app: App, addresses: List<String>, text: String, files: List<Outgoing>, sub: Int): Boolean {
        val box = app.store.box
        val parts = files.mapIndexed { i, f -> MmsPart(f.type, f.name.ifEmpty { "file$i" }, f.data) } + if (text.isNotBlank()) listOf(MmsPart("text/plain", "text.txt", text.toByteArray())) else emptyList()
        val row = box.addMms(addresses, null, System.currentTimeMillis(), 4, true, "", parts, sub)
        return try {
            val f = file(app, "out-${UUID.randomUUID()}.pdu")
            f.writeBytes(writeMms("T" + System.currentTimeMillis().toString(16), addresses, "", parts))
            manager(app, sub).sendMultimediaMessage(app, shared(app, f), null, null, result(app, ResultReceiver.MMS_SENT, row, file = f.name))
            true
        } catch (e: Exception) { android.util.Log.e("NFD", "MMS", e); box.mmsState(row, 5); false }
    }

    /** Lädt eine angekündigte MMS. Braucht mobile Daten. */
    fun load(app: App, row: Uri): Boolean {
        val (location, _, sub) = app.store.box.waiting(ContentUris.parseId(row)) ?: return false
        return try {
            val f = file(app, "in-${UUID.randomUUID()}.pdu").apply { createNewFile() }
            manager(app, sub).downloadMultimediaMessage(app, location, shared(app, f), null, result(app, ResultReceiver.LOADED, row, file = f.name))
            true
        } catch (e: Exception) { android.util.Log.e("NFD", "MMS laden", e); false }
    }

    /** Dem Netz sagen, dass die MMS da ist. */
    private fun confirm(app: App, transaction: String, location: String, sub: Int) = runCatching {
        val f = file(app, "ok-${UUID.randomUUID()}.pdu")
        f.writeBytes(writeReceived(transaction))
        val m = manager(app, sub)
        val direct = m.carrierConfigValues?.getBoolean(SmsManager.MMS_CONFIG_NOTIFY_WAP_MMSC_ENABLED, false) == true
        m.sendMultimediaMessage(app, shared(app, f), if (direct) location else null, null, null)
    }

    /** Eine geladene MMS an die Stelle der Ankündigung setzen. Gibt das Gespräch zurück, null wenn es nicht geklappt hat. */
    fun arrived(app: App, row: Uri, data: ByteArray): String? {
        val box = app.store.box
        val (location, transaction, sub) = box.waiting(ContentUris.parseId(row)) ?: return null
        val m = runCatching { readMms(data) }.getOrNull() ?: return null
        if (m.type != MmsPdu.RETRIEVED || m.status != 0 && m.status != MmsPdu.OK || m.parts.isEmpty()) return null
        val from = m.from.ifEmpty { box.addresses(ContentUris.parseId(row)).firstOrNull()?.first.orEmpty() }
        // Ein einziger Empfänger ist man selbst, auch wenn auf der SIM eine andere Nummer steht. Bei mehreren ist einer davon man selbst.
        val own = ownNumbers(app)
        val all = (m.to + m.cc).distinctBy(::addressKey)
        val others = if (all.size < 2) emptyList() else all.filter { a -> addressKey(a) !in own && addressKey(a) != addressKey(from) }
        val group = listOf(from) + others
        val known = group.map { a -> app.store.chats.orEmpty().flatMap { it.addresses }.firstOrNull { addressKey(it) == addressKey(a) } ?: a }
        box.addMms(known, from, System.currentTimeMillis(), 1, false, m.subject, m.parts, sub, m.id)
        box.remove(row)
        confirm(app, transaction, location, sub)
        return chatKey(known)
    }

    @Suppress("DEPRECATION")
    private fun ownNumbers(c: Context): Set<String> = runCatching { c.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList.orEmpty().mapNotNull { it.number }.filter { it.isNotBlank() }.mapTo(HashSet(), ::addressKey) }.getOrDefault(emptySet())
}

/** Der Grund in einfachen Worten. Die Zahlen kommen von Android. */
fun whyNot(mms: Boolean, code: Int, http: Int): String = if (mms) when (code) {
    SmsManager.MMS_ERROR_INVALID_APN -> "Your SIM card has no settings for picture messages (APN)."
    SmsManager.MMS_ERROR_CONFIGURATION_ERROR -> "Android has no settings for picture messages for this SIM card, or they are switched off."
    SmsManager.MMS_ERROR_UNABLE_CONNECT_MMS -> "Your phone got no connection for picture messages from your phone company."
    // Ohne Nummer kam gar keine Antwort, auch wenn Android es gleich nennt.
    SmsManager.MMS_ERROR_HTTP_FAILURE -> if (http > 0) "Your phone company refused the picture message ($http)." else "The picture message server of your phone company does not answer."
    SmsManager.MMS_ERROR_IO_ERROR -> "The picture could not be handed over to Android."
    SmsManager.MMS_ERROR_NO_DATA_NETWORK, SmsManager.MMS_ERROR_DATA_DISABLED -> "No connection for picture messages. Mobile data must be on, Wi-Fi is not enough."
    SmsManager.MMS_ERROR_INVALID_SUBSCRIPTION_ID, SmsManager.MMS_ERROR_INACTIVE_SUBSCRIPTION -> "This SIM card is not active."
    SmsManager.MMS_ERROR_MMS_DISABLED_BY_CARRIER -> "Picture messages are switched off for your phone company."
    else -> "Android gave no exact reason ($code)."
} else when (code) {
    SmsManager.RESULT_ERROR_RADIO_OFF -> "Airplane mode is on."
    SmsManager.RESULT_ERROR_NO_SERVICE -> "No network."
    SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> "Android stopped it because too many messages were sent."
    SmsManager.RESULT_ERROR_FDN_CHECK_FAILURE -> "The SIM card only allows certain numbers."
    else -> "The network did not accept it ($code)."
}

/** Arbeitet eine Meldung des Systems ab, auch wenn die App gerade erst startet. */
fun BroadcastReceiver.withApp(context: Context, work: suspend (App) -> Unit) {
    val app = context.applicationContext as App
    val pending = goAsync()
    CoroutineScope(Dispatchers.Main).launch {
        try { withTimeoutOrNull(9000) { work(app); app.store.flush() } } catch (e: Exception) { android.util.Log.e("NFD", "Empfänger", e) } finally { runCatching { pending.finish() } }
    }
}

/** Ergebnisse vom Senden und Laden. */
class ResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val row = intent.data ?: return
        val ok = resultCode == Activity.RESULT_OK
        val code = resultCode
        val http = intent.getIntExtra(SmsManager.EXTRA_MMS_HTTP_STATUS, 0)
        val last = intent.getBooleanExtra("last", true)
        val f = intent.getStringExtra("file")?.takeIf { it.isNotEmpty() && '/' !in it }?.let { File(File(context.cacheDir, "mms"), it) }
        @Suppress("DEPRECATION") val answer = intent.getByteArrayExtra(SmsManager.EXTRA_MMS_DATA)
        val report = intent.getByteArrayExtra("pdu")
        val format = intent.getStringExtra("format")
        withApp(context) { app ->
            val box = app.store.box
            var failed = false
            var why: String? = null
            var arrived: String? = null
            withContext(Dispatchers.IO) {
                when (intent.action) {
                    // Schlägt ein Teil fehl, bleibt es dabei, auch wenn der letzte durchgeht.
                    SENT -> if (!ok) { box.smsState(row, 5); failed = true; why = whyNot(false, code, 0) } else if (last) box.smsState(row, 2, where = "type=4")
                    DELIVERED -> {
                        val s = report?.let { runCatching { SmsMessage.createFromPdu(it, format)?.status }.getOrNull() }
                        // Nach 3GPP: unter 32 zugestellt, ab 64 endgültig nicht.
                        if (s != null) box.smsState(row, status = if (s < 0x20) 0 else if (s >= 0x40) 64 else 32)
                    }
                    MMS_SENT -> {
                        val a = answer?.let { runCatching { readMms(it) }.getOrNull() }
                        failed = !ok || a != null && a.status != 0 && a.status != MmsPdu.OK
                        if (failed) why = if (!ok) whyNot(true, code, http) else a?.statusText?.ifBlank { null } ?: "Your phone company refused the picture message (${a?.status})."
                        box.mmsState(row, if (failed) 5 else 2, a?.id.orEmpty())
                        f?.delete()
                    }
                    LOADED -> { if (!ok) why = whyNot(true, code, http); if (ok && f != null && f.length() > 0) arrived = Sender.arrived(app, row, f.readBytes()); f?.delete() }
                }
            }
            why?.let { android.util.Log.w("NFD", "${intent.action} $code $http: $it"); app.store.reason((if (intent.action == SENT) "s" else "m") + ContentUris.parseId(row), it) }
            if (intent.action == LOADED || failed) {
                app.store.ready.await()
                // Klappt das Laden nicht, steht die Ankündigung im Gespräch und lässt sich antippen.
                if (intent.action == LOADED) app.arrived(arrived.orEmpty()) else { app.store.reload(); app.notifier.failed() }
            }
        }
    }

    companion object { const val SENT = "com.xaytag.app.SENT"; const val DELIVERED = "com.xaytag.app.DELIVERED"; const val MMS_SENT = "com.xaytag.app.MMS_SENT"; const val LOADED = "com.xaytag.app.LOADED" }
}
