// Contact details of a place (phones, website, social links), normalised the same way whether
// they come from a tapped map POI (PlacePoint, vector-tile attributes) or from /api/search
// (YPlace).
//
// Neither source is typed: tile attributes are flat scalars (an MVT feature cannot hold an
// array, so a list of phones arrives as a JSON string or a separated string), and the search
// endpoints' extra fields are undocumented. So values are read by several spellings
// (`working_hours` / `workingHours` / `openingHours`), numbers are accepted as strings, and a
// value that cannot be made usable is dropped rather than failing the whole place.

package uz.yarrow.map_sdk.model

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uz.yarrow.map_sdk.support.JsonValue
import uz.yarrow.map_sdk.support.exactInt
import uz.yarrow.map_sdk.support.exactLong
import uz.yarrow.map_sdk.support.isAsciiDigit
import uz.yarrow.map_sdk.support.isAsciiLetterOrDigit
import uz.yarrow.map_sdk.support.isSwiftWhitespaceOrNewline
import uz.yarrow.map_sdk.support.percentEncode
import uz.yarrow.map_sdk.support.swiftDouble
import uz.yarrow.map_sdk.support.swiftInt
import uz.yarrow.map_sdk.support.swiftTrim
import uz.yarrow.map_sdk.support.swiftTrimWhitespaces
import java.net.IDN

/**
 * Builds tappable URLs from the raw contact values places carry.
 *
 * ```kotlin
 * PlaceContact.phoneURL(place.phones.firstOrNull() ?: "")?.let { url ->
 *     startActivity(Intent(Intent.ACTION_DIAL, Uri.parse(url)))   // tel:+998712000000
 * }
 * ```
 */
object PlaceContact {

    /**
     * A `tel:` URL for a phone number as written on a place ("+998 (71) 200-00-00" →
     * `tel:+998712000000`). `null` when the text holds fewer than 5 digits.
     */
    fun phoneURL(phone: String): String? {
        val trimmed = phone.swiftTrim()
        val digits = trimmed.filter { it.isAsciiDigit }
        if (digits.length < 5) return null
        return "tel:" + (if (trimmed.startsWith("+")) "+" else "") + digits
    }

    /**
     * A web URL for a website as places store it: a full URL, or a bare host / path
     * ("yarrow.uz", "www.yarrow.uz/about"), which gets `https://`. `null` for text that is not a
     * host name (no dot, spaces, a `mailto:` / `tel:` value).
     */
    fun websiteURL(raw: String): String? {
        var text = raw.swiftTrim()
        if (text.isEmpty() || text.contains(' ')) return null
        val lowered = text.lowercase()
        if (lowered.startsWith("//")) {
            text = "https:$text"
        } else if (!(lowered.startsWith("http://") || lowered.startsWith("https://"))) {
            // Another scheme ("mailto:", "tel:") is not a website; "host:8080" is.
            val colon = lowered.indexOf(':')
            if (colon >= 0 && !lowered.substring(0, colon).contains('.') &&
                !lowered.substring(colon + 1).all { it.isAsciiDigit }
            ) return null
            text = "https://$text"
        }
        val url = lenientURL(text) ?: return null
        val host = url.toHttpUrlOrNull()?.host ?: return null
        if (!host.contains('.') || host.startsWith('.') || host.endsWith('.')) return null
        return url
    }

    /**
     * A profile URL for a social network value: a full URL as it is, otherwise a handle
     * ("@yarrow_uz", "yarrow_uz") turned into the network's profile URL: `t.me/...` for Telegram,
     * `wa.me/<digits>` for a WhatsApp number, and so on. `null` for a handle on a network the SDK
     * doesn't know.
     *
     * @param network the network's name as the place data spells it ("telegram", "Instagram",
     *   "tg", "whatsApp"); case and separators don't matter.
     */
    fun socialURL(network: String, value: String): String? {
        val text = value.swiftTrim()
        if (text.isEmpty()) return null
        val lowered = text.lowercase()
        if (lowered.startsWith("http://") || lowered.startsWith("https://") || lowered.startsWith("//") ||
            lowered.contains(".com/") || lowered.contains(".me/") || lowered.startsWith("t.me/")
        ) {
            return websiteURL(text)
        }
        val kind = SocialNetwork.from(network) ?: return null
        if (kind == SocialNetwork.WHATSAPP) {
            val digits = text.filter { it.isAsciiDigit }
            return if (digits.length >= 7) "https://wa.me/$digits" else null
        }
        val handle = if (text.startsWith("@")) text.substring(1) else text
        if (handle.isEmpty() || !handle.all { it.isAsciiLetterOrDigit || it == '_' || it == '.' || it == '-' }) return null
        return kind.profilePrefix + handle
    }

    /**
     * The URL text as iOS's `URL(string:)` makes it: a non-ASCII host in IDNA (punycode) form and
     * every character outside RFC 3986 percent-encoded. [text] starts with `http://` or `https://`.
     */
    private fun lenientURL(text: String): String? {
        val authorityStart = text.indexOf("://") + 3
        val authorityEnd = text.indexOfAny(charArrayOf('/', '?', '#'), authorityStart).let { if (it < 0) text.length else it }
        var authority = text.substring(authorityStart, authorityEnd)
        if (authority.any { it.code >= 0x80 }) {
            val at = authority.lastIndexOf('@')
            val userInfo = if (at >= 0) authority.substring(0, at + 1) else ""
            val hostPort = authority.substring(at + 1)
            val colon = hostPort.lastIndexOf(':')
            val host = if (colon >= 0) hostPort.substring(0, colon) else hostPort
            val port = if (colon >= 0) hostPort.substring(colon) else ""
            val ascii = runCatching { IDN.toASCII(host, IDN.ALLOW_UNASSIGNED) }.getOrNull() ?: return null
            authority = encodeInvalidCharacters(userInfo) + ascii + port
        }
        return text.substring(0, authorityStart) + authority + encodeInvalidCharacters(text.substring(authorityEnd))
    }

    /**
     * Percent-encodes what RFC 3986 does not allow in a URL: anything but unreserved, reserved and
     * valid `%XX` escapes. `[` and `]` (only legal around an IPv6 host) and a second `#` too.
     */
    private fun encodeInvalidCharacters(part: String): String {
        val out = StringBuilder(part.length)
        var inFragment = false
        var i = 0
        while (i < part.length) {
            val codePoint = part.codePointAt(i)
            val length = Character.charCount(codePoint)
            val c = part[i]
            when {
                c == '%' -> {
                    val valid = i + 2 < part.length && part[i + 1].isHex() && part[i + 2].isHex()
                    out.append(if (valid) "%" else "%25")
                }
                c == '#' -> {
                    out.append(if (inFragment) "%23" else "#")
                    inFragment = true
                }
                codePoint < 0x80 && (c.isAsciiLetterOrDigit || c in URL_SAFE) -> out.append(c)
                else -> out.append(percentEncode(part.substring(i, i + length)) { false })
            }
            i += length
        }
        return out.toString()
    }

    private const val URL_SAFE = "-._~:/?@!$&'()*+,;="

    private fun Char.isHex(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}

// --- Social networks ---

/** The networks a bare handle can be resolved for. */
internal enum class SocialNetwork(val profilePrefix: String) {
    TELEGRAM("https://t.me/"),
    INSTAGRAM("https://instagram.com/"),
    WHATSAPP("https://wa.me/"),
    FACEBOOK("https://facebook.com/"),
    YOUTUBE("https://youtube.com/@"),
    TIKTOK("https://tiktok.com/@"),
    X("https://x.com/");

    companion object {
        fun from(name: String): SocialNetwork? = when (PlaceAttributes.normalize(name)) {
            "telegram", "tg", "telegramchannel" -> TELEGRAM
            "instagram", "insta", "ig" -> INSTAGRAM
            "whatsapp", "wa" -> WHATSAPP
            "facebook", "fb" -> FACEBOOK
            "youtube", "yt" -> YOUTUBE
            "tiktok" -> TIKTOK
            "x", "twitter" -> X
            else -> null
        }
    }
}

// --- PlaceAttributes (internal readers) ---

/**
 * Tolerant readers over a place's attribute object (tile feature attributes or a search row),
 * shared by PlacePoint, the search DTOs, boundaries and admin-area labels.
 */
internal object PlaceAttributes {

    private val PLACEHOLDERS = setOf("null", "none", "nil", "-", "undefined")
    private val PHONE_KEYS = listOf("phone", "phones", "phone_number", "phone_numbers", "tel", "telephone", "mobile")

    /** Key spelling folded away: `working_hours`, `workingHours` and `WorkingHours` all become `workinghours`. */
    fun normalize(key: String): String = key.lowercase().filter { it != '_' && it != '-' && it != ' ' }

    /** The first present, non-`null` value among [names], in any spelling (exact keys first). */
    fun value(obj: Map<String, JsonValue>, names: List<String>): JsonValue? {
        for (name in names) {
            val exact = obj[name]
            if (exact != null && exact !is JsonValue.Null) return exact
        }
        val folded = HashMap<String, JsonValue>()
        for ((key, value) in obj) {
            if (value is JsonValue.Null) continue
            val normalized = normalize(key)
            if (normalized !in folded) folded[normalized] = value
        }
        for (name in names) folded[normalize(name)]?.let { return it }
        return null
    }

    /**
     * The first of [names] holding usable text: a trimmed, non-empty string, or a number written
     * out. A blank `working_hours` does not hide a filled `openingHours`; `"null"` / `"none"` /
     * `"-"` read as absent, as tile attributes carry such placeholders.
     */
    fun string(obj: Map<String, JsonValue>, vararg names: String): String? = string(obj, names.asList())

    fun string(obj: Map<String, JsonValue>, names: List<String>): String? {
        for (name in names) {
            val value = value(obj, listOf(name)) ?: continue
            text(value)?.let { return it }
        }
        return null
    }

    fun text(value: JsonValue): String? = when (value) {
        is JsonValue.Str -> value.value.swiftTrim().takeIf { it.isNotEmpty() && it.lowercase() !in PLACEHOLDERS }
        is JsonValue.Num -> when {
            !value.value.isFinite() -> null
            else -> value.value.exactLong()?.toString() ?: value.value.toString()
        }
        else -> null
    }

    /** A whole number, from a JSON number or a numeric string (the first present value of [names] only). */
    fun int(obj: Map<String, JsonValue>, vararg names: String): Int? =
        when (val value = value(obj, names.asList())) {
            is JsonValue.Num -> value.value.exactInt()
            is JsonValue.Str -> swiftInt(value.value.swiftTrimWhitespaces())
            else -> null
        }

    /** A finite number, from a JSON number or a numeric string ("4.5", "4,5"). */
    fun double(obj: Map<String, JsonValue>, vararg names: String): Double? =
        when (val value = value(obj, names.asList())) {
            is JsonValue.Num -> value.value.takeIf { it.isFinite() }
            is JsonValue.Str -> swiftDouble(value.value.swiftTrimWhitespaces().replace(",", "."))?.takeIf { it.isFinite() }
            else -> null
        }

    /** A JSON object, also when it arrives serialized into a string (tile attributes). */
    fun obj(value: JsonValue?): Map<String, JsonValue>? = when (value) {
        is JsonValue.Obj -> value.value
        is JsonValue.Str -> {
            val trimmed = value.value.swiftTrim()
            if (trimmed.startsWith("{")) JsonValue.parse(trimmed)?.objectValue else null
        }
        else -> null
    }

    /** Whether [obj] holds a non-`null` value under [name] (in any spelling). */
    fun contains(obj: Map<String, JsonValue>, name: String): Boolean = value(obj, listOf(name)) != null

    // --- Phones ---

    /**
     * The phone numbers of a place, `null` when it names none. Accepts an array, a JSON array
     * serialized into a string (`"[\"+998 71 200 00 00\"]"`), or one string with several numbers
     * separated by `,` `;` `/` `|` or new lines. Blanks and duplicates are dropped, order kept.
     */
    fun phones(obj: Map<String, JsonValue>): List<String>? {
        var raw = value(obj, PHONE_KEYS)
        if (raw == null) {
            val contacts = obj(value(obj, listOf("contacts", "contact")))
            if (contacts != null) raw = value(contacts, PHONE_KEYS)
        }
        return raw?.let { phones(it) }
    }

    fun phones(value: JsonValue): List<String> {
        val result = mutableListOf<String>()
        fun add(candidate: String) {
            val trimmed = candidate.trim { it.isSwiftWhitespaceOrNewline() || it == '"' || it == '\'' }
            if (trimmed.any { it.isAsciiDigit } && trimmed !in result) result.add(trimmed)
        }
        when (value) {
            is JsonValue.Arr -> value.value.forEach { item -> phones(item).forEach(::add) }
            is JsonValue.Num -> text(value)?.let(::add)
            is JsonValue.Str -> {
                val trimmed = value.value.swiftTrim()
                if (trimmed.startsWith("[")) {
                    val array = JsonValue.parse(trimmed)
                    if (array is JsonValue.Arr) return phones(array)
                }
                trimmed.split(',', ';', '/', '|', '\n').forEach(::add)
            }
            else -> Unit
        }
        return result
    }
}
