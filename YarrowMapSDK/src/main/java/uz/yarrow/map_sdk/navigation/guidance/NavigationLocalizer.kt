// Every user-facing navigation string in one table: maneuver instructions, spoken prompts,
// distance / duration formatting and the drop-in UI labels, in Russian, Uzbek (Latin) and
// English. Instructions are generated from a maneuver's structured fields instead of the backend
// text, which mixes languages and carries placeholder street names ("the road").
//
// Kept in Kotlin rather than string resources: the language follows YarrowMaps.language, not the
// device locale.

package uz.yarrow.map_sdk.navigation.guidance

import android.content.Context
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.navigation.models.Maneuver
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * Formatting helpers for navigation UI, in the SDK language (`YarrowMaps.language`) unless one is
 * given ("ru" / "uz" / "en").
 */
object NavigationFormatter {

    /** A distance for display: "350 м", "1,2 км", "12 km". */
    @JvmStatic
    @JvmOverloads
    fun distance(meters: Double, language: String? = null): String =
        NavigationLocalizer(language).displayDistance(meters)

    /** A duration for display: "12 мин", "1 ч 5 мин", "<1 min". */
    @JvmStatic
    @JvmOverloads
    fun duration(seconds: Double, language: String? = null): String =
        NavigationLocalizer(language).displayDuration(seconds)

    /** A clock time for display (e.g. the ETA): "14:35", or "2:35 PM" in English. */
    @JvmStatic
    @JvmOverloads
    fun time(date: Date, language: String? = null): String =
        NavigationLocalizer(language).displayTime(date)

    /** A ground speed (m/s, e.g. `NavigationLocation.speed`) for display: "42 км/ч", "42 km/h". */
    @JvmStatic
    @JvmOverloads
    fun speed(metersPerSecond: Double, language: String? = null): String {
        val localizer = NavigationLocalizer(language)
        return "${NavigationLocalizer.speedValue(metersPerSecond)} ${localizer.string(NavigationLocalizer.Key.SPEED_UNIT)}"
    }
}

internal class NavigationLocalizer(val language: Language) {

    enum class Language(val rawValue: String, val voiceTag: String) {
        RU("ru", "ru-RU"),
        UZ("uz", "uz-UZ"),
        EN("en", "en-US");

        companion object {
            fun fromRawValue(raw: String): Language? = entries.firstOrNull { it.rawValue == raw }
        }
    }

    /**
     * Resolves "ru", "ru-RU", "uz_Latn", "en-GB", ... onto a supported language; `null` uses
     * `YarrowMaps.language`. Unknown languages fall back to Russian, the SDK default.
     */
    constructor(language: String? = null) : this(resolve(language ?: YarrowMaps.language))

    // --- UI labels ---

    enum class Key {
        END, DONE, START, REROUTING, ARRIVED, THEN, OVERVIEW, RECENTER, MUTE, UNMUTE,
        DESTINATION, ARRIVAL, OFF_ROUTE, REMAINING,
        LOCATION_UNAVAILABLE, LOCATION_UNAVAILABLE_HINT, OPEN_SETTINGS,
        PRECISE_LOCATION_OFF,
        REROUTE_FAILED, REROUTE_FAILED_OFFLINE, REROUTE_FAILED_NO_ROUTE, REROUTE_FAILED_RETRY,
        REROUTE_FAILED_SERVER,
        END_CONFIRMATION, CANCEL,
        SPEED, SPEED_UNIT,

        // The maneuver list and its panel in the drop-in overlay.
        MANEUVER_LIST, CLOSE, SHOW_MANEUVER_LIST, NEXT_MANEUVER, PASSED_MANEUVER,
        HIDE_MANEUVER_LIST,
    }

    fun string(key: Key): String = when (language) {
        Language.RU -> when (key) {
            Key.END -> "Завершить"
            Key.DONE -> "Готово"
            Key.START -> "Поехали"
            Key.REROUTING -> "Перестраиваем маршрут…"
            Key.ARRIVED -> "Вы прибыли"
            Key.THEN -> "Затем"
            Key.OVERVIEW -> "Обзор маршрута"
            Key.RECENTER -> "Продолжить"
            Key.MUTE -> "Выключить звук"
            Key.UNMUTE -> "Включить звук"
            Key.DESTINATION -> "Пункт назначения"
            Key.ARRIVAL -> "Прибытие"
            Key.OFF_ROUTE -> "Вы отклонились от маршрута"
            Key.REMAINING -> "осталось"
            Key.LOCATION_UNAVAILABLE -> "Нет доступа к геолокации"
            Key.LOCATION_UNAVAILABLE_HINT -> "Разрешите доступ к местоположению в Настройках"
            Key.OPEN_SETTINGS -> "Настройки"
            Key.PRECISE_LOCATION_OFF -> "Точное местоположение выключено"
            Key.REROUTE_FAILED -> "Не удалось перестроить маршрут"
            Key.REROUTE_FAILED_OFFLINE -> "Нет подключения к интернету"
            Key.REROUTE_FAILED_NO_ROUTE -> "Здесь маршрут построить нельзя"
            Key.REROUTE_FAILED_RETRY -> "Попробуем ещё раз через несколько секунд"
            Key.REROUTE_FAILED_SERVER -> "Ошибка сервиса маршрутов"
            Key.END_CONFIRMATION -> "Завершить маршрут?"
            Key.CANCEL -> "Отмена"
            Key.SPEED -> "Скорость"
            Key.SPEED_UNIT -> "км/ч"
            Key.MANEUVER_LIST -> "Маршрут по шагам"
            Key.CLOSE -> "Закрыть"
            Key.SHOW_MANEUVER_LIST -> "Показать все манёвры"
            Key.NEXT_MANEUVER -> "Следующий манёвр"
            Key.PASSED_MANEUVER -> "Пройдено"
            Key.HIDE_MANEUVER_LIST -> "Скрыть манёвры"
        }
        Language.UZ -> when (key) {
            Key.END -> "Tugatish"
            Key.DONE -> "Tayyor"
            Key.START -> "Boshlash"
            Key.REROUTING -> "Marshrut qayta tuzilmoqda…"
            Key.ARRIVED -> "Yetib keldingiz"
            Key.THEN -> "So'ng"
            Key.OVERVIEW -> "Marshrut ko'rinishi"
            Key.RECENTER -> "Davom etish"
            Key.MUTE -> "Ovozni o'chirish"
            Key.UNMUTE -> "Ovozni yoqish"
            Key.DESTINATION -> "Manzil"
            Key.ARRIVAL -> "Yetib borish"
            Key.OFF_ROUTE -> "Siz marshrutdan chetga chiqdingiz"
            Key.REMAINING -> "qoldi"
            Key.LOCATION_UNAVAILABLE -> "Joylashuvga ruxsat yo'q"
            Key.LOCATION_UNAVAILABLE_HINT -> "Sozlamalarda joylashuvga ruxsat bering"
            Key.OPEN_SETTINGS -> "Sozlamalar"
            Key.PRECISE_LOCATION_OFF -> "Aniq joylashuv o'chirilgan"
            Key.REROUTE_FAILED -> "Marshrutni qayta tuzib bo'lmadi"
            Key.REROUTE_FAILED_OFFLINE -> "Internetga ulanish yo'q"
            Key.REROUTE_FAILED_NO_ROUTE -> "Bu yerda marshrut tuzib bo'lmaydi"
            Key.REROUTE_FAILED_RETRY -> "Bir necha soniyadan so'ng qayta urinib ko'ramiz"
            Key.REROUTE_FAILED_SERVER -> "Marshrut xizmatida xatolik"
            Key.END_CONFIRMATION -> "Marshrutni tugatasizmi?"
            Key.CANCEL -> "Bekor qilish"
            Key.SPEED -> "Tezlik"
            Key.SPEED_UNIT -> "km/soat"
            Key.MANEUVER_LIST -> "Qadamma-qadam marshrut"
            Key.CLOSE -> "Yopish"
            Key.SHOW_MANEUVER_LIST -> "Barcha manevrlarni ko'rsatish"
            Key.NEXT_MANEUVER -> "Keyingi manevr"
            Key.PASSED_MANEUVER -> "O'tildi"
            Key.HIDE_MANEUVER_LIST -> "Manevrlarni yashirish"
        }
        Language.EN -> when (key) {
            Key.END -> "End"
            Key.DONE -> "Done"
            Key.START -> "Start"
            Key.REROUTING -> "Recalculating route…"
            Key.ARRIVED -> "You have arrived"
            Key.THEN -> "Then"
            Key.OVERVIEW -> "Route overview"
            Key.RECENTER -> "Recenter"
            Key.MUTE -> "Mute"
            Key.UNMUTE -> "Unmute"
            Key.DESTINATION -> "Destination"
            Key.ARRIVAL -> "Arrival"
            Key.OFF_ROUTE -> "You are off route"
            Key.REMAINING -> "left"
            Key.LOCATION_UNAVAILABLE -> "Location unavailable"
            Key.LOCATION_UNAVAILABLE_HINT -> "Allow location access in Settings"
            Key.OPEN_SETTINGS -> "Settings"
            Key.PRECISE_LOCATION_OFF -> "Precise location is off"
            Key.REROUTE_FAILED -> "Couldn't recalculate the route"
            Key.REROUTE_FAILED_OFFLINE -> "No internet connection"
            Key.REROUTE_FAILED_NO_ROUTE -> "Routing isn't available here"
            Key.REROUTE_FAILED_RETRY -> "Trying again in a few seconds"
            Key.REROUTE_FAILED_SERVER -> "Routing service error"
            Key.END_CONFIRMATION -> "End the route?"
            Key.CANCEL -> "Cancel"
            Key.SPEED -> "Speed"
            Key.SPEED_UNIT -> "km/h"
            Key.MANEUVER_LIST -> "Directions"
            Key.CLOSE -> "Close"
            Key.SHOW_MANEUVER_LIST -> "Show all maneuvers"
            Key.NEXT_MANEUVER -> "Next maneuver"
            Key.PASSED_MANEUVER -> "Passed"
            Key.HIDE_MANEUVER_LIST -> "Hide maneuvers"
        }
    }

    /**
     * How to turn precise location back on, naming the app as its settings show it:
     * "Включите «Точное местоположение» для Yarrow в настройках приложения". Without a name, just
     * the switch. (Android's switch is "Use precise location" in the app's location permission,
     * not iOS's "Precise Location".)
     */
    fun preciseLocationOffHint(appName: String?): String {
        val name = appName?.takeIf { it.isNotEmpty() }
        return when (language) {
            Language.RU -> if (name != null) {
                "Включите «Точное местоположение» для $name в настройках приложения"
            } else {
                "Включите «Точное местоположение» в настройках приложения"
            }
            Language.UZ -> if (name != null) {
                "Ilova sozlamalarida $name uchun «Aniq joylashuv»ni yoqing"
            } else {
                "Ilova sozlamalarida «Aniq joylashuv»ni yoqing"
            }
            Language.EN -> if (name != null) {
                "Turn on “Use precise location” for $name in the app settings"
            } else {
                "Turn on “Use precise location” in the app settings"
            }
        }
    }

    // --- Opening hours (place details) ---

    enum class HoursTitle { OPEN, CLOSED, OPEN_24 }

    /** Which day a change of opening state falls on, relative to now. */
    sealed class HoursDay {
        data object Today : HoursDay()
        data object Tomorrow : HoursDay()

        /** Another day, named by its short weekday ("пн", "du", "mon"). */
        data class Weekday(val name: String) : HoursDay()
    }

    fun hoursTitle(title: HoursTitle): String = when (language) {
        Language.RU -> when (title) {
            HoursTitle.OPEN -> "Открыто"
            HoursTitle.CLOSED -> "Закрыто"
            HoursTitle.OPEN_24 -> "Круглосуточно"
        }
        Language.UZ -> when (title) {
            HoursTitle.OPEN -> "Ochiq"
            HoursTitle.CLOSED -> "Yopiq"
            HoursTitle.OPEN_24 -> "Kecha-kunduz"
        }
        Language.EN -> when (title) {
            HoursTitle.OPEN -> "Open"
            HoursTitle.CLOSED -> "Closed"
            HoursTitle.OPEN_24 -> "Open 24 hours"
        }
    }

    /** A closed day in a week table. */
    val hoursDayOff: String
        get() = when (language) {
            Language.RU -> "Выходной"
            Language.UZ -> "Dam olish kuni"
            Language.EN -> "Closed"
        }

    /** A week-table row covering all seven days. */
    val hoursEveryDay: String
        get() = when (language) {
            Language.RU -> "Ежедневно"
            Language.UZ -> "Har kuni"
            Language.EN -> "Every day"
        }

    /** Short weekday name, Monday = 0: "Пн", "Du", "Mon". */
    fun weekdayShort(mondayIndex: Int): String {
        val names = when (language) {
            Language.RU -> listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
            Language.UZ -> listOf("Du", "Se", "Ch", "Pa", "Ju", "Sh", "Ya")
            Language.EN -> listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        }
        return names[((mondayIndex % 7) + 7) % 7]
    }

    /** "Закроется в 18:00", "18:00 da yopiladi", "Closes at 18:00"; with another day "Закроется в пн в 00:00". */
    fun hoursCloses(time: String, day: HoursDay): String = when (language) {
        Language.RU -> if (day is HoursDay.Weekday) "Закроется в ${day.name} в $time" else "Закроется в $time"
        Language.UZ -> if (day is HoursDay.Weekday) "${capitalized(day.name)} $time da yopiladi" else "$time da yopiladi"
        Language.EN -> if (day is HoursDay.Weekday) "Closes ${capitalized(day.name)} at $time" else "Closes at $time"
    }

    /** "Откроется в 09:00", "Откроется завтра в 09:00", "Откроется в пн в 09:00". */
    fun hoursOpens(time: String, day: HoursDay): String = when (language) {
        Language.RU -> when (day) {
            HoursDay.Today -> "Откроется в $time"
            HoursDay.Tomorrow -> "Откроется завтра в $time"
            is HoursDay.Weekday -> "Откроется в ${day.name} в $time"
        }
        Language.UZ -> when (day) {
            HoursDay.Today -> "$time da ochiladi"
            HoursDay.Tomorrow -> "Ertaga $time da ochiladi"
            is HoursDay.Weekday -> "${capitalized(day.name)} $time da ochiladi"
        }
        Language.EN -> when (day) {
            HoursDay.Today -> "Opens at $time"
            HoursDay.Tomorrow -> "Opens tomorrow at $time"
            is HoursDay.Weekday -> "Opens ${capitalized(day.name)} at $time"
        }
    }

    // --- Instructions (display) ---

    /**
     * The full instruction for a maneuver, e.g. "Поверните налево на Sayxun shoh ko‘cha". An
     * intermediate stop is named with its number when the trip has several: "Промежуточная точка 2".
     */
    fun instruction(maneuver: Maneuver): String {
        if (maneuver.kind == Maneuver.Kind.WAYPOINT) return stopName(maneuver.stopNumber)
        return instruction(maneuver.kind, maneuver.direction, maneuver.street)
    }

    /** The instruction without the street, e.g. "Поверните налево", for compact "then" hints. */
    fun shortInstruction(maneuver: Maneuver): String {
        if (maneuver.kind == Maneuver.Kind.WAYPOINT) return stopName(maneuver.stopNumber)
        return instruction(maneuver.kind, maneuver.direction, street = null)
    }

    /**
     * An intermediate stop: "Промежуточная точка", or with its number "Промежуточная точка 2".
     * Uzbek puts the number first, as an ordinal: "2-oraliq nuqta".
     */
    fun stopName(number: Int?): String = when (language) {
        Language.RU -> if (number != null) "Промежуточная точка $number" else "Промежуточная точка"
        Language.UZ -> if (number != null) "$number-oraliq nuqta" else "Oraliq nuqta"
        Language.EN -> if (number != null) "Stopover $number" else "Stopover"
    }

    fun instruction(kind: Maneuver.Kind, direction: Maneuver.Direction, street: String?): String = when (language) {
        Language.RU -> russianInstruction(kind, direction, street)
        Language.UZ -> uzbekInstruction(kind, direction, street)
        Language.EN -> englishInstruction(kind, direction, street)
    }

    private fun russianInstruction(kind: Maneuver.Kind, direction: Maneuver.Direction, street: String?): String =
        when (kind) {
            Maneuver.Kind.DEPART -> street?.let { "Двигайтесь по $it" } ?: "Начните движение по маршруту"
            Maneuver.Kind.CONTINUE -> street?.let { "Продолжайте движение по $it" } ?: "Продолжайте движение прямо"
            Maneuver.Kind.UTURN -> "Развернитесь"
            Maneuver.Kind.ROUNDABOUT -> "Въезжайте на круговое движение"
            Maneuver.Kind.WAYPOINT -> stopName(null)
            Maneuver.Kind.ARRIVE -> "Прибытие в пункт назначения"
            Maneuver.Kind.TURN -> {
                val verb = when (direction) {
                    Maneuver.Direction.LEFT -> "Поверните налево"
                    Maneuver.Direction.RIGHT -> "Поверните направо"
                    Maneuver.Direction.SLIGHT_LEFT -> "Плавно поверните налево"
                    Maneuver.Direction.SLIGHT_RIGHT -> "Плавно поверните направо"
                    Maneuver.Direction.SHARP_LEFT -> "Резко поверните налево"
                    Maneuver.Direction.SHARP_RIGHT -> "Резко поверните направо"
                    Maneuver.Direction.UTURN -> null
                    Maneuver.Direction.STRAIGHT -> null
                }
                when {
                    direction == Maneuver.Direction.UTURN -> "Развернитесь"
                    verb == null -> street?.let { "Продолжайте движение по $it" } ?: "Продолжайте движение прямо"
                    else -> street?.let { "$verb на $it" } ?: verb
                }
            }
        }

    private fun uzbekInstruction(kind: Maneuver.Kind, direction: Maneuver.Direction, street: String?): String =
        when (kind) {
            Maneuver.Kind.DEPART -> street?.let { "$it bo'ylab harakatlaning" } ?: "Marshrut bo'ylab harakatni boshlang"
            Maneuver.Kind.CONTINUE -> street?.let { "$it bo'ylab to'g'riga harakatlaning" } ?: "To'g'riga harakatlaning"
            Maneuver.Kind.UTURN -> "Orqaga qayriling"
            Maneuver.Kind.ROUNDABOUT -> "Aylanma harakatga kiring"
            Maneuver.Kind.WAYPOINT -> stopName(null)
            Maneuver.Kind.ARRIVE -> "Manzilga yetib borasiz"
            Maneuver.Kind.TURN -> {
                val verb = when (direction) {
                    Maneuver.Direction.LEFT -> "Chapga buriling"
                    Maneuver.Direction.RIGHT -> "O'ngga buriling"
                    Maneuver.Direction.SLIGHT_LEFT -> "Yengil chapga buriling"
                    Maneuver.Direction.SLIGHT_RIGHT -> "Yengil o'ngga buriling"
                    Maneuver.Direction.SHARP_LEFT -> "Keskin chapga buriling"
                    Maneuver.Direction.SHARP_RIGHT -> "Keskin o'ngga buriling"
                    Maneuver.Direction.UTURN -> null
                    Maneuver.Direction.STRAIGHT -> null
                }
                when {
                    direction == Maneuver.Direction.UTURN -> "Orqaga qayriling"
                    verb == null -> street?.let { "$it bo'ylab to'g'riga harakatlaning" } ?: "To'g'riga harakatlaning"
                    else -> street?.let { "$verb, $it" } ?: verb
                }
            }
        }

    private fun englishInstruction(kind: Maneuver.Kind, direction: Maneuver.Direction, street: String?): String =
        when (kind) {
            Maneuver.Kind.DEPART -> street?.let { "Head along $it" } ?: "Head along the route"
            Maneuver.Kind.CONTINUE -> street?.let { "Continue on $it" } ?: "Continue straight"
            Maneuver.Kind.UTURN -> "Make a U-turn"
            Maneuver.Kind.ROUNDABOUT -> "Enter the roundabout"
            Maneuver.Kind.WAYPOINT -> stopName(null)
            Maneuver.Kind.ARRIVE -> "Arrive at your destination"
            Maneuver.Kind.TURN -> {
                val verb = when (direction) {
                    Maneuver.Direction.LEFT -> "Turn left"
                    Maneuver.Direction.RIGHT -> "Turn right"
                    Maneuver.Direction.SLIGHT_LEFT -> "Bear left"
                    Maneuver.Direction.SLIGHT_RIGHT -> "Bear right"
                    Maneuver.Direction.SHARP_LEFT -> "Turn sharp left"
                    Maneuver.Direction.SHARP_RIGHT -> "Turn sharp right"
                    Maneuver.Direction.UTURN -> null
                    Maneuver.Direction.STRAIGHT -> null
                }
                when {
                    direction == Maneuver.Direction.UTURN -> "Make a U-turn"
                    verb == null -> street?.let { "Continue on $it" } ?: "Continue straight"
                    else -> street?.let { "$verb onto $it" } ?: verb
                }
            }
        }

    // --- Spoken prompts ---

    /**
     * A prompt for an upcoming maneuver. With a [distance] it is the early "prepare" prompt
     * ("Через 300 метров поверните налево на ..."); without one it is the "now" prompt, optionally
     * chained with a closely following maneuver ("Поверните налево, затем поверните направо").
     */
    fun spokenInstruction(maneuver: Maneuver, distance: Double?, then: Maneuver? = null): String {
        if (maneuver.kind == Maneuver.Kind.WAYPOINT) {
            // Reaching the stop is announced by the navigator (stopReachedPrompt), like arrival.
            if (distance == null) return stopReachedPrompt(maneuver.stopNumber)
            val ahead = stopAhead(maneuver.stopNumber)
            return when (language) {
                Language.RU -> "Через ${spokenDistance(distance)} $ahead"
                Language.UZ -> "${spokenDistance(distance)}dan so'ng $ahead"
                Language.EN -> "In ${spokenDistance(distance)}, $ahead"
            }
        }
        if (maneuver.kind == Maneuver.Kind.ARRIVE) {
            if (distance == null) return arrivedPrompt
            return when (language) {
                Language.RU -> "Через ${spokenDistance(distance)} вы прибудете к месту назначения"
                Language.UZ -> "${spokenDistance(distance)}dan so'ng manzilga yetib borasiz"
                Language.EN -> "In ${spokenDistance(distance)}, you will arrive at your destination"
            }
        }

        var text = instruction(maneuver)
        if (distance != null) {
            // Street names keep their capital when an instruction starts with one (Uzbek word order).
            val startsWithStreet = maneuver.street?.let { text.startsWith(it) } ?: false
            val lowered = if (startsWithStreet) text else lowercasingFirst(text)
            text = when (language) {
                Language.RU -> "Через ${spokenDistance(distance)} $lowered"
                Language.UZ -> "${spokenDistance(distance)}dan so'ng $lowered"
                Language.EN -> "In ${spokenDistance(distance)}, $lowered"
            }
        }
        if (then != null) text += thenClause(then)
        return text
    }

    /** ", затем поверните направо": a closely following maneuver chained onto a prompt. */
    private fun thenClause(following: Maneuver): String {
        val next = when (following.kind) {
            Maneuver.Kind.ARRIVE -> lowercasingFirst(arrivalShort)
            Maneuver.Kind.WAYPOINT -> stopAhead(following.stopNumber)
            else -> lowercasingFirst(shortInstruction(following))
        }
        return when (language) {
            Language.RU -> ", затем $next"
            Language.UZ -> ", so'ng $next"
            Language.EN -> ", then $next"
        }
    }

    /** "Вы прибыли к месту назначения". */
    val arrivedPrompt: String
        get() = when (language) {
            Language.RU -> "Вы прибыли к месту назначения"
            Language.UZ -> "Siz manzilga yetib keldingiz"
            Language.EN -> "You have arrived at your destination"
        }

    /**
     * "Вы прибыли в промежуточную точку 2", said when an intermediate stop is reached; the number
     * only when the trip has several stops. A maneuver made right at the stop (the U-turn of a
     * route that leaves it back the way it came) is chained on: "..., затем развернитесь".
     */
    fun stopReachedPrompt(number: Int?, then: Maneuver? = null): String {
        val text = when (language) {
            Language.RU -> if (number != null) "Вы прибыли в промежуточную точку $number" else "Вы прибыли в промежуточную точку"
            Language.UZ -> if (number != null) "Siz $number-oraliq nuqtaga yetib keldingiz" else "Siz oraliq nuqtaga yetib keldingiz"
            Language.EN -> if (number != null) "You have reached stopover $number" else "You have reached your stopover"
        }
        return if (then != null) text + thenClause(then) else text
    }

    /** "вы прибудете в промежуточную точку 2": the tail of a prompt ahead of a stop. */
    private fun stopAhead(number: Int?): String = when (language) {
        Language.RU -> if (number != null) "вы прибудете в промежуточную точку $number" else "вы прибудете в промежуточную точку"
        Language.UZ -> if (number != null) "$number-oraliq nuqtaga yetib borasiz" else "oraliq nuqtaga yetib borasiz"
        Language.EN -> if (number != null) "you will reach stopover $number" else "you will reach your stopover"
    }

    /** "Маршрут перестроен". */
    val reroutedPrompt: String
        get() = when (language) {
            Language.RU -> "Маршрут перестроен"
            Language.UZ -> "Marshrut qayta tuzildi"
            Language.EN -> "Route recalculated"
        }

    /** "Не удалось перестроить маршрут": the same words as the banner's title. */
    val rerouteFailedPrompt: String
        get() = string(Key.REROUTE_FAILED)

    private val arrivalShort: String
        get() = when (language) {
            Language.RU -> "Вы прибудете к месту назначения"
            Language.UZ -> "Manzilga yetib borasiz"
            Language.EN -> "You will arrive at your destination"
        }

    /**
     * A distance as spoken words, rounded for speech: "50 метров", "1,5 километра", "300 metr",
     * "2 kilometers".
     */
    fun spokenDistance(meters: Double): String {
        val m = max(meters, 0.0)
        if (m < 950) {
            val step = if (m < 100) 10.0 else 50.0
            val rounded = max((roundHalfAway(m / step) * step).toInt(), 10)
            return when (language) {
                Language.RU -> "$rounded ${russianPlural(rounded, "метр", "метра", "метров")}"
                Language.UZ -> "$rounded metr"
                Language.EN -> if (rounded == 1) "1 meter" else "$rounded meters"
            }
        }
        val km = m / 1000
        if (km < 10) {
            val tenths = roundHalfAway(km * 10).toInt()
            if (tenths % 10 == 0) return spokenKilometres(tenths / 10)
            val text = "${tenths / 10}$decimalSeparator${tenths % 10}"
            return when (language) {
                Language.RU -> "$text километра"
                Language.UZ -> "$text kilometr"
                Language.EN -> "$text kilometers"
            }
        }
        return spokenKilometres(roundHalfAway(km).toInt())
    }

    private fun spokenKilometres(km: Int): String = when (language) {
        Language.RU -> "$km ${russianPlural(km, "километр", "километра", "километров")}"
        Language.UZ -> "$km kilometr"
        Language.EN -> if (km == 1) "1 kilometer" else "$km kilometers"
    }

    // --- Display formatting ---

    fun displayDistance(meters: Double): String {
        val m = max(meters, 0.0)
        val metreUnit = if (language == Language.RU) "м" else "m"
        val kmUnit = if (language == Language.RU) "км" else "km"
        if (m < 995) {
            val rounded = if (m < 100) (roundHalfAway(m / 5) * 5).toInt() else (roundHalfAway(m / 10) * 10).toInt()
            return "$rounded $metreUnit"
        }
        val km = m / 1000
        if (km < 10) {
            val tenths = roundHalfAway(km * 10).toInt()
            if (tenths % 10 == 0) return "${tenths / 10} $kmUnit"
            return "${tenths / 10}$decimalSeparator${tenths % 10} $kmUnit"
        }
        return "${roundHalfAway(km).toInt()} $kmUnit"
    }

    fun displayDuration(seconds: Double): String {
        val totalMinutes = roundHalfAway(max(seconds, 0.0) / 60).toInt()
        val (minuteUnit, hourUnit) = when (language) {
            Language.RU -> "мин" to "ч"
            Language.UZ -> "daq" to "soat"
            Language.EN -> "min" to "h"
        }
        if (totalMinutes < 1) return "<1 $minuteUnit"
        if (totalMinutes < 60) return "$totalMinutes $minuteUnit"
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return if (minutes == 0) "$hours $hourUnit" else "$hours $hourUnit $minutes $minuteUnit"
    }

    fun displayTime(date: Date): String = when (language) {
        Language.RU, Language.UZ -> SimpleDateFormat("HH:mm", Locale("ru", "RU")).format(date)
        Language.EN -> DateFormat.getTimeInstance(DateFormat.SHORT, Locale.US).format(date)
    }

    // --- Helpers ---

    private val decimalSeparator: String
        get() = if (language == Language.EN) "." else ","

    private fun russianPlural(n: Int, one: String, few: String, many: String): String {
        val mod10 = n % 10
        val mod100 = n % 100
        if (mod10 == 1 && mod100 != 11) return one
        if (mod10 in 2..4 && mod100 !in 12..14) return few
        return many
    }

    private fun lowercasingFirst(text: String): String =
        if (text.isEmpty()) text else text.substring(0, 1).lowercase() + text.substring(1)

    /** Swift `capitalized`: every word's first letter upper-cased, the rest lower-cased. */
    private fun capitalized(text: String): String =
        text.split(" ").joinToString(" ") { word ->
            word.lowercase().replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }

    companion object {

        /**
         * Resolves "ru", "ru-RU", "uz_Latn", "en-GB", ... onto a supported language. Unknown
         * languages fall back to Russian, the SDK default.
         */
        fun resolve(code: String): Language = Language.fromRawValue(code.lowercase().take(2)) ?: Language.RU

        /** Whole km/h for a speed in m/s. Below walking pace GPS speed is noise: it reads 0. */
        fun speedValue(metersPerSecond: Double): Int {
            val kmh = max(metersPerSecond, 0.0) * 3.6
            return if (kmh < 3) 0 else roundHalfAway(kmh).toInt()
        }

        /** The host app's name as its launcher icon (and so its settings page) shows it. */
        fun hostAppName(context: Context): String? = runCatching {
            context.applicationInfo.loadLabel(context.packageManager).toString().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }
}

/**
 * Swift `.rounded()`: schoolbook rounding, half away from zero (not Kotlin's half-even `round`).
 * `Math.round` rounds ties up, which is away from zero for the non-negative half.
 */
internal fun roundHalfAway(x: Double): Double =
    if (x >= 0) Math.round(x).toDouble() else -Math.round(-x).toDouble()
