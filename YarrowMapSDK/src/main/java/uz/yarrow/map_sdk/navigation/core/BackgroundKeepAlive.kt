// Keeping a navigation session alive with the screen off.
//
// iOS suspends a background app unless something keeps it running, so the iOS SDK runs a cheap
// background location stream while a simulated drive runs (and real trips have background
// location updates on). Android does not suspend a running process the same way, but it limits
// what a background app may do: location updates for an app without a visible activity need a
// foreground service of type "location" (or the background location permission, which
// navigation does not ask for), and an app with nothing in the foreground may be frozen or
// killed. A library cannot rely on the host's manifest, so the SDK starts no service itself.
// Instead it says when the session needs one: NavigationManager.needsBackgroundExecution, true
// while the location source keeps the trip going (device GPS with background updates allowed,
// or a simulated drive) or a voice prompt is being spoken. The host's own foreground service
// (see docs/navigation.md) observes it.

package uz.yarrow.map_sdk.navigation.core

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One reason for a session to keep running in the background (a location source, the voice).
 * Changes are reported synchronously to [onChange], which `NavigationManager` sets.
 */
internal class BackgroundHold {

    private val _active = MutableStateFlow(false)

    /** Whether the holder needs the app kept running with the screen off. */
    val active: StateFlow<Boolean> = _active.asStateFlow()

    /** Called on the main thread after every change of [isActive]. */
    var onChange: (() -> Unit)? = null

    var isActive: Boolean
        get() = _active.value
        set(value) {
            if (_active.value == value) return
            _active.value = value
            onChange?.invoke()
        }
}

/**
 * Keeps the app running in the background while a simulated drive runs: on Android a flag that
 * feeds `NavigationManager.needsBackgroundExecution`, so the host's foreground service keeps the
 * drive (and its prompts) going with the screen off, as a real trip does. Idempotent.
 */
internal class BackgroundKeepAlive {

    val hold = BackgroundHold()
    private val logTag = "YarrowSDK-KeepAlive"

    fun start() {
        if (hold.isActive) return
        hold.isActive = true
        Log.i(logTag, "keeping the app running in the background for a simulated drive")
    }

    fun stop() {
        if (!hold.isActive) return
        hold.isActive = false
        Log.i(logTag, "stopped")
    }
}
