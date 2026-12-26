package com.xaytag.app.core

enum class State { IN, SENDING, SENT, DELIVERED, FAILED, WAITING }

/** Anhang im Speicher von Android. */
data class Attachment(val id: Long, val type: String, val name: String) {
    val image get() = type.startsWith("image/")
    val kind get() = when { image -> "Photo"; type.startsWith("video/") -> "Video"; type.startsWith("audio/") -> "Audio"; "vcard" in type -> "Contact"; else -> name.ifEmpty { "File" } }
}

/** Eine Nachricht. [state] WAITING: MMS, die noch nicht geladen ist. [from] nur bei Gruppen wichtig. */
data class Msg(
    val id: Long, val mms: Boolean, val time: Long, val state: State, val text: String, val read: Boolean = true, val sub: Int = -1, val from: String = "", val files: List<Attachment> = emptyList(), val thread: Long = 0, val subject: String = "",
) {
    val key: String get() = (if (mms) "m" else "s") + id
    val mine: Boolean get() = state != State.IN && state != State.WAITING
    val shown: String get() = text.ifBlank { subject }.ifBlank { files.firstOrNull()?.let { if (files.size > 1) "${files.size} attachments" else it.kind } ?: if (state == State.WAITING) "Picture message" else "" }
}

/** Ein Gespräch in der Liste. */
data class Chat(val thread: Long, val addresses: List<String>, val last: Msg, val unread: Int) {
    val key: String = chatKey(addresses)
}

/** Was Android nicht speichert. [kind]: von Hand nach "chat" oder "service" sortiert, sonst leer. */
data class Flags(val pinned: Boolean = false, val archived: Boolean = false, val muted: Boolean = false, val kind: String = "", val draft: String = "")

/** Zeichen und Zahl der SMS, wie sie das Netz abrechnet. Unter der Hälfte einer SMS ist es uninteressant. */
fun countText(messages: Int, used: Int, left: Int): String = if (messages > 1) "$messages SMS" else "$used/${used + left}"
