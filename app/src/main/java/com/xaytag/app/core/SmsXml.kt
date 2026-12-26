package com.xaytag.app.core

import java.io.Reader
import java.io.Writer
import java.util.Base64

class SavedPart(val type: String, val name: String, val text: String?, val data: ByteArray?)

/** Eine gesicherte Nachricht. [from] nur bei empfangenen MMS, [status] wie bei Android. */
data class Saved(
    val addresses: List<String>, val time: Long, val mine: Boolean, val text: String, val read: Boolean = true, val failed: Boolean = false, val status: Int = -1, val sent: Long = 0,
    val mms: Boolean = false, val from: String = "", val subject: String = "", val parts: List<SavedPart> = emptyList(),
) {
    /** Dieselbe Nachricht, auch nach dem Umzug auf ein anderes Handy. MMS haben nur ganze Sekunden. */
    val same: String get() = "${chatKey(addresses)} ${if (mms) time / 1000 else time} $mine ${if (mms) "" else text}"
}

private fun esc(s: String) = buildString(s.length + 16) {
    for (c in s) when {
        c == '&' -> append("&amp;"); c == '<' -> append("&lt;"); c == '>' -> append("&gt;"); c == '"' -> append("&quot;"); c == '\n' -> append("&#10;"); c == '\r' -> append("&#13;"); c == '\t' -> append("&#9;")
        c < ' ' || c == '\uFFFE' || c == '\uFFFF' -> {}
        else -> append(c)
    }
}

/** Dasselbe Format wie die verbreitete App "SMS Backup & Restore", damit auch andere Programme es lesen. */
class SmsXmlWriter(private val out: Writer) {
    fun start(count: Int) { out.write("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<smses count=\"$count\">\n") }
    fun add(m: Saved) {
        fun a(name: String, v: Any) { out.write(" $name=\""); out.write(esc("$v")); out.write("\"") }
        if (!m.mms) {
            out.write("  <sms"); a("protocol", 0); a("address", m.addresses.firstOrNull().orEmpty()); a("date", m.time); a("type", if (!m.mine) 1 else if (m.failed) 5 else 2); a("body", m.text); a("read", if (m.read) 1 else 0); a("status", m.status); a("date_sent", m.sent)
            out.write(" />\n")
            return
        }
        out.write("  <mms"); a("date", m.time); a("msg_box", if (!m.mine) 1 else if (m.failed) 5 else 2); a("address", m.addresses.joinToString("~")); a("m_type", if (m.mine) 128 else 132); a("read", if (m.read) 1 else 0); a("sub", m.subject); a("ct_t", "application/vnd.wap.multipart.related"); out.write(">\n    <parts>\n")
        m.parts.forEachIndexed { i, p ->
            out.write("      <part"); a("seq", i); a("ct", p.type); a("name", p.name); a("cl", p.name); a("chset", 106); a("text", p.text ?: "null")
            if (p.data != null) { out.write(" data=\""); out.write(Base64.getEncoder().encodeToString(p.data)); out.write("\"") }
            out.write(" />\n")
        }
        out.write("    </parts>\n    <addrs>\n")
        val all = (if (m.mine) emptyList() else listOf(m.from to 137)) + m.addresses.filter { m.mine || !sameNumber(it, m.from) && it != m.from }.map { it to 151 }
        all.forEach { (x, t) -> out.write("      <addr"); a("address", x); a("type", t); a("charset", 106); out.write(" />\n") }
        out.write("    </addrs>\n  </mms>\n")
    }
    fun end() { out.write("</smses>\n"); out.flush() }
}

/**
 * Liest die Datei Stück für Stück, denn mit Bildern wird sie groß. Ein eigener Leser, weil "SMS Backup & Restore" Emojis
 * so schreibt, dass übliche XML-Leser die ganze Datei ablehnen. Gibt zurück, wie viele Nachrichten darin waren.
 */
fun readSmsXml(input: Reader, each: (Saved) -> Unit): Int {
    val r = if (input is java.io.BufferedReader) input else input.buffered()
    var n = 0
    var mms: Map<String, String>? = null
    val parts = ArrayList<SavedPart>(); val addrs = ArrayList<Pair<String, Int>>()
    while (true) {
        val (name, a) = tag(r) ?: break
        fun s(k: String) = a[k]?.takeIf { it != "null" }.orEmpty()
        when (name) {
            "sms" -> {
                val type = s("type").toIntOrNull() ?: 1
                // Entwürfe gehören nicht dazu.
                if (type != 3 && s("address").isNotEmpty()) { each(Saved(listOf(s("address")), s("date").toLongOrNull() ?: 0, type != 1, s("body"), s("read") != "0", type == 5 || type == 4 || type == 6, s("status").toIntOrNull() ?: -1, s("date_sent").toLongOrNull() ?: 0)); n++ }
            }
            "mms" -> { mms = a; parts.clear(); addrs.clear() }
            "part" -> if (mms != null) {
                val type = s("ct").ifEmpty { "application/octet-stream" }
                val file = listOf(s("cl"), s("name"), s("fn")).firstOrNull { it.isNotEmpty() }.orEmpty()
                val data = a["data"]?.takeIf { it.isNotEmpty() && it != "null" }?.let { runCatching { Base64.getMimeDecoder().decode(it) }.getOrNull() }
                if (type != "application/smil") parts += SavedPart(type, file, if (data == null || type == "text/plain") a["text"]?.takeIf { it != "null" } else null, data)
            }
            "addr" -> if (mms != null && s("address").isNotEmpty() && s("address") != "insert-address-token") addrs += s("address") to (s("type").toIntOrNull() ?: 151)
            "/mms" -> mms?.let { m ->
                fun v(k: String) = m[k]?.takeIf { it != "null" }.orEmpty()
                val box = v("msg_box").toIntOrNull() ?: 1
                val who = v("address").split('~').filter { it.isNotEmpty() && it != "insert-address-token" }.ifEmpty { addrs.map { it.first } }
                if (box != 3 && who.isNotEmpty() && v("m_type") != "130") {
                    val time = v("date").toLongOrNull() ?: 0
                    each(Saved(who, if (time < 100_000_000_000) time * 1000 else time, box != 1, parts.filter { it.type == "text/plain" }.mapNotNull { it.text }.joinToString("\n"), v("read") != "0", box == 4 || box == 5, mms = true, from = addrs.firstOrNull { it.second == 137 }?.first ?: if (box == 1) who[0] else "", subject = v("sub"), parts = ArrayList(parts)))
                    n++
                }
                mms = null
            }
        }
    }
    return n
}

/** Nächstes Element mit seinen Attributen. */
private fun tag(r: Reader): Pair<String, Map<String, String>>? {
    while (true) {
        var c = r.read()
        while (c >= 0 && c != '<'.code) c = r.read()
        if (c < 0) return null
        c = r.read()
        if (c == '?'.code || c == '!'.code) {
            // Kommentare können selbst Klammern enthalten.
            val start = StringBuilder().append(c.toChar())
            while (c >= 0) { c = r.read(); if (c < 0) return null; start.append(c.toChar()); if (c == '>'.code && (!start.startsWith("!--") || start.endsWith("-->"))) break; if (start.length > 4000) start.delete(10, start.length - 10) }
            continue
        }
        val name = StringBuilder()
        while (c >= 0 && c != '>'.code && !c.toChar().isWhitespace() && !(c == '/'.code && name.isNotEmpty())) { name.append(c.toChar()); c = r.read() }
        val a = LinkedHashMap<String, String>()
        while (c >= 0 && c != '>'.code) {
            if (c.toChar().isWhitespace() || c == '/'.code) { c = r.read(); continue }
            val key = StringBuilder()
            while (c >= 0 && c != '='.code && c != '>'.code && !c.toChar().isWhitespace()) { key.append(c.toChar()); c = r.read() }
            while (c >= 0 && c != '"'.code && c != '\''.code && c != '>'.code) c = r.read()
            if (c < 0 || c == '>'.code) break
            val quote = c
            val v = StringBuilder()
            c = r.read()
            while (c >= 0 && c != quote) { v.append(c.toChar()); c = r.read() }
            a[key.toString()] = unescape(v)
            c = r.read()
        }
        return name.toString() to a
    }
}

private fun unescape(s: StringBuilder): String {
    if (s.indexOf("&") < 0) return s.toString()
    val out = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val end = if (s[i] == '&') s.indexOf(";", i) else -1
        if (end < 0 || end - i > 10) { out.append(s[i++]); continue }
        val e = s.substring(i + 1, end)
        when {
            e == "amp" -> out.append('&'); e == "lt" -> out.append('<'); e == "gt" -> out.append('>'); e == "quot" -> out.append('"'); e == "apos" -> out.append('\'')
            e.startsWith("#") -> (if (e.startsWith("#x", true)) e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull())?.let { if (it < 0x10000) out.append(it.toChar()) else if (it <= 0x10FFFF) out.appendCodePoint(it) }
            else -> out.append('&').append(e).append(';')
        }
        i = end + 1
    }
    return out.toString()
}
