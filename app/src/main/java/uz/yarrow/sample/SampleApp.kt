package uz.yarrow.sample

import android.app.Application
import uz.yarrow.map_sdk.core.YarrowMaps

/**
 * Configures the SDK once at process start — the equivalent of MapBox's `MapboxOptions.accessToken`.
 *
 * The key comes from `BuildConfig.YARROW_ACCESS_TOKEN`, which is populated from the git-ignored
 * `local.properties`:
 *
 * ```
 * yarrow.accessToken=yarrow_live_sk_…
 * ```
 *
 * The base map, reverse-geocoding and weather resolve via the GIS host and work even with the
 * placeholder; POI search and routing require a valid gateway key.
 */
class SampleApp : Application() {
    override fun onCreate() {
        super.onCreate()
        YarrowMaps.configure(
            accessToken = BuildConfig.YARROW_ACCESS_TOKEN,
            language = "ru",
            fallback = YarrowMaps.FallbackPolicy.AUTOMATIC,
        )
    }
}
