// Resolves the base-map style URL for a StyleMode. The tokenized gateway style endpoint
// (/api/style/get-style) currently 500s, so under AUTOMATIC / GIS_ONLY we hand MapLibre the
// known-good GIS style (gis.yarrow.uz/styles/{,satellite/,hybrid/}). Once the backend is fixed,
// FallbackPolicy.GATEWAY_ONLY switches to the metered tokenized style with no other code changes.
//
// The dark theme is the GIS style with `?dark=true`, the URL the Yarrow web app loads for its
// dark map. Only the standard style gets it: satellite imagery has no theme, and the SDK keeps the
// hybrid labels the style was designed with rather than rely on an unverified variant.

package uz.yarrow.map_sdk.service

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.map.MapTheme
import uz.yarrow.map_sdk.map.StyleMode

internal object StyleProvider {

    fun styleUrl(mode: StyleMode, theme: MapTheme = MapTheme.LIGHT): String {
        val config = YarrowMaps.configurationOrNull
        if (config?.fallback == YarrowMaps.FallbackPolicy.GATEWAY_ONLY) {
            gatewayStyleUrl(mode, theme, config)?.let { return it }
            return gisStyleUrl(mode, theme, config.hosts)
        }
        return gisStyleUrl(mode, theme, config?.hosts ?: YarrowMaps.Hosts.DEFAULT)
    }

    // Metered tokenized style, only used when FallbackPolicy == GATEWAY_ONLY. The key is in the
    // URL, so never log it.

    private fun gatewayStyleUrl(
        mode: StyleMode,
        theme: MapTheme,
        config: YarrowMaps.Configuration,
    ): String? {
        val base = config.hosts.gateway.let { if (it.endsWith("/")) it else "$it/" } + "style/get-style"
        val httpUrl = base.toHttpUrlOrNull() ?: return null
        return httpUrl.newBuilder()
            .addQueryParameter("api_key", config.accessToken)
            .addQueryParameter("theme", theme.wireValue)
            .addQueryParameter("map_type", mode.mapTypeParameter)
            .build()
            .toString()
    }

    // Legacy GIS style, known-good today.

    internal fun gisStyleUrl(mode: StyleMode, theme: MapTheme = MapTheme.LIGHT, hosts: YarrowMaps.Hosts): String {
        val base = hosts.gis.let { if (it.endsWith("/")) it else "$it/" }
        val path = when (mode) {
            StyleMode.STANDARD -> if (theme == MapTheme.DARK) "styles/?dark=true" else "styles/"
            StyleMode.SATELLITE -> "styles/satellite/"
            StyleMode.HYBRID -> "styles/hybrid/"
        }
        return base + path
    }
}
