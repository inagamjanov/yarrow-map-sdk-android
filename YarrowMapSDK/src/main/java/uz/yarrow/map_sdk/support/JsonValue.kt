//
//  JsonValue.kt
//  YarrowMapSDK
//
//  A type-safe representation of an arbitrary JSON value. Used where the API accepts or returns
//  free-form JSON (map-editor suggestion geometry and properties). Bridges to Gson's tree model
//  so it can be encoded into request bodies and decoded from untyped responses.
//

package uz.yarrow.map_sdk.support

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

/** An arbitrary JSON value: `null`, boolean, number, string, array, or object. */
sealed class JsonValue {

    object Null : JsonValue()
    data class Bool(val value: Boolean) : JsonValue()
    data class Num(val value: Double) : JsonValue()
    data class Str(val value: String) : JsonValue()
    data class Arr(val value: List<JsonValue>) : JsonValue()
    data class Obj(val value: Map<String, JsonValue>) : JsonValue()

    // MARK: Accessors

    /** The string payload, or `null` when the value is not a string. */
    val stringValue: String? get() = (this as? Str)?.value

    /** The numeric payload as [Double], or `null` when the value is not a number. */
    val doubleValue: Double? get() = (this as? Num)?.value

    /** The numeric payload as [Int], or `null` when it is not a whole number. */
    val intValue: Int?
        get() = (this as? Num)?.value?.let { if (it % 1.0 == 0.0) it.toInt() else null }

    /** The boolean payload, or `null` when the value is not a boolean. */
    val boolValue: Boolean? get() = (this as? Bool)?.value

    /** The array payload, or `null` when the value is not an array. */
    val arrayValue: List<JsonValue>? get() = (this as? Arr)?.value

    /** The object payload, or `null` when the value is not an object. */
    val objectValue: Map<String, JsonValue>? get() = (this as? Obj)?.value

    /** Object member access; `null` for non-objects and missing keys. */
    operator fun get(key: String): JsonValue? = objectValue?.get(key)

    // MARK: Gson bridge

    /** Converts this value into a Gson tree for serialization. */
    fun toGson(): JsonElement = when (this) {
        is Null -> JsonNull.INSTANCE
        is Bool -> JsonPrimitive(value)
        is Num -> JsonPrimitive(value)
        is Str -> JsonPrimitive(value)
        is Arr -> JsonArray().apply { value.forEach { add(it.toGson()) } }
        is Obj -> JsonObject().apply { value.forEach { (k, v) -> add(k, v.toGson()) } }
    }

    companion object {
        fun of(value: String): JsonValue = Str(value)
        fun of(value: Int): JsonValue = Num(value.toDouble())
        fun of(value: Double): JsonValue = Num(value)
        fun of(value: Boolean): JsonValue = Bool(value)

        /** Builds a [JsonValue] tree from a Gson element (or `null`). */
        fun from(element: JsonElement?): JsonValue = when {
            element == null || element.isJsonNull -> Null
            element.isJsonObject -> Obj(
                element.asJsonObject.entrySet().associate { (k, v) -> k to from(v) }
            )
            element.isJsonArray -> Arr(element.asJsonArray.map { from(it) })
            element.isJsonPrimitive -> {
                val primitive = element.asJsonPrimitive
                when {
                    primitive.isBoolean -> Bool(primitive.asBoolean)
                    primitive.isNumber -> Num(primitive.asDouble)
                    else -> Str(primitive.asString)
                }
            }
            else -> Null
        }
    }
}
