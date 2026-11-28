// Android-only: the voice's text-to-speech plumbing, which has no iOS counterpart (iOS speech is
// synchronous and its voices are known up front). The installed voices are only known once a
// TextToSpeech engine has initialised, so prompts asked for before that wait and are worded in
// the language of the voice that will speak them; muted or engine-less prompts reach onPrompt at
// once. Driven with a fake engine and a stub Context.

package uz.yarrow.map_sdk.navigation

import android.content.ContextWrapper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.navigation.guidance.NavigationLocalizer.Language
import uz.yarrow.map_sdk.navigation.guidance.SpeechEngine
import uz.yarrow.map_sdk.navigation.guidance.VoiceCatalog
import uz.yarrow.map_sdk.navigation.guidance.VoiceGuidance
import uz.yarrow.map_sdk.navigation.guidance.VoiceInfo

class VoiceGuidanceTests {

    private val context = ContextWrapper(null)
    private val russian = VoiceInfo(name = "ru-ru-x-local", languageTag = "ru-RU", quality = 400, networkRequired = false, installed = true)
    private val uzbek = VoiceInfo(name = "uz-uz-x-local", languageTag = "uz-UZ", quality = 400, networkRequired = false, installed = true)

    @Before
    fun setUp() {
        NavigationTestSupport.install()
        VoiceCatalog.reset()
        FakeSpeechEngine.reset()
    }

    @After
    fun tearDown() {
        VoiceCatalog.reset()
    }

    private fun makeVoice(prompts: MutableList<String>): VoiceGuidance =
        VoiceGuidance(context).apply { onPrompt = { prompts += it } }

    @Test
    fun testPromptsWaitForTheEngineAndFollowItsVoices() = runMain {
        YarrowMaps.language = "uz"
        val prompts = mutableListOf<String>()
        val voice = makeVoice(prompts)
        voice.announceArrival()
        assertEquals("worded once the speaking voice is known", emptyList<String>(), prompts)
        assertTrue(voice.promptHold.isActive)

        val engine = FakeSpeechEngine.created.single()
        engine.finishInit(success = true, voices = listOf(russian))
        // No Uzbek voice: the Russian voice speaks, in Russian (never Uzbek text in a Russian voice).
        assertEquals(listOf("Вы прибыли к месту назначения"), prompts)
        assertEquals(listOf("Вы прибыли к месту назначения"), engine.spoken.map { it.text })
        assertEquals("ru-ru-x-local", engine.spoken.single().voice)

        // Once the voices are known, prompts are worded at once.
        voice.announceReroute()
        assertEquals("Маршрут перестроен", prompts.last())
        assertEquals(2, engine.spoken.size)
        assertEquals(SpeechEngine.QUEUE_FLUSH, engine.spoken.last().queueMode)

        // The hold lasts until the queue drains.
        engine.finishAll()
        assertFalse(voice.promptHold.isActive)
    }

    @Test
    fun testAnInstalledUzbekVoiceSpeaksUzbek() = runMain {
        YarrowMaps.language = "uz"
        val prompts = mutableListOf<String>()
        val voice = makeVoice(prompts)
        voice.announceArrival()
        val engine = FakeSpeechEngine.created.single()
        engine.finishInit(success = true, voices = listOf(russian, uzbek))
        assertEquals(listOf("Siz manzilga yetib keldingiz"), prompts)
        assertEquals("uz-uz-x-local", engine.spoken.single().voice)
    }

    @Test
    fun testWithoutTextToSpeechPromptsOnlyReachOnPrompt() = runMain {
        YarrowMaps.language = "uz"
        val prompts = mutableListOf<String>()
        val voice = makeVoice(prompts)
        voice.announceArrival()
        val engine = FakeSpeechEngine.created.single()
        engine.finishInit(success = false)
        // The preferred language, as no voice will speak.
        assertEquals(listOf("Siz manzilga yetib keldingiz"), prompts)
        assertTrue(engine.spoken.isEmpty())
        assertFalse(voice.promptHold.isActive)

        voice.announceReroute()
        assertEquals("Marshrut qayta tuzildi", prompts.last())
        assertTrue(engine.spoken.isEmpty())
    }

    @Test
    fun testAnInterruptingPromptSupersedesOnesWaitingForTheEngine() = runMain {
        val prompts = mutableListOf<String>()
        val voice = makeVoice(prompts)
        voice.announceArrival()
        voice.announceReroute()
        val engine = FakeSpeechEngine.created.single()
        engine.finishInit(success = true, voices = listOf(russian))
        // Every prompt reaches onPrompt, in request order; only the latest is spoken.
        assertEquals(listOf("Вы прибыли к месту назначения", "Маршрут перестроен"), prompts)
        assertEquals(listOf("Маршрут перестроен"), engine.spoken.map { it.text })
    }

    @Test
    fun testMutedPromptsReachOnPromptWithoutAnEngine() = runMain {
        val prompts = mutableListOf<String>()
        val voice = makeVoice(prompts)
        voice.isMuted = true
        voice.announceArrival()
        voice.speak("  Test prompt  ")
        assertEquals(listOf("Вы прибыли к месту назначения", "Test prompt"), prompts)
        assertTrue(FakeSpeechEngine.created.isEmpty())
        assertFalse(voice.promptHold.isActive)
    }

    @Test
    fun testADisabledVoiceGeneratesNoPrompts() = runMain {
        val prompts = mutableListOf<String>()
        val voice = makeVoice(prompts)
        voice.isEnabled = false
        voice.announceArrival()
        voice.announceReroute()
        assertTrue(prompts.isEmpty())
        assertTrue(FakeSpeechEngine.created.isEmpty())
        // Speaking explicitly still works.
        voice.speak("Test prompt")
        assertEquals(listOf("Test prompt"), prompts)
    }

    @Test
    fun testQueuedSpeechAndShutdown() = runMain {
        val prompts = mutableListOf<String>()
        val voice = makeVoice(prompts)
        VoiceCatalog.resolve(listOf(russian))
        voice.speak("first")
        voice.speak("second", interrupt = false)
        assertEquals("worded at once: the voices are known", listOf("first", "second"), prompts)
        val engine = FakeSpeechEngine.created.single()
        assertTrue("speaking waits for the engine", engine.spoken.isEmpty())
        engine.finishInit(success = true, voices = listOf(russian))
        assertEquals(listOf("first", "second"), engine.spoken.map { it.text })
        assertEquals(listOf(SpeechEngine.QUEUE_FLUSH, SpeechEngine.QUEUE_ADD), engine.spoken.map { it.queueMode })

        voice.endSession()
        assertTrue(engine.isShutDown)
        assertFalse(voice.promptHold.isActive)
        // The next prompt creates a new engine.
        voice.speak("again")
        assertEquals(2, FakeSpeechEngine.created.size)
    }

    @Test
    fun testVoicePickPrefersOnDeviceHighQualityRegionalVoices() {
        val network = VoiceInfo("ru-network", "ru-RU", 500, networkRequired = true, installed = true)
        val compact = VoiceInfo("ru-compact", "ru-RU", 300, networkRequired = false, installed = true)
        val high = VoiceInfo("ru-high", "ru-RU", 400, networkRequired = false, installed = true)
        val regional = VoiceInfo("ru-by", "ru-BY", 400, networkRequired = false, installed = true)
        val missing = VoiceInfo("ru-missing", "ru-RU", 500, networkRequired = false, installed = false)
        assertEquals("ru-high", VoiceCatalog.pick(Language.RU, listOf(network, compact, regional, high, missing))?.name)
        assertEquals("ru-network", VoiceCatalog.pick(Language.RU, listOf(network))?.name)
        assertNull(VoiceCatalog.pick(Language.UZ, listOf(network, compact, high)))
        assertNull(VoiceCatalog.pick(Language.RU, listOf(missing)))
        assertEquals("uz-uz-x-local", VoiceCatalog.pick(Language.UZ, listOf(uzbek, russian))?.name)
    }
}
