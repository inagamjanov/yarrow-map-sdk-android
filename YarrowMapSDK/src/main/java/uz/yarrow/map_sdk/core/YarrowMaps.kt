//
//  YarrowMaps.kt
//  YarrowMapSDK
//
//  Global SDK configuration. Configure once with an access token at launch; the map view and
//  service managers read this configuration lazily. This is the equivalent of MapBox's
//  `MapboxOptions.accessToken` / Yandex's `MapKit.setApiKey(_:)`.
//

package uz.yarrow.map_sdk.core

import android.util.Log

/** Global SDK configuration entry point. Configure once, early, before rendering a map or using a manager. */
object YarrowMaps {

    private const val LOG_TAG = "YarrowSDK"

    private val lock = Any()
    @Volatile
    private var _configuration: Configuration? = null

    // MARK: - Nested types

    /** The gateway and legacy GIS base URLs used by the map services. */
    data class Hosts(
        /** The metered API gateway (`https://api.yarrow.uz/api/`). Trailing slash required. */
        val gateway: String,
        /** The legacy GIS host (`https://gis.yarrow.uz/`). Serves style, icons, weather, and legacy routing / reverse-geocode. */
        val gis: String,
    ) {
        companion object {
            val DEFAULT = Hosts(
                gateway = "https://api.yarrow.uz/api/",
                gis = "https://gis.yarrow.uz/",
            )
        }
    }

    /** Behaviour when a gateway endpoint is unavailable. */
    enum class FallbackPolicy {
        /** Try the gateway; on a 5xx or decode failure, retry the legacy GIS variant. Default. */
        AUTOMATIC,

        /** Use the gateway only and surface its errors without falling back. */
        GATEWAY_ONLY,

        /** Use the legacy GIS variant directly. For debugging or an unavailable gateway. */
        GIS_ONLY,
    }

    /**
     * The full configuration object stored by [configure]. Managers read it at call time, so a
     * runtime language switch or token rotation takes effect without re-creating any objects.
     */
    data class Configuration(
        /**
         * The project key (`yarrow_live_sk_…`). Sent as the `api_key` query parameter on every
         * metered map-service request; not used as a bearer token.
         */
        var accessToken: String,
        /** Language for tile labels and service responses ("ru" / "uz" / "en"). Sent as `Accept-Language`. */
        var language: String = "ru",
        /** Base URLs for the map services. */
        var hosts: Hosts = Hosts.DEFAULT,
        /** Behaviour when a gateway endpoint is unavailable. */
        var fallback: FallbackPolicy = FallbackPolicy.AUTOMATIC,
    )

    // MARK: - Configure

    /** Configure the SDK. Call once, early. Calling again replaces the configuration and logs a warning. */
    fun configure(configuration: Configuration) {
        synchronized(lock) {
            if (_configuration != null) {
                Log.w(LOG_TAG, "YarrowMaps: already configured — replacing the existing configuration")
            }
            _configuration = configuration
        }
    }

    /** Convenience overload of [configure]. */
    fun configure(
        accessToken: String,
        language: String = "ru",
        fallback: FallbackPolicy = FallbackPolicy.AUTOMATIC,
    ) {
        configure(Configuration(accessToken = accessToken, language = language, fallback = fallback))
    }

    // MARK: - State

    /** Whether [configure] has been called. */
    val isConfigured: Boolean
        get() = synchronized(lock) { _configuration != null }

    /**
     * The active configuration, as a lock-protected snapshot copy — readers on background threads
     * get a consistent value with a proper happens-before edge (mirrors the iOS SDK's value-type
     * semantics). Throws if [configure] has not been called, so a missing token fails fast rather
     * than failing every request silently.
     */
    internal val configuration: Configuration
        get() = synchronized(lock) {
            _configuration?.copy() ?: throw IllegalStateException(
                "YarrowMaps is not configured. Call YarrowMaps.configure(accessToken = …) before using the SDK."
            )
        }

    /** Non-throwing snapshot accessor for code paths that must tolerate an unconfigured SDK. */
    internal val configurationOrNull: Configuration?
        get() = synchronized(lock) { _configuration?.copy() }

    // MARK: - Runtime settings

    /** The access token. Settable so the host app can rotate it at runtime. */
    var accessToken: String
        get() = configuration.accessToken
        set(value) = synchronized(lock) { _configuration?.accessToken = value }

    /** UI and API language. Settable; changes apply to subsequent requests. */
    var language: String
        get() = synchronized(lock) { _configuration?.language ?: "ru" }
        set(value) = synchronized(lock) { _configuration?.language = value }

    /** The fallback policy currently in effect. */
    var fallbackPolicy: FallbackPolicy
        get() = synchronized(lock) { _configuration?.fallback ?: FallbackPolicy.AUTOMATIC }
        set(value) = synchronized(lock) { _configuration?.fallback = value }
}
