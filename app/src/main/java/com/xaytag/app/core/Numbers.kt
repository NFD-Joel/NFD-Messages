package com.xaytag.app.core

import java.text.Normalizer

/** Nur die Ziffern, ein + am Anfang bleibt als 00 erkennbar. */
fun digits(number: String): String = number.filter { it in '0'..'9' }

/**
 * Dieselbe Nummer, einmal mit und einmal ohne Landesvorwahl: 0985 555 021 und +595 985 555 021.
 * Ab acht Ziffern zählt das Ende, kurze Nummern wie 911 müssen genau gleich sein.
 */
fun sameNumber(a: String, b: String): Boolean {
    val x = digits(a)
    val y = digits(b)
    if (x.isEmpty() || y.isEmpty()) return false
    return numberKey(a) == numberKey(b) && (x.length >= 8) == (y.length >= 8)
}

/** Gleicher Schlüssel, gleiche Nummer. Zum schnellen Nachschlagen. Codes mit * oder # bleiben ganz. */
fun numberKey(number: String): String {
    if (number.any { it == '*' || it == '#' }) return number.filter { it in "0123456789*#" }
    val d = digits(number)
    return if (d.length >= 8) d.takeLast(8) else d
}

/** Klein und ohne Akzente, damit "benitez" auch Benítez findet. */
fun plain(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).filter { it.category != CharCategory.NON_SPACING_MARK }.replace("ß", "ss")


fun initial(name: String): String = name.trim().firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "#"

/** Feste Farbe zu einem Namen, damit man Leute wiedererkennt. */
fun faceColor(name: String): String = plain(name).fold(7) { h, c -> (h xor c.code) * 0x01000193 }.let { COLORS[Math.floorMod(it xor (it ushr 15), COLORS.size)] }
