// Base-map style and theme selection.

package uz.yarrow.map_sdk.map

/** The base-map style rendered by the map view. */
enum class StyleMode {
    STANDARD, SATELLITE, HYBRID;

    /**
     * The `map_type` query parameter value expected by the gateway style endpoint;
     * [STANDARD] maps to `"default"`.
     */
    internal val mapTypeParameter: String
        get() = when (this) {
            STANDARD -> "default"
            SATELLITE -> "satellite"
            HYBRID -> "hybrid"
        }
}

/**
 * The light or dark appearance variant of the current style. Only [StyleMode.STANDARD] has a dark
 * variant (the Yarrow web app's dark map); satellite and hybrid look the same in both themes.
 */
enum class MapTheme {
    LIGHT, DARK;

    internal val wireValue: String
        get() = name.lowercase()
}
