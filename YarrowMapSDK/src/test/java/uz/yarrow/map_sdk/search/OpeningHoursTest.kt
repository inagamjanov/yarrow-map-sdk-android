// OpeningHours: parsing the working-hours strings places carry (OSM `opening_hours` subset,
// Russian and Uzbek spellings), open / closed at a moment, the next change, and the week table.
// Moments are built in Asia/Tashkent (UTC+5, no daylight saving), where the places are.
// Port of the iOS OpeningHoursTests.

package uz.yarrow.map_sdk.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.model.OpeningHours
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class OpeningHoursTest {

    private val tashkent = ZoneId.of("Asia/Tashkent")

    @Before
    fun configure() {
        YarrowMaps.configure(accessToken = "test", language = "ru")
    }

    /** 2026-09-21 is a Monday; [day] 0 = Monday ... 6 = Sunday of that week. */
    private fun at(day: Int, hour: Int, minute: Int = 0): Instant =
        LocalDateTime.of(2026, 9, 21 + day, hour, minute).atZone(tashkent).toInstant()

    private fun hours(raw: String): OpeningHours = OpeningHours.parse(raw) ?: throw AssertionError("\"$raw\" did not parse")

    /** The Monday-first schedule as "HH:MM-HH:MM" strings per day, for compact assertions. */
    private fun table(hours: OpeningHours): List<String> = hours.schedule.map { day ->
        day.ranges.joinToString(",") { OpeningHours.Interval(it.first, it.last).formatted }
    }

    private fun repeated(value: String, count: Int): List<String> = List(count) { value }

    // --- Parsing ---

    @Test
    fun weekdaysSaturdayAndSundayOff() {
        val h = hours("Mo-Fr 09:00-18:00; Sa 10:00-14:00; Su off")
        assertEquals(repeated("09:00–18:00", 5) + listOf("10:00–14:00", ""), table(h))
        assertEquals("Calendar weekdays, Monday first", listOf(2, 3, 4, 5, 6, 7, 1), h.schedule.map { it.weekday })
        assertEquals(listOf(540..1080), h.schedule[0].ranges)
        assertFalse(h.is24x7)
        assertEquals("Mo-Fr 09:00-18:00; Sa 10:00-14:00; Su off", h.raw)
    }

    @Test
    fun alwaysOpenSpellings() {
        for (raw in listOf("24/7", "Mo-Su 00:00-24:00", "00:00-24:00", "Круглосуточно", "круглосуточно", "Kecha-kunduz",
            "24 soat", "24 часа", "24h", "Ежедневно, круглосуточно", "00:00-00:00", "Mo-Su")) {
            val h = hours(raw)
            assertTrue(raw, h.is24x7)
            assertEquals(raw, true, h.isOpen(at(2, 3, 17), tashkent))
            assertNull(raw, h.nextChange(at(2, 3, 17), tashkent))
        }
    }

    @Test
    fun noDaySelectorMeansEveryDay() {
        assertEquals(repeated("09:00–18:00", 7), table(hours("09:00-18:00")))
        assertEquals("bare hours", repeated("09:00–18:00", 7), table(hours("9-18")))
        assertEquals(repeated("09:00–21:00", 7), table(hours("Ежедневно 9:00–21:00")))
        assertEquals(repeated("08:00–20:00", 7), table(hours("har kuni 08:00-20:00")))
        assertEquals("dotted times", repeated("09:00–18:00", 7), table(hours("9.00-18.00")))
    }

    @Test
    fun dayListsAndSeveralIntervals() {
        val h = hours("Mo,We,Fr 10:00-13:00,14:00-19:00")
        assertEquals(
            listOf("10:00–13:00,14:00–19:00", "", "10:00–13:00,14:00–19:00", "", "10:00–13:00,14:00–19:00", "", ""),
            table(h),
        )
        assertEquals("lunch break", false, h.isOpen(at(0, 13, 30), tashkent))
        assertEquals(true, h.isOpen(at(0, 14), tashkent))
        assertEquals("Tuesday is not listed", false, h.isOpen(at(1, 11), tashkent))
    }

    @Test
    fun laterRulesReplaceAndCommaRulesAdd() {
        assertEquals("10:00–16:00", table(hours("Mo-Su 09:00-21:00; Su 10:00-16:00")).last())
        assertEquals("08:00–12:00,14:00–18:00", table(hours("Mo-Fr 08:00-12:00, We 14:00-18:00"))[2])
        assertEquals("off always closes", "", table(hours("Mo-Su 09:00-18:00, Su off")).last())
        assertEquals("no separator needed", "10:00–15:00", table(hours("Mo-Fr 09:00-18:00 Sa 10:00-15:00"))[5])
    }

    @Test
    fun russianSpellings() {
        val h = hours("Пн-Пт 9:00-18:00, Сб-Вс выходной")
        assertEquals(repeated("09:00–18:00", 5) + listOf("", ""), table(h))
        assertEquals("09:00–13:00", table(hours("пн.-пт.: 08:00–17:00; сб: 09:00–13:00"))[5])
        assertEquals(repeated("09:00–18:00", 5) + listOf("", ""), table(hours("с понедельника по пятницу с 9:00 до 18:00")))
        assertEquals(repeated("10:00–22:00", 7), table(hours("Ежедневно с 10 до 22")))
        assertEquals("", table(hours("Пн-Сб 9:00-20:00; Вс закрыто")).last())
        // A dash between the days and "выходной" reads as ":".
        assertEquals(repeated("09:00–18:00", 5) + listOf("", ""), table(hours("Пн-Пт 9:00-18:00, Сб-Вс - выходной")))
        assertEquals(repeated("09:00–20:00", 6) + listOf(""), table(hours("Пн-Сб 9:00-20:00, Вс - выходной")))
        assertEquals("", table(hours("Пн-Сб 9-18, Выходной - Вс")).last())
        assertEquals(repeated("09:00–18:00", 5) + listOf("", ""), table(hours("Пн-Пт - 9:00-18:00")))
        // "Выходной: ..." names the days off after the word.
        assertEquals(repeated("09:00–18:00", 6) + listOf(""), table(hours("Пн-Сб 9:00-18:00, Выходной: Вс")))
        assertEquals(repeated("09:00–18:00", 5) + listOf("", ""), table(hours("Пн-Пт 9:00-18:00, выходной: Сб, Вс")))
        assertEquals(repeated("09:00–21:00", 7), table(hours("Ежедневно с 9:00 до 21:00 без перерыва")))
    }

    /** Days written after their hours name THOSE hours' days, not a new rule without hours, which would read as open all day. */
    @Test
    fun daysAfterTheHours() {
        for (raw in listOf("09:00-21:00 без выходных", "с 10:00 до 22:00 ежедневно", "09:00-18:00 har kuni",
            "10:00-22:00, ежедневно", "Hafta davomida 09:00-18:00")) {
            val h = hours(raw)
            assertFalse(raw, h.is24x7)
            assertEquals("$raw: closed at 03:00", false, h.isOpen(at(2, 3), tashkent))
            assertEquals("$raw: the same hours every day", 1, table(h).toSet().size)
        }
        assertEquals("10:00–22:00", table(hours("с 10:00 до 22:00 ежедневно")).first())

        assertEquals(repeated("09:00–18:00", 5) + listOf("", ""), table(hours("9:00-18:00 Пн-Пт")))
        assertEquals(
            "a trailing day list",
            listOf("09:00–18:00", "", "09:00–18:00", "", "09:00–18:00", "", ""),
            table(hours("9:00-18:00 Пн, Ср, Пт")),
        )
        assertEquals(
            repeated("09:00–18:00", 5) + listOf("10:00–15:00", ""),
            table(hours("9:00–18:00 (Пн–Пт), 10:00–15:00 (Сб), Вс выходной")),
        )
        assertEquals(repeated("10:00–20:00", 6) + listOf(""), table(hours("10:00-20:00 Du-Sh; Ya dam olish")))
        assertEquals("09:00–13:00,14:00–18:00", table(hours("9:00-13:00, 14:00-18:00 Пн-Пт"))[0])
        assertTrue(hours("Круглосуточно, без выходных").is24x7)
        assertTrue(hours("Круглосуточно ежедневно").is24x7)
    }

    /** Hours after ", " that overlap a day's hours correct them rather than widen them. */
    @Test
    fun overlappingCommaRuleReplacesTheDay() {
        assertEquals("10:00–18:00", table(hours("Ежедневно 10:00-22:00, Вс 10:00-18:00")).last())
        assertEquals(
            repeated("09:00–18:00", 5) + listOf("10:00–15:00", "09:00–18:00"),
            table(hours("09:00-18:00, Сб 10:00-15:00")),
        )
    }

    /**
     * Text that names no opening hours is not a schedule: the card shows the raw text instead of
     * "Закрыто" all week or "Круглосуточно".
     */
    @Test
    fun textWithoutHoursIsNull() {
        for (raw in listOf("Выходной: Вс", "Вс - выходной", "Su off", "Без выходных", "Ежедневно", "Выходной - Вс",
            "9:00-18:00, выходной", "Пн-Пт 9:00-18:00, Сб", "9:00-18:00 Пн-Пт 10:00-15:00 Сб", "Пн-Пт до 18:00")) {
            assertNull("\"$raw\" should not parse", OpeningHours.parse(raw))
        }
        assertNotNull("closed all week is a statement", OpeningHours.parse("Закрыто"))
        assertNotNull("OSM: bare days are open all day", OpeningHours.parse("Mo-Fr"))
    }

    @Test
    fun uzbekSpellings() {
        val latin = hours("Du-Ju 09:00-18:00; Sh 10:00-15:00; Ya dam olish")
        assertEquals(repeated("09:00–18:00", 5) + listOf("10:00–15:00", ""), table(latin))
        val cyrillic = hours("Ду-Жу 09:00-18:00; Ша 10:00-15:00; Як дам олиш")
        assertEquals(table(latin), table(cyrillic))
        assertNull("unknown words fail", OpeningHours.parse("Як дам олиш x"))
        assertEquals(repeated("09:00–18:00", 7), table(hours("soat 09:00 dan 18:00 gacha")))
        assertEquals(repeated("08:00–17:00", 5) + listOf("", ""), table(hours("Dushanba-Juma 8:00-17:00")))
    }

    @Test
    fun wrappingDayRangesAndPastMidnight() {
        val h = hours("Fr-Mo 18:00-02:00")
        assertEquals(listOf("18:00–02:00", "", "", "", "18:00–02:00", "18:00–02:00", "18:00–02:00"), table(h))
        assertEquals("ends above 1440", listOf(1080..1560), h.schedule[4].ranges)
        assertEquals("Saturday 01:30 is Friday night", true, h.isOpen(at(5, 1, 30), tashkent))
        assertEquals("Tuesday 01:30 is Monday night", true, h.isOpen(at(1, 1, 30), tashkent))
        assertEquals("Wednesday 01:30: Tuesday was closed", false, h.isOpen(at(2, 1, 30), tashkent))
        assertEquals("closes at 02:00 sharp", false, h.isOpen(at(1, 2), tashkent))
    }

    @Test
    fun publicHolidayRulesAreSkipped() {
        val h = hours("Mo-Fr 09:00-18:00; PH off")
        assertEquals(repeated("09:00–18:00", 5) + listOf("", ""), table(h))
        assertEquals("10:00–16:00", table(hours("Mo-Fr,PH 10:00-16:00"))[0])
    }

    @Test
    fun unparseableTextIsNull() {
        for (raw in listOf("", "   ", "до 22:00", "soat 22:00 gacha", "until midnight", "Mo-Fr 09:00+",
            "Jan-Mar Mo-Fr 09:00-18:00", "sunrise-sunset", "Mo-Fr 09:00-18:00 \"by appointment\"",
            "Пн-Пт 9:00-18:00, перерыв 13:00-14:00", "25:00-26:00", "09:75-10:00", "Mo-Fr 9:5-18",
            "по договорённости", "-")) {
            assertNull("\"$raw\" should not parse", OpeningHours.parse(raw))
        }
    }

    // --- Open now / next change ---

    @Test
    fun openAndNextChangeOnAWorkingDay() {
        val h = hours("Mo-Fr 09:00-18:00; Sa 10:00-14:00; Su off")
        assertEquals(false, h.isOpen(at(0, 8, 59), tashkent))
        assertEquals("opens at 09:00 sharp", true, h.isOpen(at(0, 9), tashkent))
        assertEquals(true, h.isOpen(at(0, 17, 59), tashkent))
        assertEquals("closed from the closing minute", false, h.isOpen(at(0, 18), tashkent))

        assertEquals("closes at 18:00", at(0, 18), h.nextChange(at(0, 12), tashkent))
        assertEquals("opens at 09:00", at(0, 9), h.nextChange(at(0, 7), tashkent))
        assertEquals("opens tomorrow", at(1, 9), h.nextChange(at(0, 19), tashkent))
        assertEquals("Saturday afternoon to Monday", at(7, 9), h.nextChange(at(5, 15), tashkent))
        assertEquals("Sunday to Monday", at(7, 9), h.nextChange(at(6, 12), tashkent))
    }

    @Test
    fun nextChangeAcrossMidnight() {
        val bar = hours("Mo-Su 18:00-02:00")
        assertEquals(at(3, 2), bar.nextChange(at(2, 23), tashkent))
        assertEquals("yesterday's night", at(3, 2), bar.nextChange(at(3, 1), tashkent))
        assertEquals(at(3, 18), bar.nextChange(at(3, 3), tashkent))

        // Consecutive intervals across midnight read as one opening: no change at 00:00.
        val late = hours("Mo-Fr 20:00-24:00, Tu-Sa 00:00-03:00")
        assertEquals(at(1, 3), late.nextChange(at(0, 21), tashkent))
    }

    @Test
    fun neverOpenHasNoNextChange() {
        val closed = hours("off")
        assertEquals(false, closed.isOpen(at(0, 12), tashkent))
        assertNull(closed.nextChange(at(0, 12), tashkent))
    }

    @Test
    fun statusUsesTheZone() {
        val h = hours("Mo-Fr 09:00-18:00")
        // 13:30 UTC is 18:30 in Tashkent: closed there, open in UTC.
        val moment = at(0, 18, 30)
        assertEquals(false, h.isOpen(moment, tashkent))
        assertEquals(true, h.isOpen(moment, ZoneId.of("UTC")))
        assertEquals(OpeningHours.Status.Open(closesAt = at(0, 18)), h.status(at(0, 10), tashkent))
        assertEquals(OpeningHours.Status.Closed(opensAt = at(1, 9)), h.status(at(0, 19), tashkent))
        assertTrue(h.status(at(0, 10), tashkent).isOpen)
    }

    // --- Display ---

    @Test
    fun statusDescriptionInEachLanguage() {
        val h = hours("Mo-Fr 09:00-18:00; Sa 10:00-14:00")
        val open = h.statusDescription(at(0, 10), tashkent, language = "ru")
        assertEquals("Открыто", open.title)
        assertEquals("Закроется в 18:00", open.detail)
        assertEquals("Откроется в 09:00", h.statusDescription(at(0, 7), tashkent, language = "ru").detail)
        assertEquals("Откроется завтра в 09:00", h.statusDescription(at(0, 19), tashkent, language = "ru").detail)
        assertEquals("Откроется в пн в 09:00", h.statusDescription(at(5, 15), tashkent, language = "ru").detail)
        assertEquals("Закрыто", h.statusDescription(at(0, 19), tashkent, language = "ru").title)

        assertEquals("18:00 da yopiladi", h.statusDescription(at(0, 10), tashkent, language = "uz").detail)
        assertEquals("Ertaga 09:00 da ochiladi", h.statusDescription(at(0, 19), tashkent, language = "uz").detail)
        assertEquals("Du 09:00 da ochiladi", h.statusDescription(at(5, 15), tashkent, language = "uz").detail)
        assertEquals("Closes at 18:00", h.statusDescription(at(0, 10), tashkent, language = "en").detail)
        assertEquals("Opens Mon at 09:00", h.statusDescription(at(5, 15), tashkent, language = "en").detail)

        val always = hours("24/7").statusDescription(at(0, 3), tashkent, language = "en")
        assertEquals("Open 24 hours", always.title)
        assertNull(always.detail)

        val bar = hours("Mo-Su 18:00-02:00")
        assertEquals(
            "a closing past midnight is still just a time",
            "Закроется в 02:00",
            bar.statusDescription(at(0, 23), tashkent, language = "ru").detail,
        )
    }

    @Test
    fun weekLinesGroupConsecutiveDays() {
        val lines = hours("Mo-Fr 09:00-18:00; Sa 10:00-14:00; Su off").weekLines(language = "ru")
        assertEquals(listOf("Пн–Пт", "Сб", "Вс"), lines.map { it.days })
        assertEquals(listOf("09:00–18:00", "10:00–14:00", "Выходной"), lines.map { it.hours })
        assertEquals(listOf(false, false, true), lines.map { it.isClosed })
        assertEquals(listOf(2, 3, 4, 5, 6), lines[0].weekdays)

        val daily = hours("24/7").weekLines(language = "uz")
        assertEquals(listOf("Har kuni"), daily.map { it.days })
        assertEquals(listOf("Kecha-kunduz"), daily.map { it.hours })

        val split = hours("Mo,We 10:00-13:00,14:00-19:00").weekLines(language = "en")
        assertEquals(listOf("Mon", "Tue", "Wed", "Thu–Sun"), split.map { it.days })
        assertEquals("10:00–13:00, 14:00–19:00", split[0].hours)
        assertEquals("Closed", split[3].hours)
    }
}
