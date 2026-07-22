//
//  IconLoader.kt
//  YarrowMapSDK
//
//  Fetches the POI icon manifest from the GIS host and registers the images into live styles. Icons
//  are fetched once and cached; because a style/theme switch replaces the whole Style, the cached set
//  is re-applied to each new style. Failed fetches are retried a bounded number of times.
//

package uz.yarrow.map_sdk.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.Style
import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.Transport
import uz.yarrow.map_sdk.core.send
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.WeakHashMap

internal class IconLoader(
    /** Display density; the 1x manifest images are upscaled by it so POI icons render at proper size. */
    private val density: Float = 1f,
) {

    private enum class State { IDLE, LOADING, LOADED }

    private var state = State.IDLE
    /** Downloaded icon images keyed by style-image name; retained across style swaps. Only ever
     *  read/written on the main thread (downloads accumulate into a local map, merged here). */
    private val cache = LinkedHashMap<String, Bitmap>()
    /** Manifest entries whose image download failed; retried on subsequent load calls. */
    private var failedEntries: List<IconEntry> = emptyList()
    private var attempts = 0
    private val maxAttempts = 3

    /** Styles the icons are applied to. Held weakly: every style swap deallocates the old Style. */
    private val liveStyles: MutableSet<Style> = Collections.newSetFromMap(WeakHashMap())

    private val transport = Transport()
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val logTag = "YarrowSDK-Icons"

    /** Registers the cached icons into [style] and kicks off (or retries) the manifest fetch. */
    fun load(style: Style) {
        liveStyles.add(style)
        apply(style)
        when (state) {
            State.IDLE -> {
                state = State.LOADING
                attempts++
                fetchManifest()
            }
            State.LOADING -> Unit // fetch in flight; applyToAllStyles will cover this style
            State.LOADED -> retryFailedDownloadsIfNeeded()
        }
    }

    fun cancel() {
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    // MARK: - Fetch

    private fun fetchManifest() {
        scope.launch {
            try {
                val manifest: List<IconEntry> = transport.send(Endpoint.iconImages())
                // Download off the main thread, then merge into the cache on the main thread so the
                // cache is only ever touched from one thread (apply/applyToAllStyles read it there).
                val (downloaded, failures) = withContext(Dispatchers.IO) { download(manifest) }
                cache.putAll(downloaded)
                failedEntries = failures
                state = State.LOADED
                applyToAllStyles()
                Log.i(logTag, "${cache.size} icons registered (${failures.size} failed)")
            } catch (e: Exception) {
                Log.e(logTag, "manifest fetch failed (attempt $attempts): ${e.message}")
                if (attempts < maxAttempts) {
                    delay(5_000)
                    attempts++
                    fetchManifest()
                } else {
                    state = State.IDLE // allow a fresh attempt on a later style load
                    attempts = 0
                }
            }
        }
    }

    /** Re-attempts previously failed icon downloads (bounded), merging any successes into the cache. */
    private fun retryFailedDownloadsIfNeeded() {
        if (failedEntries.isEmpty() || attempts >= maxAttempts) return
        attempts++
        val entries = failedEntries
        scope.launch {
            val (downloaded, failures) = withContext(Dispatchers.IO) { download(entries) }
            cache.putAll(downloaded)
            failedEntries = failures
            applyToAllStyles()
        }
    }

    /**
     * Downloads each entry's image on an IO dispatcher and returns the successes plus the entries
     * that failed (for a later retry). Does not touch shared state.
     */
    private fun download(entries: List<IconEntry>): Pair<Map<String, Bitmap>, List<IconEntry>> {
        val downloaded = LinkedHashMap<String, Bitmap>()
        val failures = mutableListOf<IconEntry>()
        for (entry in entries) {
            val bitmap = loadBitmap(entry.iconImageUrl)
            if (bitmap != null) {
                downloaded[entry.iconImageName] = bitmap
            } else {
                failures.add(entry)
                Log.e(logTag, "failed icon ${entry.iconImageName}")
            }
        }
        return downloaded to failures
    }

    private fun loadBitmap(imageUrl: String): Bitmap? = try {
        val connection = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
            doInput = true
            connectTimeout = 5_000
            readTimeout = 5_000
            connect()
        }
        val raw = connection.inputStream.use { BitmapFactory.decodeStream(it) }
        // The manifest ships 1x images; without density scaling they render tiny on hi-dpi screens
        // (SDK 1.x upscaled ×3–5 for the same reason).
        if (raw != null && density > 1f) {
            Bitmap.createScaledBitmap(
                raw,
                (raw.width * density).toInt().coerceAtLeast(1),
                (raw.height * density).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            raw
        }
    } catch (e: Exception) {
        Log.e(logTag, "error loading image: ${e.message}")
        null
    }

    // MARK: - Apply

    private fun apply(style: Style) {
        for ((name, image) in cache) runCatching { style.addImage(name, image) }
    }

    private fun applyToAllStyles() {
        for (style in liveStyles.toList()) apply(style)
    }

    // MARK: - Manifest entry
    private data class IconEntry(
        @SerializedName("icon_image_url") val iconImageUrl: String,
        @SerializedName("icon_image_name") val iconImageName: String,
    )
}
