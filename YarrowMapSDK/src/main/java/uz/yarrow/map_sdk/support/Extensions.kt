//
//  Extensions.kt
//  YarrowMapSDK
//
//  Small internal helpers: bounds-checked list indexing (route colour palette) and bitmap resizing
//  (route point pins), plus a completion-handler bridge for the callback-style service API.
//

package uz.yarrow.map_sdk.support

import android.graphics.Bitmap

/** Bounds-checked list access; `null` instead of an out-of-range crash. */
internal fun <T> List<T>.getOrNullAt(index: Int): T? = if (index in indices) this[index] else null

/** Returns a copy of the bitmap scaled to [width] × [height]. */
internal fun Bitmap.resizedTo(width: Int, height: Int): Bitmap =
    Bitmap.createScaledBitmap(this, width, height, true)

/**
 * The result of a service call in the callback-style API: [Success] with a value or [Failure] with
 * a [uz.yarrow.map_sdk.core.YarrowError]. Mirrors the async `throws` API for callers that prefer
 * completion handlers.
 */
sealed class YarrowResult<out T> {
    data class Success<T>(val value: T) : YarrowResult<T>()
    data class Failure(val error: uz.yarrow.map_sdk.core.YarrowError) : YarrowResult<Nothing>()

    inline fun onSuccess(action: (T) -> Unit): YarrowResult<T> {
        if (this is Success) action(value)
        return this
    }

    inline fun onFailure(action: (uz.yarrow.map_sdk.core.YarrowError) -> Unit): YarrowResult<T> {
        if (this is Failure) action(error)
        return this
    }
}
