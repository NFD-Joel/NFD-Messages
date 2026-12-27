package com.xaytag.app

import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Telephony
import android.util.SizeF
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import com.xaytag.app.core.*
import com.xaytag.app.data.*
import com.xaytag.app.sms.Notifier
import com.xaytag.app.sms.Sender
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

const val MIN = 60_000L
const val HOUR = 60 * MIN

/** Bedient die App wie ein Nutzer. Bilder landen auf dem Zweig "shots". SMS aus dem simulierten Netz schickt scripts/device-test.sh. */
abstract class Base {
    val inst = InstrumentationRegistry.getInstrumentation()
    val context: Context = inst.targetContext
    val app = context.applicationContext as App
    val box get() = app.store.box
    val device = UiDevice.getInstance(inst)
    val shots = File(context.filesDir, "shots").apply { mkdirs() }
    val center: NotificationManager = context.getSystemService(NotificationManager::class.java)

    fun <T> main(work: () -> T): T { var out: T? = null; inst.runOnMainSync { out = work() }; @Suppress("UNCHECKED_CAST") return out as T }
    fun <T> onMain(work: suspend () -> T): T = runBlocking { withContext(Dispatchers.Main) { work() } }
    fun broken(what: String): Nothing { device.takeScreenshot(File(shots, "FAIL-at-${what.filter { it.isLetterOrDigit() }.take(30)}.png")); throw AssertionError(what) }
    fun waitFor(what: String, ok: () -> Boolean) { repeat(80) { if (ok()) return else Thread.sleep(250) }; broken(what) }
    fun shot(name: String) { device.waitForIdle(); Thread.sleep(700); device.takeScreenshot(File(shots, "$name.png")) }
    fun find(text: String): UiObject2? = device.findObject(By.text(text).pkg(context.packageName)) ?: device.findObject(By.desc(text).pkg(context.packageName))
    fun obj(text: String): UiObject2 { repeat(50) { find(text)?.let { return it }; Thread.sleep(200) }; broken("'$text' nicht gefunden") }
    fun gone(text: String) = waitFor("'$text' noch da") { find(text) == null }
    fun tap(text: String) { repeat(4) { try { obj(text).click(); device.waitForIdle(); return } catch (_: StaleObjectException) { Thread.sleep(200) } }; broken("'$text' nicht antippbar") }
    fun down() { val x = device.displayWidth / 2; val h = device.displayHeight; device.swipe(x, h * 35 / 100, x, h * 70 / 100, 12); device.waitForIdle() }
    fun net(command: String) { android.util.Log.i("NFDCUE", command); Thread.sleep(1200) }
    fun nice(number: String) = main { app.store.pretty(number) }
    fun chat(number: String) = main { app.store.chat(chatKey(listOf(number))) }

    fun launch() { context.startActivity(Intent(context, AppActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); obj("Settings"); device.waitForIdle() }

    fun messageApp(on: Boolean) {
        device.executeShellCommand("cmd role add-role-holder android.app.role.SMS ${if (on) context.packageName else "com.android.messaging"}")
        waitFor("Nachrichten-App nicht umgestellt") { app.store.isDefault == on }
        // Auch andere Apps müssen sie so finden.
        if (on) waitFor("Android findet die Nachrichten-App nicht") { Telephony.Sms.getDefaultSmsPackage(context) == context.packageName }
    }

    /** Kontakte darf die App selbst nur lesen. */
    private fun <T> asShell(work: () -> T): T { inst.uiAutomation.adoptShellPermissionIdentity("android.permission.WRITE_CONTACTS", "android.permission.READ_CONTACTS"); try { return work() } finally { inst.uiAutomation.dropShellPermissionIdentity() } }

    fun wipe() {
        context.contentResolver.delete(Telephony.Sms.CONTENT_URI, null, null); context.contentResolver.delete(Telephony.Mms.CONTENT_URI, null, null)
        asShell { context.contentResolver.delete(ContactsContract.RawContacts.CONTENT_URI, null, null) }
        main {
            val s = app.store
            s.deleteForever(s.trash); s.planned.forEach(s::unplan); s.reminders.forEach(s::reminded); s.setFlags(s.flags.keys) { Flags() }
            s.showAccents(true); s.startWith("chats"); s.useMms(true); s.useGroupMms(true); s.hushServices(false); s.askReports(true); app.notifier.open = null
        }
        box.blocked().forEach(box::unblock)
        onMain { app.store.reload() }
        main { app.store.refresh() }
        waitFor("nicht leer") { main { app.store.chats?.isEmpty() == true && app.store.people.isEmpty() && app.store.blocked.isEmpty() } }
        center.cancelAll()
    }

    fun person(name: String, number: String) = asShell {
        val id = android.content.ContentUris.parseId(context.contentResolver.insert(ContactsContract.RawContacts.CONTENT_URI, ContentValues().apply { putNull("account_type") })!!)
        context.contentResolver.insert(ContactsContract.Data.CONTENT_URI, ContentValues().apply { put("raw_contact_id", id); put("mimetype", ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE); put("data1", name) })
        context.contentResolver.insert(ContactsContract.Data.CONTENT_URI, ContentValues().apply { put("raw_contact_id", id); put("mimetype", ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE); put("data1", number); put("data2", 2) })
    }

    fun picture(): ByteArray = ByteArrayOutputStream().also { o ->
        val b = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888); val c = Canvas(b); c.drawColor(0xFF9FB4C4.toInt())
        val p = android.graphics.Paint(); p.color = 0xFF5E7A68.toInt(); c.drawRect(0f, 380f, 900f, 600f, p); p.color = 0xFFF2E3B8.toInt(); c.drawCircle(700f, 140f, 60f, p); b.compress(Bitmap.CompressFormat.JPEG, 85, o)
    }.toByteArray()

    fun seed() {
        person("Ana Benítez", "0985 555 021"); person("Workshop", "0985 555 300"); person("Martin Krause", "+49 171 5550100"); person("Papa", "0985 555 001")
        val now = System.currentTimeMillis(); val ana = "+595985555021"
        fun sms(a: String, t: String, ago: Long, box: Int = 1, read: Boolean = true, status: Int = -1) = this.box.addSms(a, t, now - ago, box, read, status = status)
        sms(ana, "Are you still at the workshop?", 26 * HOUR); sms(ana, "Yes, until six", 26 * HOUR - 2 * MIN, 2, status = 0)
        sms(ana, "Can you bring the drill? The address is Calle 14 de Mayo 210", 20 * MIN); sms(ana, "Sure. Does seven work?", 12 * MIN, 2, status = 0); sms(ana, "Perfect, see you at seven then!", 5 * MIN, read = false); sms(ana, "👍", 4 * MIN, read = false)
        sms("0985555300", "The motor is ready", 50 * MIN, 2); sms("+491715550100", "Can you call me back later?", 90 * MIN, read = false); sms("0985555014", "Is this still available?", 3 * HOUR)
        box.addMms(listOf("0985555001"), null, now - 28 * HOUR, 2, true, "", listOf(MmsPart("image/jpeg", "foto.jpg", picture()), MmsPart("text/plain", "t.txt", "Our new tree".toByteArray())))
        sms("4040", "Your login code is 482 915", 15 * MIN, read = false); sms("BANCO", "Compra aprobada por Gs. 150.000 en SUPER", 5 * HOUR); sms("2828", "Only today: double data on every top-up", 30 * HOUR)
        sms("0985555130", "Order number 5?", 100 * HOUR, 5)
        box.addMms(listOf("0985555300", "0985555001"), "0985555001", now - 52 * HOUR, 1, true, "", listOf(MmsPart("text/plain", "t.txt", "Lunch at twelve?".toByteArray())))
        onMain { app.store.reload() }; main { app.store.refresh() }
        waitFor("nicht geladen") { main { app.store.people.size == 4 && app.store.chats?.size == 10 } }
    }

    @Before fun setUp() { device.wakeUp(); device.pressHome(); onMain { app.store.ready.await() }; messageApp(true); wipe() }
}

@RunWith(AndroidJUnit4::class)
class DeviceTest : Base() {
    @Test fun looks() {
        seed()
        main { app.store.setFlags(listOf(chatKey(listOf("0985555300")))) { it.copy(pinned = true) }; app.store.plan(Planned("p", listOf("0985555021"), "Happy birthday!", System.currentTimeMillis() + 9 * HOUR, -1)); app.store.remind(Reminder("r", listOf("0985555014"), "Is this still available?", System.currentTimeMillis() + HOUR)); app.store.block(listOf("0985555077"), true) }
        try {
            for (mode in listOf("light", "dark")) {
                device.executeShellCommand("cmd uimode night ${if (mode == "dark") "yes" else "no"}")
                launch(); obj("Workshop"); shot("01-chats-$mode")
                tap("Ana Benítez"); obj("Yesterday"); obj("Message").click(); device.executeShellCommand("input text Bin%sunterwegs"); obj("13/160"); shot("02-talk-$mode"); device.pressBack()
                obj("Yes, until six").longClick(); obj("1 selected"); shot("03-select-$mode"); device.pressBack(); gone("1 selected")
                tap("Ana Benítez"); obj("Mute"); shot("04-info-$mode"); device.pressBack(); obj("Bin unterwegs").text = ""; tap("Back")
                tap("Papa"); obj("Our new tree"); shot("05-picture-$mode"); tap("Photo"); obj("Save"); shot("06-viewer-$mode"); down(); gone("Share"); tap("Back")
                tap("Services"); obj("Codes"); shot("07-services-$mode"); tap("Scheduled"); obj("Happy birthday!", true); shot("08-scheduled-$mode")
                tap("Settings"); obj("Color accents"); shot("09-settings-$mode"); tap("Back"); tap("Chats"); tap("New message"); obj("Martin Krause"); shot("10-new-$mode"); device.pressBack(); find("Back")?.click()
                tap("Archive"); obj("The archive is empty"); tap("Chats")
            }
        } finally { device.executeShellCommand("cmd uimode night no") }
    }
    private fun obj(text: String, part: Boolean) { waitFor("'$text' fehlt") { device.findObject(By.textContains(text)) != null } }

    @Test fun receive() {
        seed(); device.pressHome()
        net("sms 0985555021 Bist du da?")
        waitFor("nicht angekommen") { chat("0985555021")?.last?.text == "Bist du da?" }
        waitFor("nicht gemeldet") { center.activeNotifications.any { it.tag == chatKey(listOf("0985555021")) && it.notification.channelId == Notifier.CHATS } }
        shot("20-headsup")
        net("sms 5050 Your code is 771204")
        waitFor("Code nicht gemeldet") { center.activeNotifications.any { it.notification.channelId == Notifier.CODES && it.notification.actions[0].title == "Copy 771 204" } }
        device.openNotification(); Thread.sleep(1500); shot("21-shade")
        center.activeNotifications.first { it.notification.channelId == Notifier.CODES }.notification.actions[0].actionIntent.send()
        waitFor("Code nicht gelesen") { chat("5050")?.unread == 0 }
        device.pressBack(); launch()
        assertEquals("771204", main { context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() })
        // Antworten aus der Benachrichtigung.
        val reply = center.activeNotifications.first { it.tag == chatKey(listOf("0985555021")) }.notification.actions[0]
        val fill = Intent().also { android.app.RemoteInput.addResultsToIntent(reply.remoteInputs, it, android.os.Bundle().apply { putCharSequence(reply.remoteInputs[0].resultKey, "Ja!") }) }
        reply.actionIntent.send(context, 0, fill)
        waitFor("Antwort fehlt") { chat("0985555021")?.last?.let { it.mine && it.text == "Ja!" } == true }
        waitFor("nicht gesendet") { chat("0985555021")?.last?.state in listOf(State.SENT, State.DELIVERED) }
        waitFor("Meldung noch da") { center.activeNotifications.none { it.tag == chatKey(listOf("0985555021")) } }
        // Offenes Gespräch: keine Meldung, gleich gelesen.
        tap("Ana Benítez"); obj("Ja!"); net("sms 0985555021 Super"); obj("Super"); waitFor("nicht gelesen") { chat("0985555021")?.unread == 0 }; assertTrue(center.activeNotifications.none { it.tag == chatKey(listOf("0985555021")) }); shot("22-live")
    }

    @Test fun sendAndDraft() {
        seed(); launch(); tap("New message"); obj("Name or number").click(); device.executeShellCommand("input text 0985555400"); tap("Write to ${nice("0985555400")}")
        obj("Message").click(); device.executeShellCommand("input text Hallo"); obj("5/160"); tap("Send")
        waitFor("nicht gesendet") { chat("0985555400")?.last?.state in listOf(State.SENT, State.DELIVERED) }
        obj("Hallo"); obj("Message").click(); device.executeShellCommand("input text Entwurf"); device.pressBack(); tap("Back")
        waitFor("Entwurf fehlt") { device.findObject(By.text("Draft: Entwurf")) != null }; shot("23-draft"); tap(nice("0985555400")); obj("Entwurf")
        // Lange Texte in mehreren Teilen.
        onMain { Sender.send(app, listOf("0985555401"), "ä".repeat(200) + "😀") }
        waitFor("lange SMS nicht gesendet") { chat("0985555401")?.last?.state in listOf(State.SENT, State.DELIVERED) }
        context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:+595%20985%20555021?body=Hola%20Ana")).setPackage(context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); obj("Hola Ana"); obj("Ana Benítez")
    }

    @Test fun deleteAndRestore() {
        seed(); launch(); val before = main { app.store.chats!!.size }
        tap("Ana Benítez"); obj("Sure. Does seven work?").longClick(); tap("Delete"); obj("Message deleted"); gone("Sure. Does seven work?"); tap("Undo"); obj("Sure. Does seven work?"); tap("Back")
        waitFor("Zeit verändert") { box.messages(chat("0985555021")!!.thread, 50, false).map { it.time }.let { it == it.sortedDescending() && it.size == 6 } }
        obj("Papa").longClick(); obj("1 selected"); shot("24-chats-select"); tap("Delete"); obj("Papa moved to trash"); assertEquals(before - 1, main { app.store.chats!!.size })
        tap("Settings"); device.swipe(500, 1900, 500, 300, 20); tap("1 entry"); obj("Papa"); shot("25-trash"); tap("Restore all"); waitFor("nicht zurück") { chat("0985555001") != null }
        val m = chat("0985555001")!!.last
        assertEquals("Our new tree", m.text); assertTrue(m.mine); assertArrayEquals(picture(), context.contentResolver.openInputStream(box.partUri(m.files.single().id))!!.use { it.readBytes() })
        tap("Back"); tap("Back"); obj("Workshop").longClick(); tap("Archive"); gone("Workshop"); tap("Archive"); obj("Workshop")
        net("sms 0985555300 Wieder da"); waitFor("bleibt im Archiv") { main { !app.store.flag(chatKey(listOf("0985555300"))).archived } }
    }

    @Test fun backupRoundTrip() {
        seed()
        val file = File(context.cacheDir, "b.xml"); var n = 0
        file.bufferedWriter().use { w -> SmsXmlWriter(w).run { start(15); box.each(main { app.store.chats!! }) { add(it); n++ }; end() } }
        assertEquals(15, n)
        val old = main { app.store.chats!!.associate { c -> c.key to Triple(c.last.text, c.last.state, c.last.time / 1000) } }
        assertEquals("Nothing new, 15 already here", onMain { app.store.import(Uri.fromFile(file)) })
        context.contentResolver.delete(Telephony.Sms.CONTENT_URI, null, null); context.contentResolver.delete(Telephony.Mms.CONTENT_URI, null, null); onMain { app.store.reload() }
        assertEquals("15 messages added", onMain { app.store.import(Uri.fromFile(file)) })
        assertEquals(old, main { app.store.chats!!.associate { c -> c.key to Triple(c.last.text, c.last.state, c.last.time / 1000) } })
        val g = main { app.store.chats!!.single { it.addresses.size == 2 } }; assertEquals("0985555001", box.messages(g.thread, 5, true).single().from)
    }

    @Test fun later() {
        seed()
        main { app.store.plan(Planned("a", listOf("0985555021"), "Geplant", System.currentTimeMillis() + 2500, -1)); app.store.plan(Planned("b", listOf("0985555300"), "Zu alt", System.currentTimeMillis() - 5 * HOUR, -1)); app.store.remind(Reminder("r", listOf("0985555014"), "Is this still available?", System.currentTimeMillis() + 2500)) }
        waitFor("nicht gesendet") { chat("0985555021")?.last?.text == "Geplant" }
        waitFor("nicht erinnert") { center.activeNotifications.any { it.id == Notifier.REMIND_ID } }
        // Was viel zu spät käme, geht nicht von selbst raus.
        assertEquals("The motor is ready", chat("0985555300")!!.last.text); assertTrue(main { app.store.planned.single().let { it.id == "b" && it.missed } })
        launch(); tap("Scheduled"); obj("Send later"); shot("26-missed"); tap("Workshop"); tap("Send now"); waitFor("nicht gesendet") { chat("0985555300")?.last?.text == "Zu alt" }
        tap("Done"); waitFor("Erinnerung bleibt") { center.activeNotifications.none { it.id == Notifier.REMIND_ID } }
        tap("Chats"); tap("Workshop"); obj("Message").click(); device.executeShellCommand("input text Morgen"); obj("Send").longClick(); obj("Send later"); shot("27-schedule"); tap("In 1 hour"); waitFor("nicht geplant") { main { app.store.planned.singleOrNull()?.text == "Morgen" } }
        obj("Message")
    }

    @Test fun blocking() {
        seed(); box.block("0985555077"); net("sms 0985555077 Werbung"); net("sms 0985555078 Hallo")
        waitFor("nichts angekommen") { chat("0985555078") != null }; assertNull(chat("0985555077"))
    }

    /** MMS gibt es im simulierten Netz nicht. Ankündigung und Inhalt kommen deshalb von hier. */
    @Test fun pictureMessage() {
        seed(); main { app.store.loadAlone(false) }
        try {
            val row = box.addWaiting(MmsPdu(MmsPdu.NOTIFY, "tx1", from = "0985555021", location = "http://mms.example/1", expiry = System.currentTimeMillis() / 1000 + 9999), -1)!!
            assertNull(box.addWaiting(MmsPdu(MmsPdu.NOTIFY, "tx1", from = "0985555021", location = "http://mms.example/1"), -1))
            onMain { app.arrived(chatKey(listOf("0985555021"))) }
            assertEquals(State.WAITING, chat("0985555021")!!.last.state)
            launch(); tap("Ana Benítez"); obj("Picture message"); shot("28-waiting")
            val pdu = writeMms("tx1", listOf("0985555999"), "", listOf(MmsPart("image/jpeg", "a.jpg", picture()), MmsPart("text/plain", "t.txt", "Schau".toByteArray()))).also { it[1] = 0x84.toByte() }
            assertEquals(chatKey(listOf("0985555021")), Sender.arrived(app, row, pdu)); onMain { app.store.reload() }
            obj("Schau"); obj("Photo"); gone("Picture message"); shot("29-mms")
            // Kaputtes ersetzt nichts.
            val two = box.addWaiting(MmsPdu(MmsPdu.NOTIFY, "tx2", from = "0985555021", location = "http://mms.example/2"), -1)!!
            assertNull(Sender.arrived(app, two, byteArrayOf(1, 2, 3))); assertNotNull(box.waiting(android.content.ContentUris.parseId(two)))
            assertFalse(onMain { Sender.send(app, listOf("0985555021"), "Bild", listOf(com.xaytag.app.sms.Outgoing("image/jpeg", "x.jpg", picture()))) } && chat("0985555021") == null)
        } finally { main { app.store.loadAlone(true) } }
    }

    /** Durch das ganze Netz: scripts/mmsc.py nimmt die MMS an und gibt sie wieder heraus. */
    @Test fun mmsNetwork() {
        seed()
        assertTrue(onMain { Sender.send(app, listOf("0985555300"), "Mit Bild", listOf(com.xaytag.app.sms.Outgoing("image/jpeg", "x.jpg", picture()))) })
        fun sent() = chat("0985555300")?.last?.let { it.text == "Mit Bild" && it.state != State.SENDING } == true
        repeat(4) { if (!sent()) runCatching { waitFor("sendet noch", ::sent) } }
        val m = chat("0985555300")!!.last
        assertEquals("Grund: ${main { app.store.reasons[m.key] }}", State.SENT, m.state)
        val row = box.addWaiting(MmsPdu(MmsPdu.NOTIFY, "tx7", from = "0985555001", location = "http://10.0.2.2:8090/pic"), -1)!!
        assertTrue(Sender.load(app, row))
        repeat(4) { if (chat("0985555001")?.last?.text != "Mit Bild") runCatching { waitFor("lädt noch") { chat("0985555001")?.last?.text == "Mit Bild" } } }
        val back = chat("0985555001")!!.last
        assertEquals("Mit Bild", back.text); assertFalse(back.mine); assertArrayEquals(picture(), context.contentResolver.openInputStream(box.partUri(back.files.single().id))!!.use { it.readBytes() })
        launch(); tap("Papa"); obj("Mit Bild"); shot("34-mms-network")
    }

    /** Ohne MMS gehen Bilder an eine andere App. CatchActivity spielt hier die Mail-App. */
    @Test fun picturesElsewhere() {
        seed(); main { app.store.useMms(false) }
        val before = box.messages(chat("0985555001")!!.thread, 50, false).size
        val uri = context.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply { put("_display_name", "garten.jpg"); put("mime_type", "image/jpeg") })!!
        context.contentResolver.openOutputStream(uri)!!.use { it.write(picture()) }
        context.startActivity(Intent(Intent.ACTION_SEND).setPackage(context.packageName).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TEXT, "Garten").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        tap("Papa"); obj("Photo to send"); assertNull(find("MMS")); tap("Send"); obj("Send picture with"); obj("Mail"); assertNull(find("WhatsApp")); shot("36-ways")
        tap("Mail")
        fun caught() = device.findObject(By.textStartsWith("CAUGHT"))?.text
        waitFor("nichts angekommen") { caught() != null }
        val got = caught()!!; shot("37-caught")
        assertTrue(got, "action=android.intent.action.SEND " in got && "files=1" in got && "text=Garten" in got && "picture=900x600" in got)
        device.pressBack(); obj("Continue in the other app"); gone("Photo to send"); tap("Undo"); obj("Photo to send"); obj("Garten")
        // Nichts davon ging über das Netz.
        assertEquals(before, box.messages(chat("0985555001")!!.thread, 50, false).size)
        tap("Remove photo"); device.findObject(By.text("Garten")).text = ""; tap("Back")
        // Eine nicht gesendete MMS bietet dieselben Wege an.
        box.addMms(listOf("0985555001"), null, System.currentTimeMillis(), 5, true, "", listOf(MmsPart("image/jpeg", "x.jpg", picture()), MmsPart("text/plain", "t.txt", "Alt".toByteArray())))
        obj("New message"); onMain { app.store.reload() }; Thread.sleep(800); tap("Papa"); tap("Alt"); obj("Send picture with"); device.pressBack(); gone("Send picture with")
        // Gruppen bekommen einzelne SMS.
        onMain { Sender.send(app, listOf("0985555021", "0985555300"), "An alle") }
        waitFor("nicht einzeln gesendet") { chat("0985555021")?.last?.text == "An alle" && chat("0985555300")?.last?.text == "An alle" }
        assertEquals("491715550100", main { app.store.international("+49 171 5550100") })
        launch(); tap("Settings"); obj("Color accents"); device.findObject(By.scrollable(true)).scrollUntil(androidx.test.uiautomator.Direction.DOWN, androidx.test.uiautomator.Until.findObject(By.text("Send pictures as MMS"))); shot("38-settings"); assertNull(find("Group messages"))
        context.contentResolver.delete(uri, null, null)
    }

    /** Hängt eine MMS, sagt die App warum. */
    @Test fun slowPicture() {
        seed()
        box.addMms(listOf("0985555001"), null, System.currentTimeMillis() - 7 * 60_000, 4, true, "", listOf(com.xaytag.app.core.MmsPart("image/jpeg", "x.jpg", picture()), com.xaytag.app.core.MmsPart("text/plain", "t.txt", "Hängt".toByteArray())))
        main { app.store }.let { kotlinx.coroutines.runBlocking { it.reload() } }
        launch(); tap("Papa"); obj("Hängt")
        waitFor("Hinweis fehlt") { device.hasObject(By.textStartsWith("Still sending.")) }
        shot("35-slow")
    }

    @Test fun searchGroupService() {
        seed(); launch(); tap("Search"); obj("Name, number or text"); device.executeShellCommand("input text drill"); obj("Ana Benítez"); shot("30-search"); tap("Clear"); device.executeShellCommand("input text tree"); obj("You to Papa"); device.pressBack(); find("Back")?.click()
        tap("New message"); device.pressBack(); obj("Papa").longClick(); tap("Workshop"); obj("2 selected"); shot("31-group"); tap("Write to group"); obj("2 people"); obj("Lunch at twelve?"); tap("Back")
        tap(nice("0985555014")); tap(nice("0985555014")); tap("Show under Services"); tap("Back"); tap("Back"); gone(nice("0985555014")); tap("Services"); obj(nice("0985555014"))
        tap("BANCO"); obj("You can't reply to this sender."); shot("32-service")
    }

    @Test fun setup() {
        messageApp(false)
        context.startActivity(Intent(context, AppActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); obj("Use as message app"); shot("33-setup")
    }

    @Test fun widget() {
        seed(); var problems = ""
        val rows = main { Widgets.rows(app) }
        for ((name, size) in listOf("4x2" to SizeF(374f, 225f), "4x3" to SizeF(374f, 330f), "4x1" to SizeF(374f, 110f))) for (dark in listOf(false, true)) main {
            val c = context.createConfigurationContext(android.content.res.Configuration(context.resources.configuration).apply { uiMode = if (dark) 0x21 else 0x11 })
            val v = Widgets.messages(c, rows, true, size).apply(c, FrameLayout(c)); val d = c.resources.displayMetrics.density
            v.measure(View.MeasureSpec.makeMeasureSpec((size.width * d).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((size.height * d).toInt(), View.MeasureSpec.EXACTLY)); v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            var items = 0
            fun check(x: View) { if (x.visibility != View.VISIBLE) return; if (x.id == R.id.item) items++; if (x is TextView && x.text.isNotEmpty() && x.layout != null && x.layout.height > x.height) problems += "$name: '${x.text}' abgeschnitten\n"; if (x is ViewGroup) for (i in 0 until x.childCount) check(x.getChildAt(i)) }
            check(v); if (name == "4x2" && items != 3) problems += "4x2 zeigt $items\n"
            val b = Bitmap.createBitmap(v.measuredWidth, v.measuredHeight, Bitmap.Config.ARGB_8888); v.draw(Canvas(b)); File(shots, "40-widget-$name-${if (dark) "dark" else "light"}.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        assertEquals("", problems)
    }
}

/** Viele Einträge für die Messung im Skript. Läuft nur mit -e seed yes. */
@RunWith(AndroidJUnit4::class)
class PerfSeed : Base() {
    @Test fun fill() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("seed") == "yes")
        for (i in 0 until 60) person("Person ${('A' + i % 26)} $i", "0985%06d".format(i * 37))
        val now = System.currentTimeMillis()
        val threads = (0 until 120).associateWith { box.thread(listOf("0985%06d".format(it * 37))) }
        for (i in 0 until 6000) { val p = if (i % 3 == 0) 0 else i % 120; context.contentResolver.insert(Telephony.Sms.CONTENT_URI, ContentValues().apply { put("address", "0985%06d".format(p * 37)); put("thread_id", threads.getValue(p)); put("body", "Nachricht $i mit etwas Text, damit es realistisch aussieht. " + "Mehr ".repeat(i % 12)); put("date", now - i * 40 * MIN); put("type", 1 + i % 2); put("read", 1) }) }
        Thread.sleep(3000)
    }
}
