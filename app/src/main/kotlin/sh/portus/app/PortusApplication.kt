package sh.portus.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import org.koin.android.ext.android.get
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import sh.portus.adapter.local.files.AndroidTransferBackgroundBridge
import sh.portus.app.di.portusAppModules

class PortusApplication : Application() {
    private var startedActivities = 0

    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@PortusApplication)
            modules(portusAppModules)
        }

        val bridge: AndroidTransferBackgroundBridge = get()
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    startedActivities++
                    bridge.setAppInForeground(startedActivities > 0)
                }

                override fun onActivityStopped(activity: Activity) {
                    startedActivities = (startedActivities - 1).coerceAtLeast(0)
                    bridge.setAppInForeground(startedActivities > 0)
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
