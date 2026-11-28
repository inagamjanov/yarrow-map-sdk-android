// The keep-screen-on override shared by every navigator in the process (iOS: the idle timer).
// The first session to keep the screen on starts adding FLAG_KEEP_SCREEN_ON to activity windows,
// the last one to finish takes it off again, so replacing one navigator with another never lets
// the screen turn off mid-trip. A window the host already keeps on is left as it is.

package uz.yarrow.map_sdk.navigation.core

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.view.WindowManager
import java.util.WeakHashMap

internal object ScreenOnOwnership {

    private var holders = 0
    private var installedOn: Application? = null

    /** Activities currently resumed (tracked once a navigator with a Context exists). */
    private val resumed = WeakHashMap<Activity, Unit>()

    /** Windows the SDK turned the flag on for, to turn it off again. */
    private val flagged = WeakHashMap<Activity, Unit>()

    private val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            resumed[activity] = Unit
            if (holders > 0) keepOn(activity)
        }

        override fun onActivityPaused(activity: Activity) {
            resumed.remove(activity)
        }

        override fun onActivityDestroyed(activity: Activity) {
            resumed.remove(activity)
            flagged.remove(activity)
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    }

    /** Starts tracking activities, so a session can keep the visible one on. Idempotent. */
    fun install(context: Context) {
        if (installedOn != null) return
        val application = context.applicationContext as? Application ?: context as? Application ?: return
        installedOn = application
        application.registerActivityLifecycleCallbacks(callbacks)
    }

    /** Keeps the screen on from now on: on [activity] (if any) and every resumed activity. */
    fun acquire(activity: Activity?) {
        holders += 1
        activity?.let { keepOn(it) }
        if (holders == 1) resumed.keys.toList().forEach { keepOn(it) }
    }

    fun release() {
        if (holders <= 0) return
        holders -= 1
        if (holders > 0) return
        for (activity in flagged.keys.toList()) {
            activity.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        flagged.clear()
    }

    private fun keepOn(activity: Activity) {
        if (flagged.containsKey(activity) || activity.isFinishing) return
        val window = activity.window ?: return
        if ((window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0) return
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        flagged[activity] = Unit
    }

    /** The Activity behind a Context, if it wraps one. */
    fun activity(of: Context?): Activity? {
        var current = of
        while (current != null) {
            if (current is Activity) return current
            current = (current as? ContextWrapper)?.baseContext
        }
        return null
    }
}
