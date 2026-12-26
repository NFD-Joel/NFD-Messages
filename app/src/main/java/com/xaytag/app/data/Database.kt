package com.xaytag.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.xaytag.app.core.Flags

/** Später senden. [missed]: Das Handy war zur Zeit aus, der Nutzer entscheidet selbst. */
data class Planned(val id: String, val addresses: List<String>, val text: String, val time: Long, val sub: Int, val missed: Boolean = false)
/** Erinnerung an eine Nachricht. [time] 0 heißt: schon erinnert, aber noch offen. */
data class Reminder(val id: String, val addresses: List<String>, val text: String, val time: Long)
data class Gone(val id: String, val title: String, val sub: String, val time: Long)

/** Was Android nicht selbst speichert. [modified] ist schon für den späteren Abgleich da. */
class Database(context: Context, name: String = "messages.db") : SQLiteOpenHelper(context, name, null, 1) {
    override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE chats (id TEXT PRIMARY KEY, pinned INTEGER NOT NULL, archived INTEGER NOT NULL, muted INTEGER NOT NULL, kind TEXT NOT NULL, draft TEXT NOT NULL, modified INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE planned (id TEXT PRIMARY KEY, addresses TEXT NOT NULL, text TEXT NOT NULL, time INTEGER NOT NULL, sub INTEGER NOT NULL, missed INTEGER NOT NULL, modified INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE reminders (id TEXT PRIMARY KEY, addresses TEXT NOT NULL, text TEXT NOT NULL, time INTEGER NOT NULL, modified INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE trash (id TEXT PRIMARY KEY, title TEXT NOT NULL, sub TEXT NOT NULL, time INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE gone (id TEXT PRIMARY KEY, kind TEXT NOT NULL, time INTEGER NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {}

    private fun <T> all(sql: String, make: (android.database.Cursor) -> T): List<T> = readableDatabase.rawQuery(sql, null).use { c -> generateSequence { if (c.moveToNext()) make(c) else null }.toList() }
    fun flags(): Map<String, Flags> = all("SELECT id, pinned, archived, muted, kind, draft FROM chats") { it.getString(0) to Flags(it.getInt(1) == 1, it.getInt(2) == 1, it.getInt(3) == 1, it.getString(4), it.getString(5)) }.toMap()
    fun planned() = all("SELECT id, addresses, text, time, sub, missed FROM planned ORDER BY time") { Planned(it.getString(0), it.getString(1).split('\n'), it.getString(2), it.getLong(3), it.getInt(4), it.getInt(5) == 1) }
    fun reminders() = all("SELECT id, addresses, text, time FROM reminders ORDER BY time") { Reminder(it.getString(0), it.getString(1).split('\n'), it.getString(2), it.getLong(3)) }
    fun trash() = all("SELECT id, title, sub, time FROM trash ORDER BY time DESC") { Gone(it.getString(0), it.getString(1), it.getString(2), it.getLong(3)) }

    private fun put(table: String, v: ContentValues) { writableDatabase.insertWithOnConflict(table, null, v, SQLiteDatabase.CONFLICT_REPLACE) }
    private fun now(v: ContentValues) = v.apply { put("modified", System.currentTimeMillis()) }
    fun put(key: String, f: Flags) = put("chats", now(ContentValues().apply { put("id", key); put("pinned", f.pinned); put("archived", f.archived); put("muted", f.muted); put("kind", f.kind); put("draft", f.draft) }))
    fun put(p: Planned) = put("planned", now(ContentValues().apply { put("id", p.id); put("addresses", p.addresses.joinToString("\n")); put("text", p.text); put("time", p.time); put("sub", p.sub); put("missed", p.missed) }))
    fun put(r: Reminder) = put("reminders", now(ContentValues().apply { put("id", r.id); put("addresses", r.addresses.joinToString("\n")); put("text", r.text); put("time", r.time) }))
    fun put(g: Gone) = put("trash", ContentValues().apply { put("id", g.id); put("title", g.title); put("sub", g.sub); put("time", g.time) })
    fun remove(table: String, id: String) {
        writableDatabase.delete(table, "id=?", arrayOf(id))
        put("gone", ContentValues().apply { put("id", id); put("kind", table); put("time", System.currentTimeMillis()) })
    }
}
