//
//  StyleProvider.kt
//  YarrowMapSDK
//
//  Resolves the base-map style URL for a StyleMode. The tokenized gateway style endpoint
//  (`/api/style/get-style`) currently 500s, so under AUTOMATIC / GIS_ONLY we hand MapLibre the
//  known-good GIS style (`gis.yarrow.uz/styles/{,satellite/,hybrid/}`). Set FallbackPolicy.GATEWAY_ONLY
//  to switch to the metered, tokenized style once the backend is fixed — no other code changes.
//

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
            return gisStyleUrl(mode, config.hosts)
        }
        return gisStyleUrl(mode, config?.hosts ?: YarrowMaps.Hosts.DEFAULT)
    }

    // MARK: Tokenized gateway style (metered) — used when FallbackPolicy == GATEWAY_ONLY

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

    // MARK: Legacy GIS style (known-good today)

    private fun gisStyleUrl(mode: StyleMode, hosts: YarrowMaps.Hosts): String {
        val base = hosts.gis.let { if (it.endsWith("/")) it else "$it/" }
        val path = when (mode) {
            StyleMode.STANDARD -> "styles/"
            StyleMode.SATELLITE -> "styles/satellite/"
            StyleMode.HYBRID -> "styles/hybrid/"
        }
        return base + path
    }
}
