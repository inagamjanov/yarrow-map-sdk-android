// Parses a place's `working_hours` text into a weekly schedule, so a place card can say
// "Open · Closes at 18:00" and draw a week table instead of echoing the raw string.
//
// The accepted language is a practical subset of OpenStreetMap's `opening_hours`, which is what
// the Yarrow POI data follows, plus the Russian and Uzbek spellings people type:
//
//   "Mo-Fr 09:00-18:00; Sa 10:00-14:00; Su off"      rules; a later rule replaces earlier days
//   "Mo-Fr 08:00-12:00, We 14:00-18:00"              ", " before a day adds to that day instead
//                                                    (hours overlapping the day's replace them)
//   "24/7", "Круглосуточно", "Kecha-kunduz"          always open
//   "09:00-18:00", "Ежедневно 9:00–21:00"            no day selector: every day
//   "9:00-18:00 Пн-Пт", "с 10 до 22 ежедневно"       days after the hours name those hours' days
//   "Mo,We,Fr 10:00-13:00,14:00-19:00"               day lists, several intervals
//   "Fr-Mo 18:00-02:00"                              wrapping day ranges, intervals past midnight
//   "Пн-Пт 9:00-18:00, Сб-Вс - выходной"             Russian days, "выходной" / "закрыто", "Выходной: Вс"
//   "Du-Ju 09:00-18:00; Sh 10:00-15:00; Ya dam olish" Uzbek (Latin and Cyrillic) days
//   "с 9:00 до 18:00", "09:00 dan 18:00 gacha"       Russian / Uzbek "from ... to ..."
//   "9:00-21:00 без выходных", "без перерыва"        fillers: hours that apply every day anyway
//
// Public-holiday (`PH`) rules are skipped: the SDK has no holiday calendar. Anything else (month or
// week selectors, `sunrise`, open ends `18:00+`, comments, lunch breaks "перерыв", "до 22:00"
// without an opening time) makes `parse` return null, and the app shows the raw text. So does
// text that names no hours: only days off ("Выходной: Вс"), a bare "Ежедневно" or "Без выходных",
// or bare days beside other rules. A day no rule mentions is closed, as in OSM; bare days as the
// whole text ("Mo-Su") are open all day, as in OSM.

package uz.yarrow.map_sdk.model

import uz.yarrow.map_sdk.support.SdkLanguage
import uz.yarrow.map_sdk.support.isAsciiDigit
import uz.yarrow.map_sdk.support.swiftTrim
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * A place's opening hours, parsed from its `working_hours` text with [OpeningHours.parse].
 *
 * Days are numbered like `java.util.Calendar` weekdays (1 = Sunday ... 7 = Saturday) and listed
 * Monday first; times are minutes after midnight. Moments are read in a [ZoneId], by default the
 * device's; pass the place's zone (`ZoneId.of("Asia/Tashkent")`) to get its local hours.
 */
class OpeningHours private constructor(
    /** The text the hours were parsed from, trimmed. */
    val raw: String,
    /** Intervals per day, Monday first (index 0 = Monday ... 6 = Sunday), sorted and merged. */
    private val week: List<List<Interval>>,
) {

    /**
     * One opening interval, in minutes after midnight of its day. `end > start`; an interval
     * running past midnight ("22:00-02:00") ends after 1440 (1560), and `24:00` is 1440.
     */
    data class Interval(val start: Int, val end: Int) {
        /** "09:00–18:00", "22:00–02:00", "00:00–24:00". */
        val formatted: String
            get() = "${clock(start)}–${clock(if (end > 1440) end - 1440 else end)}"
    }

    /** One row of a weekly table: consecutive days that share their hours. */
    data class Line(
        /** The days, as `Calendar` weekdays (1 = Sunday ... 7 = Saturday), Monday first. */
        val weekdays: List<Int>,
        /** "Пн–Пт", "Сб", or "Ежедневно" when the row covers the whole week. */
        val days: String,
        /** "09:00–18:00", "09:00–13:00, 14:00–18:00", "Выходной" or "Круглосуточно". */
        val hours: String,
        /** Whether the days are closed. */
        val isClosed: Boolean,
    )

    /** One day of [schedule]: a `Calendar` weekday and its opening ranges in minutes after midnight. */
    data class ScheduleDay(val weekday: Int, val ranges: List<IntRange>)

    /** The status as display text: [title] "Открыто" / "Закрыто" / "Круглосуточно", [detail] the next change. */
    data class StatusDescription(val title: String, val detail: String?)

    /** Open now or not, with the next change. */
    sealed class Status {
        /** Open; [closesAt] is `null` when it doesn't close within a week (24/7). */
        data class Open(val closesAt: Instant?) : Status()

        /** Closed; [opensAt] is `null` when it doesn't open within a week. */
        data class Closed(val opensAt: Instant?) : Status()

        val isOpen: Boolean
            get() = this is Open
    }

    /** Whether the place never closes. */
    val is24x7: Boolean
        get() = (0 until 7).all { day ->
            // Covered from 00:00 to 24:00, counting what the previous day runs past midnight.
            val carried = week[(day + 6) % 7].mapNotNull { if (it.end > 1440) Interval(0, it.end - 1440) else null }
            merged(week[day] + carried).any { it.start <= 0 && it.end >= 1440 }
        }

    /**
     * The weekly schedule, Monday first: each day as a `Calendar` weekday (1 = Sunday ...
     * 7 = Saturday) with its opening ranges in minutes after midnight (`540..1080` for
     * 09:00–18:00). A range past midnight ends above 1440; a closed day has no ranges. The
     * range's upper bound is the closing minute: the place is closed from that minute on.
     */
    val schedule: List<ScheduleDay>
        get() = (0 until 7).map { day -> ScheduleDay(calendarWeekday(day), week[day].map { it.start..it.end }) }

    /** The intervals of one day, given as a `Calendar` weekday (1 = Sunday ... 7 = Saturday). */
    fun intervals(weekday: Int): List<Interval> = week[mondayIndex(weekday)]

    // --- Queries ---

    /**
     * Whether the place is open at [at], in [zone]. Never `null` for hours that parsed; nullable
     * for callers holding hours that may be absent.
     */
    fun isOpen(at: Instant, zone: ZoneId = ZoneId.systemDefault()): Boolean? {
        val (day, minute) = position(at, zone)
        if (week[day].any { it.start <= minute && minute < it.end }) return true
        // Yesterday's intervals that run past midnight.
        return week[(day + 6) % 7].any { it.end > 1440 && minute + 1440 < it.end }
    }

    /**
     * When the place next opens or closes after [after], for "Закроется в 18:00" /
     * "Откроется в 09:00". `null` when nothing changes within a week (24/7, or never open).
     */
    fun nextChange(after: Instant, zone: ZoneId = ZoneId.systemDefault()): Instant? {
        val (day, minute) = position(after, zone)
        // Every interval from yesterday to a week ahead, in minutes after today's midnight.
        val spans = mutableListOf<Interval>()
        for (offset in -1..7) {
            val weekday = ((day + offset) % 7 + 7) % 7
            for (interval in week[weekday]) {
                spans.add(Interval(offset * 1440 + interval.start, offset * 1440 + interval.end))
            }
        }
        val timeline = merged(spans)
        val horizon = 7 * 1440
        val current = timeline.firstOrNull { it.start <= minute && minute < it.end }
        val change = if (current != null) {
            current.end.takeIf { it <= minute + horizon }
        } else {
            timeline.firstOrNull { it.start > minute && it.start <= minute + horizon }?.start
        } ?: return null
        val midnight = after.atZone(zone).toLocalDate().atStartOfDay(zone)
        val dayOffset = Math.floorDiv(change, 1440)
        return midnight.plusDays(dayOffset.toLong()).plusMinutes((change - dayOffset * 1440).toLong()).toInstant()
    }

    /** Open or closed at [at], with the next change. */
    fun status(at: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): Status {
        val next = nextChange(at, zone)
        return if (isOpen(at, zone) == true) Status.Open(closesAt = next) else Status.Closed(opensAt = next)
    }

    /**
     * The status as display text in the SDK language (`YarrowMaps.language`) unless [language] is
     * given ("ru" / "uz" / "en"): title "Открыто" / "Закрыто" / "Круглосуточно", and detail
     * "Закроется в 18:00", "Откроется завтра в 09:00", "Откроется в пн в 10:00" (`null` for 24/7
     * or no change within a week).
     */
    fun statusDescription(
        at: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        language: String? = null,
    ): StatusDescription {
        val text = HoursText(language)
        return when (val status = status(at, zone)) {
            is Status.Open -> {
                val closesAt = status.closesAt
                    ?: return StatusDescription(text.title(if (is24x7) HoursText.Title.OPEN_24 else HoursText.Title.OPEN), null)
                val day = dayLabel(closesAt, at, zone, text, allowTomorrow = false)
                StatusDescription(text.title(HoursText.Title.OPEN), text.closes(clock(closesAt, zone), day))
            }
            is Status.Closed -> {
                val opensAt = status.opensAt ?: return StatusDescription(text.title(HoursText.Title.CLOSED), null)
                val day = dayLabel(opensAt, at, zone, text, allowTomorrow = true)
                StatusDescription(text.title(HoursText.Title.CLOSED), text.opens(clock(opensAt, zone), day))
            }
        }
    }

    /**
     * The week as table rows, Monday first, consecutive days with the same hours merged:
     * "Пн–Пт  09:00–18:00", "Сб  10:00–14:00", "Вс  Выходной", or one "Ежедневно" row. In the SDK
     * language unless [language] is given.
     */
    fun weekLines(language: String? = null): List<Line> {
        val text = HoursText(language)
        val groups = mutableListOf<IntArray>()   // [first, last]
        for (day in 0 until 7) {
            val last = groups.lastOrNull()
            if (last != null && week[last[1]] == week[day]) last[1] = day else groups.add(intArrayOf(day, day))
        }
        return groups.map { (first, last) ->
            val intervals = week[first]
            val days = when {
                first == 0 && last == 6 -> text.everyDay
                first == last -> text.weekdayShort(first)
                else -> text.weekdayShort(first) + "–" + text.weekdayShort(last)
            }
            val hours = when {
                intervals.isEmpty() -> text.dayOff
                intervals.size == 1 && intervals[0].start == 0 && intervals[0].end >= 1440 -> text.title(HoursText.Title.OPEN_24)
                else -> intervals.joinToString(", ") { it.formatted }
            }
            Line(weekdays = (first..last).map { calendarWeekday(it) }, days = days, hours = hours, isClosed = intervals.isEmpty())
        }
    }

    override fun equals(other: Any?): Boolean = other is OpeningHours && raw == other.raw && week == other.week

    override fun hashCode(): Int = 31 * raw.hashCode() + week.hashCode()

    override fun toString(): String = "OpeningHours(raw=$raw)"

    companion object {
        /** Parses [raw]; `null` when the text is empty or not in a format the SDK understands. */
        fun parse(raw: String): OpeningHours? {
            val trimmed = raw.swiftTrim()
            if (trimmed.isEmpty()) return null
            val week = OpeningHoursParser.parse(trimmed) ?: return null
            return OpeningHours(trimmed, week.map { merged(it) })
        }

        /** Monday-first day index and minute of the day of [at] in [zone]. */
        private fun position(at: Instant, zone: ZoneId): Pair<Int, Int> {
            val local = at.atZone(zone)
            return (local.dayOfWeek.value - 1) to (local.hour * 60 + local.minute)
        }

        /** `Calendar` weekday (1 = Sunday) to Monday-first index (0 = Monday). */
        internal fun mondayIndex(calendarWeekday: Int): Int = ((calendarWeekday + 5) % 7 + 7) % 7

        /** Monday-first index (0 = Monday) to `Calendar` weekday (1 = Sunday). */
        internal fun calendarWeekday(mondayIndex: Int): Int = (mondayIndex + 1) % 7 + 1

        /** Sorts intervals and joins overlapping or touching ones. */
        internal fun merged(intervals: List<Interval>): List<Interval> {
            val result = mutableListOf<Interval>()
            for (interval in intervals.sortedWith(compareBy({ it.start }, { it.end }))) {
                val last = result.lastOrNull()
                if (last != null && interval.start <= last.end) {
                    result[result.size - 1] = Interval(last.start, maxOf(last.end, interval.end))
                } else {
                    result.add(interval)
                }
            }
            return result
        }

        /** "09:05" from minutes after midnight. */
        internal fun clock(minutes: Int): String =
            (minutes / 60).toString().padStart(2, '0') + ":" + (minutes % 60).toString().padStart(2, '0')

        private fun clock(moment: Instant, zone: ZoneId): String {
            val local = moment.atZone(zone)
            return clock(local.hour * 60 + local.minute)
        }

        /**
         * How to name the day of a change: today (also for a closing up to 24 h ahead, since
         * "closes at 02:00" reads right past midnight), tomorrow, or the weekday.
         */
        private fun dayLabel(target: Instant, now: Instant, zone: ZoneId, text: HoursText, allowTomorrow: Boolean): HoursText.Day {
            val targetDate = target.atZone(zone).toLocalDate()
            val nowLocal = now.atZone(zone)
            if (targetDate == nowLocal.toLocalDate()) return HoursText.Day.Today
            if (!allowTomorrow && target.toEpochMilli() - now.toEpochMilli() < 24 * 3600 * 1000L) return HoursText.Day.Today
            if (allowTomorrow && targetDate == nowLocal.plusDays(1).toLocalDate()) return HoursText.Day.Tomorrow
            val weekday = target.atZone(zone).dayOfWeek.value - 1
            return HoursText.Day.Weekday(text.weekdayShort(weekday).lowercase())
        }
    }
}

// --- Strings ---

/**
 * The opening-hours strings in Russian, Uzbek (Latin) and English. iOS keeps them in its
 * navigation localizer; the language follows `YarrowMaps.language` unless one is given.
 */
internal class HoursText(language: String?) {

    private val language = SdkLanguage.resolve(language)

    enum class Title { OPEN, CLOSED, OPEN_24 }

    /** Which day a change of opening state falls on, relative to now. */
    sealed class Day {
        object Today : Day()
        object Tomorrow : Day()

        /** Another day, named by its lowercased short weekday ("пн", "du", "mon"). */
        data class Weekday(val name: String) : Day()
    }

    fun title(title: Title): String = when (language) {
        SdkLanguage.RU -> when (title) { Title.OPEN -> "Открыто"; Title.CLOSED -> "Закрыто"; Title.OPEN_24 -> "Круглосуточно" }
        SdkLanguage.UZ -> when (title) { Title.OPEN -> "Ochiq"; Title.CLOSED -> "Yopiq"; Title.OPEN_24 -> "Kecha-kunduz" }
        SdkLanguage.EN -> when (title) { Title.OPEN -> "Open"; Title.CLOSED -> "Closed"; Title.OPEN_24 -> "Open 24 hours" }
    }

    /** A closed day in a week table. */
    val dayOff: String
        get() = when (language) { SdkLanguage.RU -> "Выходной"; SdkLanguage.UZ -> "Dam olish kuni"; SdkLanguage.EN -> "Closed" }

    /** A week-table row covering all seven days. */
    val everyDay: String
        get() = when (language) { SdkLanguage.RU -> "Ежедневно"; SdkLanguage.UZ -> "Har kuni"; SdkLanguage.EN -> "Every day" }

    /** Short weekday name, Monday = 0: "Пн", "Du", "Mon". */
    fun weekdayShort(mondayIndex: Int): String {
        val names = when (language) {
            SdkLanguage.RU -> listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
            SdkLanguage.UZ -> listOf("Du", "Se", "Ch", "Pa", "Ju", "Sh", "Ya")
            SdkLanguage.EN -> listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        }
        return names[((mondayIndex % 7) + 7) % 7]
    }

    /** "Закроется в 18:00", "18:00 da yopiladi", "Closes at 18:00"; with another day "Закроется в пн в 00:00". */
    fun closes(time: String, day: Day): String = when (language) {
        SdkLanguage.RU -> if (day is Day.Weekday) "Закроется в ${day.name} в $time" else "Закроется в $time"
        SdkLanguage.UZ -> if (day is Day.Weekday) "${day.name.capitalized()} $time da yopiladi" else "$time da yopiladi"
        SdkLanguage.EN -> if (day is Day.Weekday) "Closes ${day.name.capitalized()} at $time" else "Closes at $time"
    }

    /** "Откроется в 09:00", "Откроется завтра в 09:00", "Откроется в пн в 09:00". */
    fun opens(time: String, day: Day): String = when (language) {
        SdkLanguage.RU -> when (day) {
            Day.Today -> "Откроется в $time"
            Day.Tomorrow -> "Откроется завтра в $time"
            is Day.Weekday -> "Откроется в ${day.name} в $time"
        }
        SdkLanguage.UZ -> when (day) {
            Day.Today -> "$time da ochiladi"
            Day.Tomorrow -> "Ertaga $time da ochiladi"
            is Day.Weekday -> "${day.name.capitalized()} $time da ochiladi"
        }
        SdkLanguage.EN -> when (day) {
            Day.Today -> "Opens at $time"
            Day.Tomorrow -> "Opens tomorrow at $time"
            is Day.Weekday -> "Opens ${day.name.capitalized()} at $time"
        }
    }

    /** Swift `capitalized` for one lowercase word: "du" becomes "Du". */
    private fun String.capitalized(): String = replaceFirstChar { it.titlecase(Locale.ROOT) }
}

// --- Parser ---

/** Tokenises and interprets an opening-hours string (see the file header for the grammar). */
private object OpeningHoursParser {

    sealed class Token {
        /** A Monday-first day index. */
        data class Day(val index: Int) : Token()

        /** "daily", "ежедневно", "har kuni". */
        object EveryDay : Token()

        /** "24/7", "круглосуточно". */
        object Always : Token()

        /** "PH". */
        object Holiday : Token()

        /** Minutes after midnight. */
        data class Time(val minutes: Int) : Token()

        /** "-", "–", "до", "to", "dan". */
        object Dash : Token()
        object Comma : Token()

        /** ";", "|", a new line. */
        object Separator : Token()

        /** "off", "closed", "выходной", "dam olish". */
        object Closed : Token()
    }

    fun parse(text: String): List<List<OpeningHours.Interval>>? {
        val tokens = tokenize(text) ?: return null
        return interpret(tokens)
    }

    // --- Words ---

    /** Day names: whole names and the abbreviations in use, Monday = 0. */
    private val dayWords: Map<String, Int> = run {
        val names = listOf(
            listOf("mo", "mon", "monday", "пн", "пон", "понедельник", "du", "dush", "dushanba", "ду", "душанба"),
            listOf("tu", "tue", "tues", "tuesday", "вт", "вто", "вторник", "se", "sesh", "seshanba", "се", "сешанба"),
            listOf("we", "wed", "wednesday", "ср", "сре", "среда", "ch", "chor", "chorshanba", "чо", "чоршанба"),
            listOf("th", "thu", "thur", "thurs", "thursday", "чт", "чет", "четверг", "pa", "pay", "payshanba", "па", "пайшанба"),
            listOf("fr", "fri", "friday", "пт", "пят", "пятница", "ju", "jum", "juma", "жу", "жума"),
            listOf("sa", "sat", "saturday", "сб", "суб", "суббота", "sh", "shan", "shanba", "ша", "шанба"),
            listOf("su", "sun", "sunday", "вс", "вос", "воскр", "воскресенье", "ya", "yak", "yakshanba", "як", "якшанба"),
        )
        val words = HashMap<String, Int>()
        names.forEachIndexed { index, list -> list.forEach { words[it] = index } }
        words
    }

    /** Longer (declined) Russian day names by stem: "с понедельника по пятницу". */
    private val dayStems = listOf(
        "понедельн" to 0, "вторник" to 1, "сред" to 2, "четверг" to 3, "пятниц" to 4, "суббот" to 5, "воскресен" to 6,
    )

    private val alwaysWords = setOf(
        "круглосуточно", "круглосуточный", "всегда", "kecha-kunduz", "kechayu-kunduz", "nonstop", "non-stop",
    )

    /**
     * "ежедневно", "har kuni" (every day; "kuni" is a filler). A day selector like any other: it
     * names the days of the hours before or after it.
     */
    private val everyDayWords = setOf("daily", "everyday", "every", "ежедневно", "har", "ҳар")

    private val closedWords = setOf(
        "off", "closed", "выходной", "выходные", "закрыто", "yopiq", "dam", "olish", "ёпиқ", "дам", "олиш",
    )

    private val dashWords = setOf("до", "to", "till", "until", "dan", "по")

    /**
     * Filler words dropped without meaning: "open" (an OSM modifier), "с" (from), "soat" (hour),
     * "gacha" (until, after the time), "kuni" (day), "davomida" (during). "без выходных / перерыва
     * / обеда" (no days off / no lunch break), "hafta davomida" (all week) and "tanaffussiz" (no
     * break) are fillers too, not day selectors: they add nothing to hours that apply every day
     * anyway, and alone they name no hours ("Без выходных" by itself must not read as 24/7).
     */
    private val fillerWords = setOf(
        "open", "с", "from", "soat", "gacha", "hours", "hrs", "ч", "часов", "and", "и", "va", "в", "at", "day",
        "days", "kuni", "куни", "davomida", "давомида", "соат", "без", "выходных", "перерыва", "перерывов", "обеда",
        "hafta", "ҳафта", "tanaffussiz", "танаффуссиз",
    )

    /** Words that make a lone "24" mean "around the clock": "24 soat", "24 часа", "24 hours". */
    private val hourWords = setOf("soat", "соат", "saat", "часа", "час", "ч", "hours", "hour", "h")

    /** Swift `Character.isLetter`: the Unicode Alphabetic property. */
    private fun isLetter(c: Char): Boolean = Character.isAlphabetic(c.code)

    // --- Tokenizer ---

    private fun tokenize(raw: String): List<Token>? {
        // NFC first: Swift compares words by canonical equivalence (a decomposed "й" still matches).
        var text = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFC)
        for (dash in listOf("–", "—", "−", "‒", "―")) text = text.replace(dash, "-")
        text = text.replace("ʻ", "'").replace("’", "'")
        val chars = text.toCharArray()
        val tokens = mutableListOf<Token>()
        var i = 0

        fun peekWord(start: Int): Pair<String, Int> {
            var end = start
            while (end < chars.size && (isLetter(chars[end]) || chars[end] == '\'')) end++
            return String(chars, start, end - start) to end
        }

        while (i < chars.size) {
            val c = chars[i]
            if (c == ' ' || c == '\t') { i++; continue }
            if (c == ';' || c == '|' || c == '\n' || c == '\r') { tokens.add(Token.Separator); i++; continue }
            if (c == ',') { tokens.add(Token.Comma); i++; continue }
            if (c == ':') { i++; continue }          // "Mo-Fr: 09:00-18:00"
            if (c == '-') { tokens.add(Token.Dash); i++; continue }

            if (c.isAsciiDigit) {
                // "24/7" and "24/24"
                if (text.startsWith("24/7", i)) { tokens.add(Token.Always); i += 4; continue }
                if (text.startsWith("24/24", i)) { tokens.add(Token.Always); i += 5; continue }
                var end = i
                while (end < chars.size && chars[end].isAsciiDigit) end++
                if (end - i > 2) return null
                val hours = String(chars, i, end - i).toInt()
                var minutes = 0
                if (end < chars.size && (chars[end] == ':' || chars[end] == '.')) {
                    val minuteEnd = end + 3
                    if (minuteEnd <= chars.size && chars[end + 1].isAsciiDigit && chars[end + 2].isAsciiDigit) {
                        minutes = String(chars, end + 1, 2).toInt()
                        end = minuteEnd
                    } else if (chars[end] == ':') {
                        return null   // "9:5", "9:"
                    }
                }
                // "24h", "24 soat", "24 часа": around the clock.
                if (hours == 24 && minutes == 0) {
                    var wordStart = end
                    while (wordStart < chars.size && chars[wordStart] == ' ') wordStart++
                    val (word, wordEnd) = peekWord(wordStart)
                    if (word in hourWords) { tokens.add(Token.Always); i = wordEnd; continue }
                }
                if (end < chars.size && isLetter(chars[end])) return null   // "18:00+" / "2nd"
                if (hours > 24 || minutes >= 60 || (hours == 24 && minutes != 0)) return null
                tokens.add(Token.Time(hours * 60 + minutes))
                i = end
                continue
            }

            if (isLetter(c)) {
                var (word, end) = peekWord(i)
                // Hyphenated words ("kecha-kunduz", "non-stop") before a hyphen is read as a range.
                if (end < chars.size && chars[end] == '-') {
                    val (next, nextEnd) = peekWord(end + 1)
                    val joined = "$word-$next"
                    if (next.isNotEmpty() && (joined in alwaysWords || joined in closedWords)) {
                        word = joined
                        end = nextEnd
                    }
                }
                word = word.trim('\'')
                i = end
                val day = dayWords[word] ?: dayStems.firstOrNull { word.startsWith(it.first) }?.second
                if (day != null) { tokens.add(Token.Day(day)); continue }
                when {
                    word in alwaysWords -> tokens.add(Token.Always)
                    word in everyDayWords -> tokens.add(Token.EveryDay)
                    word in closedWords -> tokens.add(Token.Closed)
                    word in dashWords -> tokens.add(Token.Dash)
                    word == "ph" -> tokens.add(Token.Holiday)
                    word in fillerWords -> Unit
                    else -> return null   // months, "sunrise", "перерыв", comments ...
                }
                continue
            }
            if (c == '"') return null   // OSM comments
            if (c == '+') return null    // open end
            i++                          // other punctuation ("(", ")") carries no meaning here
        }
        return tokens
    }

    // --- Interpreter ---

    private class Rule {
        val days = LinkedHashSet<Int>()
        var allDays = false
        var holidayOnly = false
        val intervals = mutableListOf<OpeningHours.Interval>()
        var closed = false
        var additive = false

        /**
         * The days were named after the hours ("9:00-18:00 Пн-Пт", "Выходной: Вс"). Further days
         * without hours of their own join them ("9:00-18:00 Пн, Ср, Пт"), and the next hours start
         * a new rule instead of adding to this one.
         */
        var trailingSelector = false

        val hasSelector: Boolean get() = days.isNotEmpty() || allDays || holidayOnly
        val hasTimes: Boolean get() = intervals.isNotEmpty() || closed
        val isEmpty: Boolean get() = !hasSelector && !hasTimes
    }

    private fun interpret(tokens: List<Token>): List<List<OpeningHours.Interval>>? {
        val rules = mutableListOf<Rule>()
        var rule = Rule()
        var pendingComma = false
        var i = 0

        fun finish(additiveNext: Boolean) {
            if (!rule.isEmpty) rules.add(rule)
            rule = Rule().also { it.additive = additiveNext }
        }

        fun isSelector(j: Int): Boolean =
            j in tokens.indices && (tokens[j] is Token.Day || tokens[j] == Token.EveryDay || tokens[j] == Token.Holiday)

        fun isTime(j: Int): Boolean = j < tokens.size && tokens[j] is Token.Time

        /** The index after the selector at [j]: "Пн-Пт" is three tokens. */
        fun selectorEnd(j: Int): Int =
            if (tokens[j] is Token.Day && j + 2 < tokens.size && tokens[j + 1] == Token.Dash && tokens[j + 2] is Token.Day) j + 3
            else j + 1

        /** Whether hours start at [j]: a time range, "closed" or "always". */
        fun isHours(j: Int): Boolean {
            if (j >= tokens.size) return false
            return when (tokens[j]) {
                Token.Closed, Token.Always -> true
                is Token.Time -> j + 1 < tokens.size && tokens[j + 1] == Token.Dash && isTime(j + 2)
                else -> false
            }
        }

        /** Whether hours follow days ending before [j], also past a dash ("Сб-Вс - выходной"). */
        fun hoursFollow(j: Int): Boolean = isHours(j) || (j < tokens.size && tokens[j] == Token.Dash && isHours(j + 1))

        while (i < tokens.size) {
            when (val token = tokens[i]) {
                Token.Separator -> {
                    finish(additiveNext = false)
                    pendingComma = false
                    i++
                }

                Token.Comma -> {
                    pendingComma = true
                    i++
                }

                is Token.Day, Token.EveryDay, Token.Holiday -> {
                    val end = selectorEnd(i)
                    if (rule.hasTimes) {
                        // Days after hours name THOSE hours' days ("9:00-18:00 Пн-Пт", "с 10 до 22
                        // ежедневно", "Выходной: Вс") unless hours of their own follow ("..., Сб
                        // 10:00-15:00") or the rule already named its days before its hours: then
                        // they start the next rule, which after ", " adds to earlier rules.
                        if (!hoursFollow(end) && (!rule.hasSelector || rule.trailingSelector)) {
                            rule.trailingSelector = true
                        } else {
                            finish(additiveNext = pendingComma)
                        }
                    }
                    pendingComma = false
                    when (token) {
                        is Token.Day -> {
                            rule.days.add(token.index)
                            if (end == i + 3) {
                                val last = (tokens[i + 2] as Token.Day).index
                                var day = token.index
                                while (day != last) {
                                    day = (day + 1) % 7
                                    rule.days.add(day)
                                }
                            }
                        }
                        Token.EveryDay -> rule.allDays = true
                        else -> if (!rule.hasSelector) rule.holidayOnly = true
                    }
                    i = end
                }

                Token.Always -> {
                    if (rule.hasTimes) finish(additiveNext = pendingComma)
                    pendingComma = false
                    rule.intervals.add(OpeningHours.Interval(0, 1440))
                    i++
                }

                Token.Closed -> {
                    // After hours, "closed" starts the next rule: "Пн-Сб 9:00-18:00, выходной: Вс".
                    // Repeated ("dam olish") it stays one.
                    if (rule.intervals.isNotEmpty()) finish(additiveNext = pendingComma)
                    pendingComma = false
                    rule.closed = true
                    i++
                }

                is Token.Time -> {
                    // A time range: start "-" end.
                    val rawEnd = (tokens.getOrNull(i + 2) as? Token.Time)?.minutes
                    if (rawEnd == null || tokens[i + 1] != Token.Dash) return null
                    // Hours after days named behind their own hours, or after "closed", are the
                    // next rule's: "9:00-18:00 Пн-Пт, 10:00-15:00 Сб".
                    if (rule.trailingSelector || rule.closed) finish(additiveNext = false)
                    pendingComma = false
                    var end = rawEnd
                    if (end <= token.minutes) end += 1440   // past midnight; "00:00-00:00" is all day
                    rule.intervals.add(OpeningHours.Interval(token.minutes, end))
                    i += 3
                }

                Token.Dash -> {
                    // A dash between days and their hours reads as ":" ("Сб-Вс - выходной",
                    // "Пн-Пт - 9:00-18:00", "Выходной - Вс"). Anywhere else it is a closing time
                    // without an opening time ("до 22:00").
                    val next = tokens.getOrNull(i + 1)
                    val previous = tokens.getOrNull(i - 1)
                    val beforeClosed = next == Token.Closed || next == Token.Always
                    val daysThenHours = isSelector(i - 1) && isHours(i + 1)
                    val closedThenDays = (previous == Token.Closed || previous == Token.Always) && isSelector(i + 1)
                    if (!(beforeClosed || daysThenHours || closedThenDays)) return null
                    i++
                }
            }
        }
        finish(additiveNext = false)

        // Apply the rules in order. A rule replaces its days' hours, or adds to them after ", ".
        val week = MutableList(7) { emptyList<OpeningHours.Interval>() }
        var said = false
        var closesWholeWeek = false
        for (r in rules) {
            if (r.holidayOnly && r.days.isEmpty() && !r.allDays) continue
            val days = if (r.allDays || r.days.isEmpty()) (0 until 7).toList() else r.days.sorted()
            val intervals: List<OpeningHours.Interval> = when {
                r.closed -> {
                    // "Closed" without days closes the whole week only as the whole text ("off",
                    // "Закрыто"); after hours ("9:00-18:00, выходной") it is missing its day.
                    if (!(r.hasSelector || rules.size == 1)) return null
                    closesWholeWeek = closesWholeWeek || days.size == 7
                    emptyList()
                }
                r.intervals.isEmpty() -> {
                    // Days without hours are open all day in OSM ("Mo-Su", "Mo-Fr"), but only as
                    // the whole text. Beside other rules a bare day is a fragment of text the
                    // parser didn't follow, and an every-day word alone ("Ежедневно") names no hours.
                    if (!(rules.size == 1 && r.days.isNotEmpty())) return null
                    listOf(OpeningHours.Interval(0, 1440))
                }
                else -> r.intervals.toList()
            }
            for (day in days) {
                // ", " adds to a day ("Mo-Fr 08:00-12:00, We 14:00-18:00") unless the new hours
                // overlap the day's: then they correct them, as in "Ежедневно 10:00-22:00, Вс
                // 10:00-18:00" (a shorter Sunday, not 10:00-22:00).
                val overlaps = week[day].any { old -> intervals.any { it.start < old.end && old.start < it.end } }
                week[day] = if (r.additive && !r.closed && !overlaps) week[day] + intervals else intervals
            }
            said = true
        }
        // Closed days alone ("Выходной: Вс", "Su off") don't say when the place IS open; "off" or
        // "закрыто" for the whole week does.
        if (!said || !(closesWholeWeek || week.any { it.isNotEmpty() })) return null
        return week
    }
}
