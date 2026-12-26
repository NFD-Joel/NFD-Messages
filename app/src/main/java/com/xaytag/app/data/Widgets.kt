package com.xaytag.app.data

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import com.xaytag.app.App
import com.xaytag.app.AppActivity
import com.xaytag.app.R
import com.xaytag.app.core.*
import com.xaytag.app.sms.withApp
import com.xaytag.app.ui.shortTime
import kotlinx.coroutines.*

/** Die neuesten Gespräche. Weckt das Handy nie auf. */
class MessagesWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = withApp(context) { it.store.ready.await(); Widgets.draw(it) }
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = withApp(context) { it.store.ready.await(); Widgets.draw(it) }
}

/** Fertig zum Zeichnen. */
class WidgetRow(val title: String, val text: String, val time: String, val unread: Boolean, val photo: String?, val known: Boolean, val open: PendingIntent)

object Widgets {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var waiting: Job? = null
    /** Nach Änderungen. Kurz warten, damit viele auf einmal nur einmal zeichnen. */
    fun later(app: App) { waiting?.cancel(); waiting = scope.launch { delay(300); draw(app) } }

    fun rows(app: App): List<WidgetRow> {
        val s = app.store
        return s.chats.orEmpty().asSequence().filter { !s.flag(it.key).archived && !s.service(it.addresses) }.take(8).map { c ->
            val who = c.addresses.singleOrNull()?.let(s::who)
            WidgetRow(s.title(c.addresses), (if (c.last.mine) "You: " else "") + c.last.shown.replace('\n', ' '), shortTime(app, c.last.time), c.unread > 0, who?.photo, who != null || c.addresses.size > 1, app.notifier.openChat(c.addresses))
        }.toList()
    }

    suspend fun draw(app: App) {
        val manager = AppWidgetManager.getInstance(app) ?: return
        val ids = manager.getAppWidgetIds(ComponentName(app, MessagesWidget::class.java))
        if (ids.isEmpty()) return
        val rows = rows(app)
        val accents = app.store.accents
        withContext(Dispatchers.Default) { runCatching { ids.forEach { id -> manager.updateAppWidget(id, sized(manager, id) { messages(app, rows, accents, it) }) } }.onFailure { android.util.Log.e("NFD", "Widget", it) } }
    }

    /** Eine Fassung für jede Größe, die das Widget gerade haben kann, meist hoch und quer. */
    private fun sized(manager: AppWidgetManager, id: Int, make: (SizeF) -> RemoteViews): RemoteViews {
        val o = manager.getAppWidgetOptions(id)
        fun n(key: String) = o.getInt(key).toFloat()
        val tall = SizeF(n(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH), n(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)).takeIf { it.width > 0 && it.height > 0 } ?: SizeF(340f, 210f)
        if (Build.VERSION.SDK_INT < 31) return make(tall)
        @Suppress("DEPRECATION") val sizes = o.getParcelableArrayList<SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES).orEmpty().filter { it.width > 0 && it.height > 0 }.distinct().take(4)
        return if (sizes.isEmpty()) make(tall) else RemoteViews(sizes.associateWith(make))
    }

    /** Als Verweis, damit die Farbe beim Wechsel zwischen hell und dunkel mitgeht. */
    private fun RemoteViews.color(c: Context, view: Int, color: Int) = if (Build.VERSION.SDK_INT >= 31) setColor(view, "setTextColor", color) else setTextColor(view, c.getColor(color))

    fun messages(c: Context, rows: List<WidgetRow>, accents: Boolean, size: SizeF): RemoteViews {
        val v = RemoteViews(c.packageName, R.layout.widget_messages)
        val fit = ((size.height - 52) / 54).toInt().coerceIn(1, 8)
        v.removeAllViews(R.id.rows)
        rows.take(fit).forEach { r ->
            // Füllen die Karten das Widget, teilen sie sich die Höhe. Sonst bleiben sie normal groß.
            val i = RemoteViews(c.packageName, if (rows.size >= fit) R.layout.widget_item_fill else R.layout.widget_item)
            i.setTextViewText(R.id.name, r.title); i.setTextViewText(R.id.text, r.text); i.setTextViewText(R.id.time, r.time)
            if (r.unread) { i.color(c, R.id.text, R.color.widget_text); i.color(c, R.id.time, R.color.widget_blue) }
            val photo = r.photo?.let { Photos.load(c, it, 110) }
            if (photo != null) { i.setImageViewBitmap(R.id.photo, Photos.rounded(photo, 0.32f)); i.setViewVisibility(R.id.photo, View.VISIBLE); i.setViewVisibility(R.id.letter, View.INVISIBLE) } else {
                i.setTextViewText(R.id.letter, if (r.known) initial(r.title) else "?")
                i.setInt(R.id.letter, "setBackgroundResource", when (if (accents && r.known) faceColor(r.title) else "") {
                    "yellow" -> R.drawable.face_yellow; "orange" -> R.drawable.face_orange; "red" -> R.drawable.face_red; "green" -> R.drawable.face_green; "teal" -> R.drawable.face_teal; "violet" -> R.drawable.face_violet; else -> R.drawable.face_grey
                })
            }
            i.setOnClickPendingIntent(R.id.item, r.open)
            v.addView(R.id.rows, i)
        }
        if (rows.isEmpty()) v.addView(R.id.rows, RemoteViews(c.packageName, R.layout.widget_none))
        fun open(action: String) = PendingIntent.getActivity(c, 0, Intent(c, AppActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        v.setOnClickPendingIntent(R.id.add, open(AppActivity.NEW))
        v.setOnClickPendingIntent(android.R.id.background, open(AppActivity.CHATS))
        return v
    }
}
