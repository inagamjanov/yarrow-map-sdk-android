// The navigation string table: instructions per kind / direction in ru / uz / en, Russian
// plural agreement in spoken distances, display formatting of distances / durations / times,
// and prompt chaining ("..., затем ...").

package uz.yarrow.map_sdk.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.navigation.guidance.NavigationFormatter
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer.Key
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer.Language
import uz.yarrow.map_sdk.navigation.models.Maneuver
import uz.yarrow.map_sdk.navigation.models.Maneuver.Direction
import uz.yarrow.map_sdk.navigation.models.Maneuver.Kind
import java.util.Calendar

class NavigationLocalizerTests {

    private val street = "Sayxun shoh ko‘cha"

    @Before
    fun setUp() {
        NavigationTestSupport.install()
    }

    private fun maneuver(
        kind: Kind,
        direction: Direction = Direction.STRAIGHT,
        street: String? = null,
        index: Int = 1,
        at: Double = 100.0,
    ) = Maneuver(
        index = index, kind = kind, direction = direction, street = street, serverInstruction = "",
        coordinate = SyntheticRoute.origin, distanceFromStart = at, distance = 50.0, expectedTravelTime = 5.0,
    )

    // --- Language resolution ---

    @Test
    fun testLanguageResolution() {
        assertEquals(Language.RU, NavigationLocalizer.resolve("ru"))
        assertEquals(Language.RU, NavigationLocalizer.resolve("ru-RU"))
        assertEquals(Language.UZ, NavigationLocalizer.resolve("uz_Latn"))
        assertEquals(Language.UZ, NavigationLocalizer.resolve("UZ"))
        assertEquals(Language.EN, NavigationLocalizer.resolve("en-GB"))
        assertEquals(Language.RU, NavigationLocalizer.resolve("de"))
        assertEquals(Language.RU, NavigationLocalizer.resolve(""))
    }

    @Test
    fun testDefaultLanguageFollowsSDKConfiguration() {
        assertEquals(Language.RU, NavigationLocalizer().language)
        YarrowMaps.language = "en"
        assertEquals(Language.EN, NavigationLocalizer().language)
        assertEquals("Turn left", maneuver(Kind.TURN, Direction.LEFT).instruction)
        assertEquals("1.2 km", NavigationFormatter.distance(1200.0))
        YarrowMaps.language = "uz"
        assertEquals("Chapga buriling", maneuver(Kind.TURN, Direction.LEFT).instruction)
        // An explicit language wins over the SDK setting.
        assertEquals(Language.RU, NavigationLocalizer(language = "ru").language)
    }

    // --- Instructions ---

    @Test
    fun testRussianInstructions() {
        val ru = NavigationLocalizer(Language.RU)
        assertEquals("Начните движение по маршруту", ru.instruction(maneuver(Kind.DEPART)))
        assertEquals("Двигайтесь по $street", ru.instruction(maneuver(Kind.DEPART, street = street)))
        assertEquals("Продолжайте движение прямо", ru.instruction(maneuver(Kind.CONTINUE)))
        assertEquals("Продолжайте движение по $street", ru.instruction(maneuver(Kind.CONTINUE, street = street)))
        assertEquals("Поверните налево на $street", ru.instruction(maneuver(Kind.TURN, Direction.LEFT, street = street)))
        assertEquals("Поверните направо", ru.instruction(maneuver(Kind.TURN, Direction.RIGHT)))
        assertEquals("Плавно поверните налево", ru.instruction(maneuver(Kind.TURN, Direction.SLIGHT_LEFT)))
        assertEquals("Плавно поверните направо", ru.instruction(maneuver(Kind.TURN, Direction.SLIGHT_RIGHT)))
        assertEquals("Резко поверните налево", ru.instruction(maneuver(Kind.TURN, Direction.SHARP_LEFT)))
        assertEquals("Резко поверните направо на $street", ru.instruction(maneuver(Kind.TURN, Direction.SHARP_RIGHT, street = street)))
        assertEquals("Развернитесь", ru.instruction(maneuver(Kind.TURN, Direction.UTURN, street = street)))
        assertEquals("Продолжайте движение прямо", ru.instruction(maneuver(Kind.TURN, Direction.STRAIGHT)))
        assertEquals("Развернитесь", ru.instruction(maneuver(Kind.UTURN, Direction.UTURN)))
        assertEquals("Въезжайте на круговое движение", ru.instruction(maneuver(Kind.ROUNDABOUT, Direction.RIGHT)))
        assertEquals("Прибытие в пункт назначения", ru.instruction(maneuver(Kind.ARRIVE)))
        assertEquals("Поверните налево", ru.shortInstruction(maneuver(Kind.TURN, Direction.LEFT, street = street)))
    }

    @Test
    fun testUzbekInstructions() {
        val uz = NavigationLocalizer(Language.UZ)
        assertEquals("Marshrut bo'ylab harakatni boshlang", uz.instruction(maneuver(Kind.DEPART)))
        assertEquals("$street bo'ylab harakatlaning", uz.instruction(maneuver(Kind.DEPART, street = street)))
        assertEquals("To'g'riga harakatlaning", uz.instruction(maneuver(Kind.CONTINUE)))
        assertEquals("Chapga buriling", uz.instruction(maneuver(Kind.TURN, Direction.LEFT)))
        assertEquals("O'ngga buriling, $street", uz.instruction(maneuver(Kind.TURN, Direction.RIGHT, street = street)))
        assertEquals("Yengil chapga buriling", uz.instruction(maneuver(Kind.TURN, Direction.SLIGHT_LEFT)))
        assertEquals("Keskin o'ngga buriling", uz.instruction(maneuver(Kind.TURN, Direction.SHARP_RIGHT)))
        assertEquals("Orqaga qayriling", uz.instruction(maneuver(Kind.UTURN, Direction.UTURN)))
        assertEquals("Aylanma harakatga kiring", uz.instruction(maneuver(Kind.ROUNDABOUT)))
        assertEquals("Manzilga yetib borasiz", uz.instruction(maneuver(Kind.ARRIVE)))
    }

    @Test
    fun testEnglishInstructions() {
        val en = NavigationLocalizer(Language.EN)
        assertEquals("Head along the route", en.instruction(maneuver(Kind.DEPART)))
        assertEquals("Head along $street", en.instruction(maneuver(Kind.DEPART, street = street)))
        assertEquals("Continue on $street", en.instruction(maneuver(Kind.CONTINUE, street = street)))
        assertEquals("Turn left onto $street", en.instruction(maneuver(Kind.TURN, Direction.LEFT, street = street)))
        assertEquals("Bear right", en.instruction(maneuver(Kind.TURN, Direction.SLIGHT_RIGHT)))
        assertEquals("Turn sharp left", en.instruction(maneuver(Kind.TURN, Direction.SHARP_LEFT)))
        assertEquals("Make a U-turn", en.instruction(maneuver(Kind.UTURN, Direction.UTURN)))
        assertEquals("Enter the roundabout", en.instruction(maneuver(Kind.ROUNDABOUT)))
        assertEquals("Arrive at your destination", en.instruction(maneuver(Kind.ARRIVE)))
    }

    @Test
    fun testEveryKindAndDirectionHasTextInEveryLanguage() {
        for (language in Language.entries) {
            val localizer = NavigationLocalizer(language)
            for (kind in Kind.entries) {
                for (direction in Direction.entries) {
                    for (street in listOf(null, this.street)) {
                        val text = localizer.instruction(maneuver(kind, direction, street = street))
                        val label = "$language $kind $direction ${street ?: "-"}"
                        assertFalse(label, text.isEmpty())
                        assertFalse(label, text.contains("the road"))
                        assertEquals("starts lowercase: $label", text.first().uppercase(), text.first().toString())
                        // A named street is announced wherever the user drives onto it.
                        val leadsOntoStreet = kind == Kind.DEPART || kind == Kind.CONTINUE ||
                            (kind == Kind.TURN && direction != Direction.UTURN)
                        if (street != null && leadsOntoStreet) assertTrue(label, text.contains(street))
                    }
                }
            }
            for (key in Key.entries) {
                assertFalse("$language $key", localizer.string(key).isEmpty())
            }
        }
    }

    // --- Spoken distances (Russian plurals) ---

    @Test
    fun testRussianSpokenDistancePlurals() {
        val ru = NavigationLocalizer(Language.RU)
        // Metres are rounded to 10 / 50 m for speech, so they always take the "many" form.
        assertEquals("10 метров", ru.spokenDistance(3.0))
        assertEquals("50 метров", ru.spokenDistance(52.0))
        assertEquals("300 метров", ru.spokenDistance(320.0))
        assertEquals("950 метров", ru.spokenDistance(940.0))
        // Kilometres exercise every agreement form.
        assertEquals("1 километр", ru.spokenDistance(1_000.0))
        assertEquals("1 километр", ru.spokenDistance(960.0))
        assertEquals("1,5 километра", ru.spokenDistance(1_500.0))
        assertEquals("2 километра", ru.spokenDistance(2_000.0))
        assertEquals("4 километра", ru.spokenDistance(4_000.0))
        assertEquals("5 километров", ru.spokenDistance(5_000.0))
        assertEquals("11 километров", ru.spokenDistance(11_000.0))
        assertEquals("12 километров", ru.spokenDistance(12_000.0))
        assertEquals("21 километр", ru.spokenDistance(21_000.0))
        assertEquals("22 километра", ru.spokenDistance(22_000.0))
        assertEquals("25 километров", ru.spokenDistance(25_000.0))
        assertEquals("101 километр", ru.spokenDistance(101_000.0))
        assertEquals("111 километров", ru.spokenDistance(111_000.0))
    }

    @Test
    fun testSpokenDistanceOtherLanguages() {
        val uz = NavigationLocalizer(Language.UZ)
        val en = NavigationLocalizer(Language.EN)
        assertEquals("300 metr", uz.spokenDistance(300.0))
        assertEquals("1,5 kilometr", uz.spokenDistance(1_500.0))
        assertEquals("300 meters", en.spokenDistance(300.0))
        assertEquals("1 kilometer", en.spokenDistance(1_000.0))
        assertEquals("1.5 kilometers", en.spokenDistance(1_500.0))
        assertEquals("2 kilometers", en.spokenDistance(2_000.0))
    }

    // --- Display formatting ---

    @Test
    fun testDisplayDistances() {
        assertEquals("0 м", NavigationFormatter.distance(0.0, language = "ru"))
        assertEquals("0 м", NavigationFormatter.distance(-5.0, language = "ru"))
        assertEquals("40 м", NavigationFormatter.distance(42.0, language = "ru"))
        assertEquals("350 м", NavigationFormatter.distance(348.0, language = "ru"))
        assertEquals("990 м", NavigationFormatter.distance(990.0, language = "ru"))
        assertEquals("1 км", NavigationFormatter.distance(996.0, language = "ru"))
        assertEquals("1,2 км", NavigationFormatter.distance(1_200.0, language = "ru"))
        assertEquals("10 км", NavigationFormatter.distance(9_960.0, language = "ru"))
        assertEquals("12 км", NavigationFormatter.distance(12_300.0, language = "ru"))
        assertEquals("12 km", NavigationFormatter.distance(12_300.0, language = "en"))
        assertEquals("1.2 km", NavigationFormatter.distance(1_200.0, language = "en"))
        assertEquals("350 m", NavigationFormatter.distance(350.0, language = "uz"))
        assertEquals("1,2 km", NavigationFormatter.distance(1_200.0, language = "uz"))
        // Default language (ru from setUp).
        assertEquals("350 м", NavigationFormatter.distance(350.0))
    }

    @Test
    fun testDisplayDurations() {
        assertEquals("<1 мин", NavigationFormatter.duration(0.0, language = "ru"))
        assertEquals("<1 мин", NavigationFormatter.duration(25.0, language = "ru"))
        assertEquals("1 мин", NavigationFormatter.duration(40.0, language = "ru"))
        assertEquals("12 мин", NavigationFormatter.duration(12.0 * 60, language = "ru"))
        assertEquals("1 ч", NavigationFormatter.duration(60.0 * 60, language = "ru"))
        assertEquals("1 ч 5 мин", NavigationFormatter.duration(65.0 * 60, language = "ru"))
        assertEquals("1 h 5 min", NavigationFormatter.duration(65.0 * 60, language = "en"))
        assertEquals("<1 min", NavigationFormatter.duration(20.0, language = "en"))
        assertEquals("12 daq", NavigationFormatter.duration(12.0 * 60, language = "uz"))
        assertEquals("2 soat 5 daq", NavigationFormatter.duration(125.0 * 60, language = "uz"))
    }

    @Test
    fun testDisplayTime() {
        val date = Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.SEPTEMBER, 24, 14, 35)
        }.time
        assertEquals("14:35", NavigationFormatter.time(date, language = "ru"))
        assertEquals("14:35", NavigationFormatter.time(date, language = "uz"))
        val english = NavigationFormatter.time(date, language = "en")
        assertTrue(english, english.startsWith("2:35"))
        assertTrue(english, english.endsWith("PM"))
    }

    // --- Spoken prompts ---

    @Test
    fun testPreparePrompts() {
        val left = maneuver(Kind.TURN, Direction.LEFT, street = street)
        assertEquals("Через 300 метров поверните налево на $street", NavigationLocalizer(Language.RU).spokenInstruction(left, distance = 300.0))
        assertEquals("In 1.5 kilometers, turn left onto $street", NavigationLocalizer(Language.EN).spokenInstruction(left, distance = 1_500.0))
        assertEquals("300 metrdan so'ng chapga buriling, $street", NavigationLocalizer(Language.UZ).spokenInstruction(left, distance = 300.0))
        // Uzbek puts the street first: its capital letter is kept.
        val continueOnStreet = maneuver(Kind.CONTINUE, street = street)
        assertEquals(
            "200 metrdan so'ng $street bo'ylab to'g'riga harakatlaning",
            NavigationLocalizer(Language.UZ).spokenInstruction(continueOnStreet, distance = 200.0),
        )
    }

    @Test
    fun testNowPromptsChainTheFollowingManeuver() {
        val left = maneuver(Kind.TURN, Direction.LEFT, street = street, index = 1)
        val right = maneuver(Kind.TURN, Direction.RIGHT, street = "Other", index = 2, at = 150.0)
        val arrive = maneuver(Kind.ARRIVE, index = 3, at = 180.0)

        assertEquals("Поверните налево на $street", NavigationLocalizer(Language.RU).spokenInstruction(left, distance = null))
        assertEquals(
            "Поверните налево на $street, затем поверните направо",
            NavigationLocalizer(Language.RU).spokenInstruction(left, distance = null, then = right),
        )
        assertEquals(
            "Поверните направо на Other, затем вы прибудете к месту назначения",
            NavigationLocalizer(Language.RU).spokenInstruction(right, distance = null, then = arrive),
        )
        assertEquals("Turn left onto $street, then turn right", NavigationLocalizer(Language.EN).spokenInstruction(left, distance = null, then = right))
        assertEquals("Chapga buriling, $street, so'ng o'ngga buriling", NavigationLocalizer(Language.UZ).spokenInstruction(left, distance = null, then = right))
        // Chaining also works on the early prompt.
        assertEquals(
            "Через 200 метров поверните налево на $street, затем поверните направо",
            NavigationLocalizer(Language.RU).spokenInstruction(left, distance = 200.0, then = right),
        )
    }

    @Test
    fun testArrivalPrompts() {
        val arrive = maneuver(Kind.ARRIVE)
        assertEquals("Через 200 метров вы прибудете к месту назначения", NavigationLocalizer(Language.RU).spokenInstruction(arrive, distance = 200.0))
        assertEquals("Вы прибыли к месту назначения", NavigationLocalizer(Language.RU).spokenInstruction(arrive, distance = null))
        assertEquals("In 200 meters, you will arrive at your destination", NavigationLocalizer(Language.EN).spokenInstruction(arrive, distance = 200.0))
        assertEquals("200 metrdan so'ng manzilga yetib borasiz", NavigationLocalizer(Language.UZ).spokenInstruction(arrive, distance = 200.0))
        assertEquals("Siz manzilga yetib keldingiz", NavigationLocalizer(Language.UZ).arrivedPrompt)
        assertEquals("Маршрут перестроен", NavigationLocalizer(Language.RU).reroutedPrompt)
        assertEquals("Не удалось перестроить маршрут", NavigationLocalizer(Language.RU).rerouteFailedPrompt)
        assertEquals("Marshrutni qayta tuzib bo'lmadi", NavigationLocalizer(Language.UZ).rerouteFailedPrompt)
        assertEquals("Couldn't recalculate the route", NavigationLocalizer(Language.EN).rerouteFailedPrompt)
    }

    // --- Status texts ---

    @Test
    fun testRerouteFailureAndEndConfirmationTexts() {
        val ru = NavigationLocalizer(Language.RU)
        assertEquals("Не удалось перестроить маршрут", ru.string(Key.REROUTE_FAILED))
        assertEquals("Нет подключения к интернету", ru.string(Key.REROUTE_FAILED_OFFLINE))
        assertEquals("Здесь маршрут построить нельзя", ru.string(Key.REROUTE_FAILED_NO_ROUTE))
        assertEquals("Завершить маршрут?", ru.string(Key.END_CONFIRMATION))
        assertEquals("Завершить", ru.string(Key.END))
        assertEquals("Отмена", ru.string(Key.CANCEL))
        assertEquals("End the route?", NavigationLocalizer(Language.EN).string(Key.END_CONFIRMATION))
    }

    /**
     * Precise location off names the switch as Android labels it ("Use precise location" in the
     * app's location permission; iOS names its own "Precise Location"), and the app when there is
     * a name.
     */
    @Test
    fun testPreciseLocationOffTexts() {
        val ru = NavigationLocalizer(Language.RU)
        assertEquals("Точное местоположение выключено", ru.string(Key.PRECISE_LOCATION_OFF))
        assertEquals("Включите «Точное местоположение» для Yarrow в настройках приложения", ru.preciseLocationOffHint(appName = "Yarrow"))
        assertEquals("Включите «Точное местоположение» в настройках приложения", ru.preciseLocationOffHint(appName = null))
        assertEquals("Включите «Точное местоположение» в настройках приложения", ru.preciseLocationOffHint(appName = ""))
        assertEquals(
            "Turn on “Use precise location” for Yarrow in the app settings",
            NavigationLocalizer(Language.EN).preciseLocationOffHint(appName = "Yarrow"),
        )
        assertEquals(
            "Ilova sozlamalarida Yarrow uchun «Aniq joylashuv»ni yoqing",
            NavigationLocalizer(Language.UZ).preciseLocationOffHint(appName = "Yarrow"),
        )
        // Differs from the "no access" texts shown for a denied permission.
        for (language in Language.entries) {
            val localizer = NavigationLocalizer(language)
            assertNotEquals(localizer.string(Key.LOCATION_UNAVAILABLE), localizer.string(Key.PRECISE_LOCATION_OFF))
            assertNotEquals(localizer.string(Key.LOCATION_UNAVAILABLE_HINT), localizer.preciseLocationOffHint(appName = null))
        }
    }
}
