package com.xaytag.app.core

private val WORDS = Regex("(?i)\\b(c[oó]digos?|codes?|clave|pin|otp|tan|token|contrase[nñ]a|verificaci[oó]n|verification|verify|verifica\\w*|bestätigungscode|sicherheitscode|code[- ]?nummer|passwor[dt]|senha|passcode|autenticaci[oó]n|login)\\b")
private val CANDIDATE = Regex("(?<![\\w.,/:+-])(?:[A-Z]{1,3}-)?(\\d{3}[ -]\\d{3}|\\d{4,8})(?![\\w/:]|[.,-]\\d)")
private val MONEY_BEFORE = Regex("(?i)(gs\\.?|₲|pyg|usd|us\\$|\\$|€|eur|r\\$)\\s*$")
private val MONEY_AFTER = Regex("(?i)^\\s*(gs\\b|₲|guaran[ií]es|usd|\\$|€|eur|mb\\b|gb\\b|min|pts|puntos)")

/** Der Code aus einer Nachricht wie "Your login code is 482 915", ohne Leerzeichen. Beträge und Datenmengen zählen nicht. */
fun findCode(text: String): String? {
    val words = WORDS.findAll(text).map { it.range }.toList()
    if (words.isEmpty()) return null
    return CANDIDATE.findAll(text).mapNotNull { m ->
        if (MONEY_BEFORE.containsMatchIn(text.substring(0, m.range.first)) || MONEY_AFTER.containsMatchIn(text.substring(m.range.last + 1))) return@mapNotNull null
        val code = m.groupValues[1].filter { it.isDigit() }
        // Nach dem Wort ist wahrscheinlicher als davor, ein Jahr am unwahrscheinlichsten.
        val far = words.minOf { w -> if (m.range.first > w.last) m.range.first - w.last else (w.first - m.range.last) + 15 }
        code to far + if (code.length == 4 && code.take(2) in listOf("19", "20")) 60 else 0
    }.filter { it.second < 90 }.minByOrNull { it.second }?.first
}

/** 482915 → "482 915". */
fun niceCode(code: String): String = if (code.length == 6) code.take(3) + " " + code.drop(3) else code

/** Kurznummern und Absender mit Namen, wie "4040" oder "BANCO". Wer in den Kontakten steht, ist kein Dienst. */
fun isService(address: String): Boolean {
    val a = address.trim()
    if (a.isEmpty() || '@' in a) return a.isEmpty()
    return a.any { it.isLetter() } || digits(a).length <= 6
}

/** Auf eine Kennung aus Buchstaben kann man nicht antworten. */
fun canReply(address: String): Boolean = '@' in address || address.none { it.isLetter() } && address.any { it.isDigit() }

enum class LinkKind { WEB, MAIL, PHONE, PLACE }
data class TextLink(val start: Int, val end: Int, val kind: LinkKind, val target: String)

private val WEB = Regex("(?i)\\b(?:https?://[^\\s<>\"]+|(?:www\\.)[a-z0-9-]+(?:\\.[a-z0-9-]+)+(?:/[^\\s<>\"]*)?|[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.(?:com|net|org|py|de|io|app|info|me|ly|gl|co|ar|br)\\b(?:/[^\\s<>\"]*)?)")
private val MAIL = Regex("(?i)\\b[a-z0-9._%+-]+@[a-z0-9-]+(?:\\.[a-z0-9-]+)+\\b")
private val PHONE = Regex("(?<![\\w+/.:-])\\+?\\(?\\d[\\d ()./-]{5,18}\\d(?![\\w])")
private val PLACE = Regex("(?:\\b(?:Calle|Avda?\\.|Avenida|Av\\.|Ruta|Camino|Pasaje)(?: (?:[A-ZÁÉÍÓÚÑ0-9][\\wáéíóúñ.]*|de|del|la|las|los|el|y|c/))+(?: ?(?:N[°ºr]\\.? ?)?\\d+)?|\\b[A-ZÄÖÜ][\\wäöüß-]*(?:straße|strasse|str\\.|weg|platz|allee|gasse) \\d+ ?[a-z]?\\b)")

/** Was man antippen kann, ohne Überschneidungen. */
fun links(text: String): List<TextLink> {
    val out = ArrayList<TextLink>()
    fun add(kind: LinkKind, regex: Regex, target: (String) -> String?) = regex.findAll(text).forEach { m ->
        var s = m.value.trimEnd('.', ',', ';', ':', '!', '?', '\'', '-', ' ')
        if (s.endsWith(')') && '(' !in s) s = s.dropLast(1)
        val end = m.range.first + s.length
        if (out.none { it.start < end && m.range.first < it.end }) target(s)?.let { out += TextLink(m.range.first, end, kind, it) }
    }
    add(LinkKind.MAIL, MAIL) { it }
    add(LinkKind.WEB, WEB) { if (it.startsWith("http", true)) it else "https://$it" }
    add(LinkKind.PLACE, PLACE) { s -> s.takeIf { it.any(Char::isDigit) } }
    add(LinkKind.PHONE, PHONE) { s ->
        val d = digits(s)
        // Datum, Uhrzeit und Beträge mit Tausenderpunkten sind keine Nummern.
        if (d.length in 7..15 && !Regex("\\d{1,3}(\\.\\d{3})+").matches(s) && !Regex("\\d{1,4}[-/.]\\d{1,2}[-/.]\\d{1,4}.*").matches(s) && (s.startsWith("+") || s.startsWith("0") || s.startsWith("(") || ' ' in s || '-' in s)) (if (s.startsWith("+")) "+" else "") + d else null
    }
    return out.sortedBy { it.start }
}

/** Gleicher Schlüssel, gleicher Absender. Kennungen mit Buchstaben zählen ohne Groß und Klein. */
fun addressKey(address: String): String = if (address.any { it.isLetter() }) address.trim().lowercase() else numberKey(address)

/** Ein Gespräch, egal in welcher Reihenfolge die Empfänger stehen. Android vergibt seine Nummern nach einem Umzug neu, das hier bleibt. */
fun chatKey(addresses: List<String>): String = addresses.map(::addressKey).distinct().sorted().joinToString(",")
