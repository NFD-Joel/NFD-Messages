package com.xaytag.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.xaytag.app.data.Store
import com.xaytag.app.data.Widgets
import com.xaytag.app.sms.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class App : Application(), Application.ActivityLifecycleCallbacks {
    lateinit var store: Store
        private set
    lateinit var notifier: Notifier
        private set
    private var visible = 0

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        notifier = Notifier(this)
        store.onChanged = { notifier.plan(); Widgets.later(this) }
        registerActivityLifecycleCallbacks(this)
        CoroutineScope(Dispatchers.Main).launch { store.ready.await(); notifier.fire() }
    }

    /** Nach jeder neuen Nachricht: zurück aus dem Archiv, melden, bei Bedarf sichern. */
    suspend fun arrived(key: String) {
        store.ready.await()
        store.reload()
        if (store.flag(key).run { archived && !muted }) store.setFlags(listOf(key)) { it.copy(archived = false) }
        notifier.show()
        store.backup()
    }

    override fun onActivityStarted(activity: Activity) { visible++ }
    override fun onActivityStopped(activity: Activity) { visible--; if (visible <= 0 && !activity.isChangingConfigurations) store.backup() }
    override fun onActivityCreated(activity: Activity, state: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, out: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
