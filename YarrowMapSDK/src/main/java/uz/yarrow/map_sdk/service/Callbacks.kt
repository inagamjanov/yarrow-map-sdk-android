// Callback-style bridge over the suspend service API; non-YarrowError failures map to
// YarrowError.Network.

package uz.yarrow.map_sdk.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.support.YarrowResult

/** Shared scope for the callback-style overloads; results are delivered on the main thread. */
internal val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** Runs [body] and delivers its result (or mapped error) to [callback] on the main thread. */
internal fun <T> runCallback(callback: (YarrowResult<T>) -> Unit, body: suspend () -> T) {
    serviceScope.launch {
        try {
            callback(YarrowResult.Success(body()))
        } catch (e: YarrowError) {
            callback(YarrowResult.Failure(e))
        } catch (e: Exception) {
            callback(YarrowResult.Failure(YarrowError.Network(e.message ?: "network error")))
        }
    }
}
