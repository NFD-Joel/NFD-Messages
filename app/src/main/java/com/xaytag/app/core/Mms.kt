package com.xaytag.app.core

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/** Anhang oder Text einer MMS. */
class MmsPart(val type: String, val name: String, val data: ByteArray, val charset: Charset = Charsets.UTF_8, val id: String = "") {
    val isText get() = type.equals("text/plain", true)
    val isLayout get() = type.equals("application/smil", true)
    val text: String get() = String(data, charset)
}

/** Eine MMS, so wie sie über das Netz geht. Nur die Felder, die gebraucht werden. */
class MmsPdu(
    val type: Int, val transaction: String = "", val id: String = "", val from: String = "", val to: List<String> = emptyList(), val cc: List<String> = emptyList(),
    val subject: String = "", val location: String = "", val seconds: Long = 0, val expiry: Long = 0, val size: Long = 0, val status: Int = 0, val statusText: String = "", val parts: List<MmsPart> = emptyList(),
) {
    companion object { const val SEND = 0x80; const val SEND_CONF = 0x81; const val NOTIFY = 0x82; const val NOTIFY_RESP = 0x83; const val RETRIEVED = 0x84; const val DELIVERY = 0x86; const val OK = 0x80 }
}

private val TYPES = mapOf(
    0x02 to "text/html", 0x03 to "text/plain", 0x06 to "text/x-vcalendar", 0x07 to "text/x-vcard", 0x0C to "multipart/mixed", 0x0F to "multipart/alternative", 0x1D to "image/gif", 0x1E to "image/jpeg", 0x1F to "image/tiff", 0x20 to "image/png", 0x21 to "image/vnd.wap.wbmp",
    0x23 to "application/vnd.wap.multipart.mixed", 0x26 to "application/vnd.wap.multipart.alternative", 0x27 to "application/xml", 0x33 to "application/vnd.wap.multipart.related",
)
private val CHARSETS = mapOf(3 to Charsets.US_ASCII, 4 to Charsets.ISO_8859_1, 106 to Charsets.UTF_8, 1000 to Charsets.UTF_16BE, 1015 to Charsets.UTF_16)

private class Reader(val b: ByteArray, var at: Int = 0, val end: Int = b.size) {
    val more get() = at < end
    fun peek() = if (at < end) b[at].toInt() and 0xFF else throw IllegalArgumentException("MMS zu kurz")
    fun byte() = peek().also { at++ }
    fun uintvar(): Int { var v = 0L; repeat(5) { val x = byte(); v = v shl 7 or (x and 0x7F).toLong(); if (x and 0x80 == 0) { require(v <= Int.MAX_VALUE); return v.toInt() } }; throw IllegalArgumentException("uintvar") }
    fun length() = byte().let { if (it < 31) it else if (it == 31) uintvar() else throw IllegalArgumentException("Länge") }
    fun bytes(n: Int): ByteArray { require(n >= 0 && at + n <= end) { "MMS zu kurz" }; return b.copyOfRange(at, at + n).also { at += n } }
    fun part(n: Int): Reader { require(n >= 0 && at + n <= end) { "MMS zu kurz" }; return Reader(b, at, at + n).also { at += n } }
    fun raw(): ByteArray { val s = at; while (byte() != 0) Unit; return b.copyOfRange(s, at - 1) }
    /** Text bis zur Null. Ein Anführungszeichen davor gehört nicht dazu. */
    fun text(cs: Charset = Charsets.UTF_8): String {
        if (peek() == 0x7F || peek() == '"'.code) at++
        return String(raw(), cs)
    }
    fun integer(): Long { val x = byte(); if (x and 0x80 != 0) return (x and 0x7F).toLong(); require(x in 1..8) { "Zahl" }; return bytes(x).fold(0L) { v, c -> v shl 8 or (c.toLong() and 0xFF) } }
    /** Text, dem Länge und Zeichensatz vorangehen können. */
    fun encoded(): String {
        if (peek() > 31) return text()
        val r = part(length())
        if (!r.more) return ""
        val cs = CHARSETS[r.integer().toInt()] ?: Charsets.UTF_8
        val rest = r.bytes(r.end - r.at)
        // UTF-16 enthält selbst Nullen, deshalb zählt hier die Länge.
        return String(rest, cs).trimEnd('\u0000')
    }
    fun skip() { val x = peek(); if (x < 32) { val n = length(); bytes(n) } else if (x < 128) raw() else at++ }
}

private fun address(s: String) = s.substringBefore("/TYPE=").trim()

private class Type(val name: String, val charset: Charset?, val file: String)

private fun contentType(r: Reader): Type {
    fun media(x: Reader) = if (x.peek() >= 0x80) TYPES[x.integer().toInt()] ?: "application/octet-stream" else if (x.peek() < 32) x.integer().let { TYPES[it.toInt()] ?: "application/octet-stream" } else x.text()
    if (r.peek() >= 32) return Type(media(r), null, "")
    val x = r.part(r.length())
    val name = media(x)
    var cs: Charset? = null
    var file = ""
    runCatching {
        while (x.more) {
            val p = if (x.peek() >= 0x80) x.integer().toInt() else { val key = x.text().lowercase(); if (key == "name") 0x05 else if (key == "charset") 0x01 else -1 }
            when (p) {
                0x01 -> cs = if (x.peek() in 32..127) runCatching { Charset.forName(x.text()) }.getOrNull() else CHARSETS[x.integer().toInt()]
                0x05, 0x06, 0x17, 0x18 -> file = if (x.peek() > 31) x.text() else x.encoded()
                else -> x.skip()
            }
        }
    }
    return Type(name, cs, file)
}

/** Liest eine MMS. Unbekannte Felder werden übersprungen. Wirft eine Ausnahme, wenn sie kaputt ist. */
fun readMms(data: ByteArray): MmsPdu {
    val r = Reader(data)
    var type = 0; var tid = ""; var id = ""; var from = ""; var subject = ""; var location = ""; var date = 0L; var expiry = 0L; var size = 0L; var status = 0; var statusText = ""
    val to = ArrayList<String>(); val cc = ArrayList<String>(); val parts = ArrayList<MmsPart>()
    while (r.more) {
        val head = r.byte()
        if (head < 0x80) { r.at--; r.raw(); r.skip(); continue }
        when (head and 0x7F) {
            0x0C -> type = r.byte()
            0x18 -> tid = r.text()
            0x0B -> id = r.text()
            0x03 -> location = r.text()
            0x05 -> date = r.integer()
            0x08 -> { val x = r.part(r.length()); val kind = x.byte(); expiry = x.integer().let { if (kind == 0x81) System.currentTimeMillis() / 1000 + it else it } }
            0x0E -> size = r.integer()
            0x09 -> { val x = r.part(r.length()); if (x.byte() == 0x80 && x.more) from = address(x.encoded()) }
            0x17 -> to += address(r.encoded())
            0x02 -> cc += address(r.encoded())
            0x16 -> subject = r.encoded()
            0x12, 0x15, 0x19 -> status = r.byte()
            0x13, 0x1A -> statusText = r.encoded()
            0x04 -> { val t = contentType(r); if (r.more) parts += if ("multipart" in t.name) body(r) else listOf(MmsPart(t.name, t.file, r.bytes(r.end - r.at), t.charset ?: Charsets.UTF_8)); r.at = r.end }
            else -> r.skip()
        }
    }
    require(type != 0) { "Keine MMS" }
    return MmsPdu(type, tid, id, from, to, cc, subject, location, date, expiry, size, status, statusText, parts)
}

private fun body(r: Reader): List<MmsPart> {
    val out = ArrayList<MmsPart>()
    repeat(r.uintvar()) {
        if (!r.more) return out
        val headers = r.uintvar(); val length = r.uintvar()
        val h = r.part(headers)
        val t = contentType(h)
        var name = t.file; var cid = ""
        runCatching {
            while (h.more) {
                val f = h.byte()
                when {
                    f == 0x8E -> h.text().let { if (name.isEmpty()) name = it }
                    f == 0xC0 -> cid = h.text().trim('<', '>', '"')
                    f < 0x80 -> { h.at--; val key = h.text().lowercase(); val v = h.text(); if (key == "content-id") cid = v.trim('<', '>'); if (key == "content-location" && name.isEmpty()) name = v }
                    else -> h.skip()
                }
            }
        }
        if ("multipart" in t.name) out += body(r.part(length)) else out += MmsPart(t.name, name, r.bytes(length), t.charset ?: Charsets.UTF_8, cid)
    }
    return out
}

private class Writer {
    val o = ByteArrayOutputStream()
    fun b(vararg x: Int) { x.forEach(o::write) }
    fun text(s: String) { val d = s.toByteArray(); if (d.isNotEmpty() && d[0].toInt() and 0x80 != 0) o.write(0x7F); o.write(d); o.write(0) }
    fun uintvar(v: Int) { var n = 28; while (n > 0 && v shr n == 0) n -= 7; while (n > 0) { o.write(v shr n and 0x7F or 0x80); n -= 7 }; o.write(v and 0x7F) }
    fun sized(d: ByteArray) { if (d.size < 31) o.write(d.size) else { o.write(31); uintvar(d.size) }; o.write(d) }
    fun encoded(s: String) = sized(Writer().apply { b(0x80 or 106); text(s) }.o.toByteArray())
    fun long(v: Long) { var n = 1; while (n < 8 && v shr (8 * n) != 0L) n++; o.write(n); for (i in n - 1 downTo 0) o.write((v shr (8 * i)).toInt() and 0xFF) }
}

/** Eine MMS zum Senden. */
fun writeMms(transaction: String, to: List<String>, subject: String, parts: List<MmsPart>): ByteArray = Writer().apply {
    b(0x8C, MmsPdu.SEND, 0x98); text(transaction)
    b(0x8D, 0x92, 0x85); long(System.currentTimeMillis() / 1000)
    b(0x89, 1, 0x81)
    to.forEach { b(0x97); encoded(if ('@' in it) it else it.filter { c -> c.isDigit() || c == '+' } + "/TYPE=PLMN") }
    if (subject.isNotBlank()) { b(0x96); encoded(subject) }
    b(0x8A, 0x80, 0x8F, 0x81, 0x86, 0x81, 0x90, 0x81, 0x84)
    sized(Writer().apply { b(0xB3, 0x8A); text("<smil>"); b(0x89); text("application/smil") }.o.toByteArray())
    val all = listOf(MmsPart("application/smil", "smil.xml", layout(parts).toByteArray(), id = "smil")) + parts
    uintvar(all.size)
    all.forEachIndexed { i, p ->
        val name = p.name.filter { it.code in 33..126 && it !in "\"<>;" }.ifEmpty { "part$i" }
        val h = Writer().apply {
            sized(Writer().apply { if (p.isText) b(0x83, 0x81, 0x80 or 106) else text(p.type); b(0x85); text(name) }.o.toByteArray())
            b(0xC0); o.write('"'.code); text("<${p.id.ifEmpty { "p$i" }}>")
            b(0x8E); text(name)
        }.o.toByteArray()
        val data = if (p.isText) p.text.toByteArray() else p.data
        uintvar(h.size); uintvar(data.size); o.write(h); o.write(data)
    }
}.o.toByteArray()

private fun layout(parts: List<MmsPart>): String = buildString {
    append("<smil><head><layout><root-layout/><region id=\"Image\" top=\"0\" left=\"0\" height=\"80%\" width=\"100%\" fit=\"meet\"/><region id=\"Text\" top=\"80%\" left=\"0\" height=\"20%\" width=\"100%\"/></layout></head><body><par dur=\"5000ms\">")
    parts.forEach { p ->
        val name = p.name.replace("&", "").replace("\"", "").replace("<", "")
        append(when { p.isText -> "<text src=\"$name\" region=\"Text\"/>"; p.type.startsWith("image/") -> "<img src=\"$name\" region=\"Image\"/>"; p.type.startsWith("video/") -> "<video src=\"$name\" region=\"Image\"/>"; p.type.startsWith("audio/") -> "<audio src=\"$name\"/>"; else -> "<ref src=\"$name\"/>" })
    }
    append("</par></body></smil>")
}

/** Sagt dem Netz, dass die MMS angekommen ist. Sonst schickt es sie immer wieder. */
fun writeReceived(transaction: String): ByteArray = Writer().apply { b(0x8C, MmsPdu.NOTIFY_RESP, 0x98); text(transaction); b(0x8D, 0x92, 0x95, 0x81) }.o.toByteArray()
