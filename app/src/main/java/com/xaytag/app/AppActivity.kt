package com.xaytag.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import com.xaytag.app.ui.*
import kotlinx.coroutines.launch

/**
 * Im Manifest starten die Icons über activity-alias. Der erste heißt .MainActivity und darf nie umbenannt werden.
 * Von außen kommt hier nur an, was eine Ansicht öffnet oder Text vorbereitet. Gesendet wird nie von selbst.
 */
class AppActivity : ComponentActivity() {
    private val model: MsgModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Sonst legt Android einen weißen Streifen hinter die drei Knöpfe.
        window.isNavigationBarContrastEnforced = false
        if (savedInstanceState == null) handle(intent)
        setContent { AppTheme { Root(model) } }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handle(intent) }
    override fun onStart() { super.onStart(); model.started() }
    override fun onStop() { super.onStop(); model.stopped() }

    private fun handle(intent: Intent) {
        val action = intent.action ?: return
        val data = intent.data
        when (action) {
            CHATS -> model.fresh { model.show(Tab.CHATS) }
            SCHEDULED -> model.fresh { model.show(Tab.SCHEDULED) }
            NEW -> model.fresh { model.open(Screen.New()) }
            CHAT -> to(data?.schemeSpecificPart.orEmpty().split(','), null)
            Intent.ACTION_SENDTO, Intent.ACTION_VIEW -> if (data?.scheme in listOf("sms", "smsto", "mms", "mmsto")) {
                val part = data!!.encodedSchemeSpecificPart.orEmpty()
                val body = intent.getStringExtra("sms_body") ?: intent.getStringExtra(Intent.EXTRA_TEXT) ?: part.substringAfter('?', "").split('&').firstOrNull { it.startsWith("body=") }?.substringAfter('=')?.let(Uri::decode)
                val who = Uri.decode(part.substringBefore('?')).trimStart('/').split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
                if (who.isEmpty()) model.fresh { model.open(Screen.New(body.orEmpty())) } else to(who, body)
            }
            Intent.ACTION_SEND -> {
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
                @Suppress("DEPRECATION") val stream = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.takeIf { it.scheme == "content" && it.authority != "$packageName.files" }
                if (stream == null) model.fresh { model.open(Screen.New(text)) } else model.shared(text, stream)
            }
            else -> return
        }
        intent.action = null
        setIntent(intent)
    }

    /** Nach einem Kaltstart sind die Gespräche noch nicht geladen, und davon hängt ab, welches gemeint ist. */
    private fun to(addresses: List<String>, text: String?) {
        val list = addresses.filter { it.isNotBlank() }
        if (list.isEmpty()) return
        lifecycleScope.launch { model.store.ready.await(); model.fresh { model.talk(list, text?.ifEmpty { null }) } }
    }

    companion object {
        const val CHATS = "com.xaytag.app.CHATS"
        const val CHAT = "com.xaytag.app.CHAT"
        const val NEW = "com.xaytag.app.NEW"
        const val SCHEDULED = "com.xaytag.app.SCHEDULED"
    }
}
