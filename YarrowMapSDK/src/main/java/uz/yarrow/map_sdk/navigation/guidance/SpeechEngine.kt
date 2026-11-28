// VoiceGuidance's only view of a text-to-speech engine. Production speech goes through
// android.speech.tts.TextToSpeech (TextToSpeechEngine); JVM tests swap the engine through
// VoiceGuidance.engineFactory, so no test ever builds a TextToSpeech.
//
// The installed voices are known only once a TextToSpeech engine has initialised, so they are
// cached process-wide (VoiceCatalog) from the first engine that does: installed voices do not
// change while the app runs.

package uz.yarrow.map_sdk.navigation.guidance

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener

/** One installed speech voice, as the voice selection needs it. */
internal data class VoiceInfo(
    /** The engine's voice name (`Voice.getName()`). */
    val name: String,
    /** BCP-47 tag of the voice's locale, e.g. "ru-RU". */
    val languageTag: String,
    /** `Voice.getQuality()`: 500 very high ... 100 very low. */
    val quality: Int,
    /** Whether the voice needs a network connection to speak. */
    val networkRequired: Boolean,
    /** Whether the voice data is installed on the device. */
    val installed: Boolean,
)

/**
 * A text-to-speech engine. Contract: every [Listener] callback arrives on the main thread, and
 * never synchronously from inside the factory call or an engine method.
 */
internal interface SpeechEngine {
    /** The installed voices; empty before [Listener.onInit] reported success. */
    val voices: List<VoiceInfo>

    fun speak(text: String, queueMode: Int, volume: Float, utteranceId: String)

    fun stop()

    /** `null` selects the engine's default voice. */
    fun setVoice(name: String?)

    fun setSpeechRate(rate: Float)

    fun shutdown()

    interface Listener {
        fun onInit(success: Boolean)

        /** An utterance finished, was stopped, or failed. */
        fun onUtteranceEnded(utteranceId: String)
    }

    companion object {
        /** `TextToSpeech.QUEUE_FLUSH`: replaces whatever is queued or speaking. */
        const val QUEUE_FLUSH = TextToSpeech.QUEUE_FLUSH

        /** `TextToSpeech.QUEUE_ADD`: queues behind what is speaking. */
        const val QUEUE_ADD = TextToSpeech.QUEUE_ADD
    }
}

/** The production engine over `android.speech.tts.TextToSpeech`. */
internal class TextToSpeechEngine(context: Context, private val listener: SpeechEngine.Listener) : SpeechEngine {

    private val main = Handler(Looper.getMainLooper())

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext ?: context) { status ->
        main.post { listener.onInit(status == TextToSpeech.SUCCESS) }
    }

    init {
        // Navigation guidance: plays whatever the ringer mode, ducks other audio.
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                main.post { listener.onUtteranceEnded(utteranceId.orEmpty()) }
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                main.post { listener.onUtteranceEnded(utteranceId.orEmpty()) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                main.post { listener.onUtteranceEnded(utteranceId.orEmpty()) }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                main.post { listener.onUtteranceEnded(utteranceId.orEmpty()) }
            }
        })
    }

    override val voices: List<VoiceInfo>
        get() = runCatching {
            tts.voices.orEmpty().map { voice ->
                VoiceInfo(
                    name = voice.name,
                    languageTag = voice.locale.toLanguageTag(),
                    quality = voice.quality,
                    networkRequired = voice.isNetworkConnectionRequired,
                    installed = voice.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true,
                )
            }
        }.getOrDefault(emptyList())

    override fun speak(text: String, queueMode: Int, volume: Float, utteranceId: String) {
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume) }
        val result = tts.speak(text, queueMode, params, utteranceId)
        // Never queued: report it finished so the caller's bookkeeping drains.
        if (result != TextToSpeech.SUCCESS) main.post { listener.onUtteranceEnded(utteranceId) }
    }

    override fun stop() {
        tts.stop()
    }

    override fun setVoice(name: String?) {
        val voice = runCatching {
            name?.let { wanted -> tts.voices?.firstOrNull { it.name == wanted } } ?: tts.defaultVoice
        }.getOrNull()
        if (voice != null && voice != tts.voice) tts.voice = voice
    }

    override fun setSpeechRate(rate: Float) {
        tts.setSpeechRate(rate)
    }

    override fun shutdown() {
        main.removeCallbacksAndMessages(null)
        tts.shutdown()
    }
}

/**
 * The installed voices per language, process-wide. Filled once, from the voice list of the first
 * engine that initialises; a language without a voice is cached as such.
 */
internal object VoiceCatalog {

    @Volatile
    var isResolved: Boolean = false
        private set

    private val voices = HashMap<NavigationLocalizer.Language, VoiceInfo?>()

    @Synchronized
    fun resolve(installed: List<VoiceInfo>) {
        if (isResolved) return
        for (language in NavigationLocalizer.Language.entries) voices[language] = pick(language, installed)
        isResolved = true
    }

    @Synchronized
    fun voiceFor(language: NavigationLocalizer.Language): VoiceInfo? = voices[language]

    /** Test seam: forget the resolved voices. */
    @Synchronized
    internal fun reset() {
        voices.clear()
        isResolved = false
    }

    /**
     * The best installed voice for [language]: one whose tag starts with the language code,
     * on-device before network voices, then the highest quality, then the exact regional tag
     * ("ru-RU", "uz-UZ", "en-US").
     */
    internal fun pick(language: NavigationLocalizer.Language, installed: List<VoiceInfo>): VoiceInfo? =
        installed
            .filter { it.installed && it.languageTag.lowercase().startsWith(language.rawValue) }
            .maxWithOrNull(
                compareBy<VoiceInfo>(
                    { !it.networkRequired },
                    { it.quality },
                    { it.languageTag.equals(language.voiceTag, ignoreCase = true) },
                )
            )
}
