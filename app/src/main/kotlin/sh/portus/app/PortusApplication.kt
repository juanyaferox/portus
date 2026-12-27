package sh.portus.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.android.ext.android.get
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import sh.portus.adapter.documents.PortusDocumentsProvider
import sh.portus.adapter.local.files.AndroidTransferBackgroundBridge
import sh.portus.app.di.APP_SCOPE
import sh.portus.app.di.portusAppModules
import sh.portus.domain.model.AccentColor
import sh.portus.domain.port.inbound.ManagePreferencesUseCase
import sh.portus.domain.port.outbound.DocumentsListener
import sh.portus.domain.service.ServeDocumentsService
import sh.portus.domain.service.ServerShortcutsService

class PortusApplication : Application() {
    private var startedActivities = 0

    /** The accent chosen in Settings; the launcher icon follows it the next time the app leaves. */
    @Volatile
    private var chosenAccent: AccentColor? = null

    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@PortusApplication)
            modules(portusAppModules)
        }

        val bridge: AndroidTransferBackgroundBridge = get()
        val appScope: CoroutineScope = get(APP_SCOPE)
        val preferences: ManagePreferencesUseCase = get()
        val launcherIcons: LauncherIconSwitcher = get()
        val shortcuts: ServerShortcutsService = get()
        val documents: ServeDocumentsService = get()
        val documentsListener: DocumentsListener = get()
        PortusDocumentsProvider.serve(get())
        appScope.launch { shortcuts.keepUpToDate() }
        appScope.launch { documents.keepUpToDate() }
        appScope.launch {
            preferences.observePreferences()
                .map { it.accentColor }
                .distinctUntilChanged()
                .collect { chosenAccent = it }
        }

        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    startedActivities++
                    bridge.setAppInForeground(startedActivities > 0)
                }

                override fun onActivityStopped(activity: Activity) {
                    startedActivities = (startedActivities - 1).coerceAtLeast(0)
                    bridge.setAppInForeground(startedActivities > 0)
                    if (startedActivities == 0 && !activity.isChangingConfigurations) {
                        val accent = chosenAccent ?: return
                        appScope.launch {
                            if (launcherIcons.show(accent)) {
                                shortcuts.publishAgain()
                                documentsListener.serversChanged()
                            }
                        }
                    }
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }
}
