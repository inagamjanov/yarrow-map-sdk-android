// Weather models returned by WeatherManager. Decoded straight from the GIS weather endpoint,
// which serves an OpenWeather-style payload, so the models keep the wire field names (as Gson
// @SerializedName). Decoding is strict, like the iOS SDK's: a missing required field, or a field
// of the wrong JSON type, fails the whole forecast with YarrowError.Decoding instead of leaving a
// null or 0 in a non-null property.

package uz.yarrow.map_sdk.model

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.annotations.SerializedName
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.dto.WireValues

data class YForecast(
    val list: List<YForecastEntry>,
) {
    /** The nearest forecast entry (the first one the endpoint returns). */
    val current: YForecastEntry?
        get() = list.firstOrNull()
}

data class YForecastEntry(
    val dt: Long,
    val main: YWeatherMetrics,
    val weather: List<YWeatherCondition>,
    val clouds: YWeatherClouds? = null,
    val wind: YWeatherWind? = null,
    val visibility: Int? = null,
    val pop: Double? = null,
) {
    /** The primary condition (icon / description). */
    val condition: YWeatherCondition?
        get() = weather.firstOrNull()
}

data class YWeatherMetrics(
    val temp: Double,
    @SerializedName("feels_like") val feelsLike: Double,
    @SerializedName("temp_min") val tempMin: Double,
    @SerializedName("temp_max") val tempMax: Double,
    val pressure: Int? = null,
    val humidity: Int? = null,
)

data class YWeatherCondition(
    val id: Int,
    val main: String,
    val description: String,
    val icon: String,
)

data class YWeatherClouds(val all: Int)

data class YWeatherWind(
    val speed: Double,
    val deg: Int? = null,
    val gust: Double? = null,
)

// --- Strict decoding ---

/**
 * Decodes a forecast the way Swift's synthesized `Decodable` does: required fields must be present
 * and non-`null`; optional ones may be missing or `null` but not of the wrong type; integers accept
 * whole numbers written with a fraction (`1012.0`) and reject `1012.5` and quoted numbers. One bad
 * entry fails the whole forecast.
 */
internal object YForecastDecoder {

    fun decode(json: JsonElement?): YForecast {
        val forecast = Fields.of(json, "forecast")
        return YForecast(list = forecast.array("list").mapIndexed { index, element -> entry(element, "list[$index]") })
    }

    private fun entry(json: JsonElement, path: String): YForecastEntry {
        val c = Fields.of(json, path)
        return YForecastEntry(
            dt = c.long("dt"),
            main = metrics(c.element("main"), "$path.main"),
            weather = c.array("weather").mapIndexed { index, element -> condition(element, "$path.weather[$index]") },
            clouds = c.optional("clouds")?.let { YWeatherClouds(all = Fields.of(it, "$path.clouds").int("all")) },
            wind = c.optional("wind")?.let { wind(it, "$path.wind") },
            visibility = c.optionalInt("visibility"),
            pop = c.optionalDouble("pop"),
        )
    }

    private fun metrics(json: JsonElement, path: String): YWeatherMetrics {
        val c = Fields.of(json, path)
        return YWeatherMetrics(
            temp = c.double("temp"),
            feelsLike = c.double("feels_like"),
            tempMin = c.double("temp_min"),
            tempMax = c.double("temp_max"),
            pressure = c.optionalInt("pressure"),
            humidity = c.optionalInt("humidity"),
        )
    }

    private fun condition(json: JsonElement, path: String): YWeatherCondition {
        val c = Fields.of(json, path)
        return YWeatherCondition(id = c.int("id"), main = c.string("main"), description = c.string("description"), icon = c.string("icon"))
    }

    private fun wind(json: JsonElement, path: String): YWeatherWind {
        val c = Fields.of(json, path)
        return YWeatherWind(speed = c.double("speed"), deg = c.optionalInt("deg"), gust = c.optionalDouble("gust"))
    }

    private class Fields(private val obj: JsonObject, private val path: String) {

        /** A required member: present and not `null`. */
        fun element(key: String): JsonElement =
            obj.get(key)?.takeIf { !it.isJsonNull } ?: fail("missing value for '${where(key)}'")

        /** An optional member: `null` when missing or JSON `null`. */
        fun optional(key: String): JsonElement? = obj.get(key)?.takeIf { !it.isJsonNull }

        fun array(key: String): List<JsonElement> {
            val value = element(key)
            if (!value.isJsonArray) fail("'${where(key)}' is not an array")
            return value.asJsonArray.toList()
        }

        fun string(key: String): String = WireValues.string(element(key)) ?: fail("'${where(key)}' is not a string")

        fun double(key: String): Double = number(key, element(key))

        fun optionalDouble(key: String): Double? = optional(key)?.let { number(key, it) }

        fun long(key: String): Long = whole(key, element(key))

        fun int(key: String): Int = toInt(key, whole(key, element(key)))

        fun optionalInt(key: String): Int? = optional(key)?.let { toInt(key, whole(key, it)) }

        private fun number(key: String, value: JsonElement): Double =
            WireValues.number(value)?.let { WireValues.finiteDouble(it) } ?: fail("'${where(key)}' is not a number")

        private fun whole(key: String, value: JsonElement): Long =
            WireValues.number(value)?.let { WireValues.exactLong(it) } ?: fail("'${where(key)}' is not an integer")

        private fun toInt(key: String, value: Long): Int =
            value.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt() ?: fail("'${where(key)}' does not fit an Int")

        private fun where(key: String): String = if (path.isEmpty()) key else "$path.$key"

        private fun fail(reason: String): Nothing = throw YarrowError.Decoding("weather: $reason")

        companion object {
            fun of(json: JsonElement?, path: String): Fields {
                val obj = json?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: throw YarrowError.Decoding("weather: '$path' is not an object")
                return Fields(obj, path)
            }
        }
    }
}
