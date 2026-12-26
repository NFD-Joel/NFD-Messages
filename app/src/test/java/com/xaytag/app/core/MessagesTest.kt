package com.xaytag.app.core

import java.io.StringReader
import java.io.StringWriter
import org.junit.Assert.*
import org.junit.Test

class MessagesTest {
    @Test fun codes() {
        mapOf(
            "Your login code is 482 915" to "482915", "Tu código de verificación es 7731. No lo compartas." to "7731", "G-123456 is your Google verification code." to "123456", "BANCO: Su clave OTP es 55012345, valida 5 min" to "55012345",
            "Ihr Bestätigungscode: 9921" to "9921", "Código 2024 para ingresar" to "2024", "Compra por Gs. 150000 aprobada. Código de seguridad 4411" to "4411", "En 2026 tu PIN es 1234" to "1234",
        ).forEach { (t, c) -> assertEquals(t, c, findCode(t)) }
        listOf("Tu saldo es Gs. 150.000", "Compraste 5000 MB por 20000 Gs con tu clave", "Llamame al 0985 555 021", "See you at 1830", "", "Pedido 482915 listo", "Codigo promo: 20.000 Gs de regalo").forEach { assertNull(it, findCode(it)) }
        assertEquals("482 915", niceCode("482915")); assertEquals("7731", niceCode("7731"))
    }

    @Test fun services() {
        listOf("4040", "BANCO", "*2828", "Tigo Py", "").forEach { assertTrue(it, isService(it)) }; listOf("0985555021", "+595985555021", "a@b.com").forEach { assertFalse(it, isService(it)) }
        assertFalse(canReply("BANCO")); assertTrue(canReply("4040")); assertTrue(canReply("+595985555021")); assertFalse(canReply(""))
    }

    @Test fun textLinks() {
        fun l(t: String) = links(t).map { it.kind to t.substring(it.start, it.end) }
        assertEquals(listOf(LinkKind.PLACE to "Calle 14 de Mayo 210"), l("The address is Calle 14 de Mayo 210."))
        assertEquals(listOf(LinkKind.WEB to "https://a.py/x?y=1", LinkKind.MAIL to "ana@example.com"), l("Mira https://a.py/x?y=1, o ana@example.com!"))
        assertEquals("https://example.com/a", links("go to example.com/a now").single().target); assertEquals("+595985555021", links("Call +595 985 555-021 now").single().target); assertEquals("0985555021", links("al 0985555021").single().target)
        listOf("Gs. 1.500.000", "25/12/2026 14:30", "482915", "2026-12-25", "Voy a casa. Llego 8", "3.14").forEach { assertTrue(it + l(it), l(it).isEmpty()) }
        assertEquals(LinkKind.PLACE to "Hauptstraße 12", l("Hauptstraße 12 in Hohenau").single())
    }

    @Test fun mmsRoundTrip() {
        val pic = ByteArray(70_000) { (it * 7).toByte() }
        val d = writeMms("T1a", listOf("+595 985 555021", "0985555300"), "Grüße", listOf(MmsPart("image/jpeg", "foto.jpg", pic), MmsPart("text/plain", "t.txt", "¿Qué tal? 😀".toByteArray())))
        val m = readMms(d)
        assertEquals(MmsPdu.SEND, m.type); assertEquals("T1a", m.transaction); assertEquals(listOf("+595985555021", "0985555300"), m.to); assertEquals("Grüße", m.subject); assertEquals("", m.from)
        assertEquals(listOf("application/smil", "image/jpeg", "text/plain"), m.parts.map { it.type }); assertArrayEquals(pic, m.parts[1].data); assertEquals("foto.jpg", m.parts[1].name); assertEquals("¿Qué tal? 😀", m.parts[2].text); assertEquals("p1", m.parts[1].id)
        assertEquals(MmsPdu.NOTIFY_RESP, readMms(writeReceived("abc")).type); assertEquals(0x81, readMms(writeReceived("abc")).status)
    }

    @Test fun mmsFromNetwork() {
        fun h(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        fun t(s: String) = s.toByteArray().joinToString("") { "%02x".format(it) } + "00"
        // Ankündigung (Absender: 1 + 23 + 1 Zeichen) mit unbekanntem Feld (0x99) dazwischen.
        val n = readMms(h("8c 82 98 ${t("tx9")} 8d 90 89 19 80 ${t("+595985555021/TYPE=PLMN").dropLast(2)}00 8a 80 99 80 8e 03 01 11 70 88 05 81 03 03 f4 80 83 ${t("http://mms/x")}"))
        assertEquals(MmsPdu.NOTIFY, n.type); assertEquals("tx9", n.transaction); assertEquals("http://mms/x", n.location); assertEquals(70000, n.size); assertTrue(n.from.startsWith("+595985555021")); assertTrue(n.expiry > System.currentTimeMillis() / 1000)
        // Nachricht in Latin-1 mit einfachem Inhaltstyp.
        val body = "Señor".toByteArray(Charsets.ISO_8859_1)
        val r = readMms(h("8c 84 8b ${t("id1")} 8d 90 85 04 65 00 00 00 97 ${t("0985555300/TYPE=PLMN")} 96 04 84 48 f6 00 84 a3 01 09 05 03 83 81 84 8e ${t("a.t")}") + body)
        assertEquals("id1", r.id); assertEquals(listOf("0985555300"), r.to); assertEquals("Hö", r.subject); assertEquals(0x65000000L, r.seconds); assertEquals("Señor", r.parts.single().text); assertEquals("a.t", r.parts.single().name)
        // Kaputtes darf nur eine Ausnahme sein, nie hängen.
        val whole = writeMms("T", listOf("1"), "", listOf(MmsPart("text/plain", "a", "hallo".toByteArray())))
        for (k in 0 until whole.size) runCatching { readMms(whole.copyOf(k)) }
        val rnd = java.util.Random(1); repeat(3000) { val x = whole.copyOf(); repeat(4) { x[rnd.nextInt(x.size)] = rnd.nextInt().toByte() }; runCatching { readMms(x) } }
    }

    @Test fun xml() {
        val list = listOf(
            Saved(listOf("+595985555021"), 1766600000123, false, "Hola <Ana> & \"co\"\nZeile 2 😀", read = false, sent = 5), Saved(listOf("BANCO"), 1766600000999, true, "x", failed = true, status = 64),
            Saved(listOf("0985555021", "0985555300"), 1766600001000, false, "Text", mms = true, from = "0985555300", subject = "S", parts = listOf(SavedPart("text/plain", "t.txt", "Text", null), SavedPart("image/png", "a.png", null, ByteArray(500) { it.toByte() }))),
        )
        val w = StringWriter(); SmsXmlWriter(w).apply { start(3); list.forEach(::add); end() }
        val back = ArrayList<Saved>(); assertEquals(3, readSmsXml(StringReader(w.toString())) { back += it })
        assertEquals(list[0], back[0]); assertEquals(list[1], back[1])
        assertEquals(list[2].copy(parts = emptyList()), back[2].copy(parts = emptyList())); assertArrayEquals(list[2].parts[1].data, back[2].parts[1].data); assertEquals("Text", back[2].parts[0].text)
        assertEquals(list.map { it.same }, back.map { it.same })
        javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(w.toString().byteInputStream())
        // So schreibt es die andere App.
        val other = "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><!--File Created By > SMS Backup --><smses count=\"2\"><sms protocol=\"0\" address=\"4040\" date=\"1\" type=\"1\" subject=\"null\" body=\"&#55357;&#56832; ok\" read=\"1\" /><mms msg_box=\"1\" address=\"1~2\" date=\"1766600001000\" m_type=\"132\" sub=\"null\"><parts><part seq=\"-1\" ct=\"application/smil\" text=\"&lt;smil>\" /><part ct=\"text/plain\" name=\"null\" text=\"hi\" /></parts><addrs><addr address=\"2\" type=\"137\" /></addrs></mms></smses>"
        back.clear(); assertEquals(2, readSmsXml(StringReader(other)) { back += it }); assertEquals("😀 ok", back[0].text); assertEquals("2", back[1].from); assertEquals("hi", back[1].text)
        assertEquals(0, readSmsXml(StringReader("hello < world")) { })
    }
}
