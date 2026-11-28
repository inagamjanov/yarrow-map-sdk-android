// Spoken turn-by-turn prompts. NavigationManager feeds every RouteProgress here; each upcoming
// maneuver gets at most two prompts, an early "prepare" prompt with the distance ("Через 300
// метров поверните налево") and a "now" prompt at the turn, timed from the current speed so they
// land a similar number of seconds ahead at any speed. The start, a reroute, the first of a
// streak of failed reroutes, each intermediate stop reached and the arrival are announced too.
//
// Speech uses android.speech.tts.TextToSpeech in the SDK language. Without an installed voice
// for it, prompts fall back to Russian (then English) and are generated in the language of the
// voice that actually speaks them, so Uzbek text is never read by a Russian voice. The installed
// voices are only known once a TextToSpeech engine has initialised, so prompts asked for before
// that (the very first ones of the app's process) are worded and spoken when it is ready.
//
// While prompts play the voice holds transient, ducking audio focus (other audio comes back up
// when the queue drains). Hosts that play their own audio can turn off managesAudioSession, or
// route prompts through their own TTS via onPrompt with NavigationManager.setVoiceMuted(true).

package uz.yarrow.map_sdk.navigation.guidance

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import uz.yarrow.map_sdk.core.YarrowMaps
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.navigation.core.BackgroundHold
import uz.yarrow.map_sdk.navigation.models.Maneuver
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.navigation.models.RouteProgress
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * Voice prompts for a navigation session (`NavigationManager.voice`), or for any text through
 * [speak]. Main-thread only.
 *
 * @param context needed to speak (text-to-speech, audio focus). Without one, prompts only reach
 *   [onPrompt].
 */
class VoiceGuidance(context: Context?) {

    /**
     * Silences prompts (and stops any prompt in progress). Prompts still reach [onPrompt]. Set
     * through `NavigationManager.setVoiceMuted`, which keeps the published state and the drop-in
     * mute button in sync.
     */
    var isMuted: Boolean = false
        internal set(value) {
            field = value
            if (value) stopSpeaking()
        }

    /**
     * Turns voice guidance off entirely (no prompts are generated). Set from
     * `NavigationManager.Options.voiceGuidanceEnabled` when navigation starts.
     */
    var isEnabled: Boolean = true
        internal set

    /**
     * Preferred prompt language ("ru" / "uz" / "en"); `null` follows `YarrowMaps.language`. Falls
     * back to Russian, then English, when the device has no voice for it.
     */
    var language: String? = null

    /**
     * Speech rate on the `TextToSpeech` scale: 1.0 is normal, 0.5 half as fast, 2.0 twice as fast.
     * At 1.0 the rate the user set in the system text-to-speech settings applies.
     */
    var rate: Float = 1.0f

    /** Prompt volume, 0..1, relative to the navigation guidance stream. */
    var volume: Float = 1f

    /**
     * Request transient, ducking audio focus while prompts play (music and podcasts duck, then
     * come back up when the queue drains). Turn off if the host manages audio focus itself.
     */
    var managesAudioSession: Boolean = true

    /**
     * Called with the text of every prompt, whether or not it is spoken: for captions or a custom
     * text-to-speech engine. The text is in the language of the voice that speaks it; a muted
     * voice (which starts no engine) uses the preferred language until the installed voices are
     * known.
     */
    var onPrompt: ((String) -> Unit)? = null

    /**
     * Whether prompts are being spoken or waiting to be (from the moment one is asked for until
     * the queue drains): the host's foreground service should stay up meanwhile, so the arrival
     * prompt is not cut off. Feeds `NavigationManager.needsBackgroundExecution`.
     */
    internal val promptHold = BackgroundHold()

    private val appContext: Context? = context?.applicationContext ?: context
    private val logTag = "YarrowSDK-Voice"

    // Prompt bookkeeping for the current route.
    private var routeID: UUID? = null
    private val preparedManeuvers = HashSet<Int>()
    private val announcedManeuvers = HashSet<Int>()

    /**
     * Set by a stop announcement: the next prompt queues behind it instead of cutting it off (a
     * turn right after the stop is announced a second or two later).
     */
    private var queuesNextPrompt = false

    // The engine, created at the first prompt that has to be spoken.
    private var engine: SpeechEngine? = null
    private var engineReady = false
    private var engineFailed = false
    private var appliedRate = DEFAULT_RATE
    private var utteranceCounter = 0

    /** Utterances queued on the engine and not finished yet. */
    private val activeUtterances = HashSet<String>()

    /** Prompts asked for before the engine was ready, in request order. */
    private val pending = ArrayList<PendingPrompt>()

    private class PendingPrompt(
        /** The prompt text, worded by the localizer of the voice that will speak it. */
        val text: (NavigationLocalizer) -> String,
        val interrupt: Boolean,
        /** Whether [onPrompt] already has the text. */
        val delivered: Boolean,
    ) {
        /** A later interrupting prompt, or a stop, came first: deliver the text, speak nothing. */
        var superseded = false
    }

    // Audio focus. Lazy: only a prompt that is actually spoken reads them.
    private var holdsFocus = false
    private val audioManager: AudioManager? by lazy {
        appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    private val focusRequest: AudioFocusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setWillPauseWhenDucked(false)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener({ change ->
                // A phone call or the assistant took the audio: the prompt is dropped (the next
                // one plays as usual).
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    holdsFocus = false
                    engine?.stop()
                }
            }, mainHandler)
            .build()
    }
    private val mainHandlerLazy = lazy(LazyThreadSafetyMode.NONE) { Handler(Looper.getMainLooper()) }
    private val mainHandler: Handler by mainHandlerLazy
    private val holdTimeout = Runnable { endPromptHold() }

    private val isSpeaking: Boolean
        get() = activeUtterances.isNotEmpty()

    // --- Public speaking ---

    /**
     * Speaks arbitrary text now, interrupting any prompt in progress (unless [interrupt] is
     * false, in which case it is queued).
     */
    @JvmOverloads
    fun speak(text: String, interrupt: Boolean = true) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        onPrompt?.invoke(trimmed)
        if (isMuted) return
        val context = appContext ?: return
        if (engine != null && engineFailed) return // no text-to-speech here: onPrompt has the text
        holdPrompt()
        if (!engineReady) {
            enqueue(PendingPrompt({ trimmed }, interrupt, delivered = true))
            ensureEngine(context)
            return
        }
        speakNow(trimmed, interrupt)
    }

    /** Stops the prompt in progress (and any waiting for the engine). */
    fun stopSpeaking() {
        for (prompt in pending) prompt.superseded = true
        if (isSpeaking) engine?.stop()
        activeUtterances.clear()
        deactivateAudioFocus()
        releasePromptHoldWhenIdle()
    }

    /**
     * Releases the text-to-speech engine (stopping any prompt). The next prompt creates a new
     * one. The navigator's own voice does this itself when a session ends.
     */
    fun shutdown() {
        stopSpeaking()
        shutdownEngine()
    }

    // --- Driven by NavigationManager ---

    /** Forgets which prompts were spoken: a new or recalculated route starts fresh. */
    internal fun reset(route: NavigationRoute) {
        routeID = route.id
        preparedManeuvers.clear()
        announcedManeuvers.clear()
        queuesNextPrompt = false
    }

    /** The first prompt of a route: the upcoming maneuver, with its distance when it is not imminent. */
    internal fun announceStart(progress: RouteProgress) {
        if (!isEnabled) return
        val upcoming = progress.upcomingManeuver ?: return
        val thresholds = thresholds(progress)
        val distance = progress.distanceToUpcomingManeuver
        if (distance <= thresholds.now && !isAnnouncedOnReaching(upcoming)) {
            announcedManeuvers += upcoming.index
            preparedManeuvers += upcoming.index
            val following = progress.followingManeuver
            request(interrupt = true) { it.spokenInstruction(upcoming, distance = null, then = following) }
        } else {
            preparedManeuvers += upcoming.index
            request(interrupt = true) { it.spokenInstruction(upcoming, distance = distance) }
        }
    }

    /** Speaks the prompt due at this progress, if any. */
    internal fun update(progress: RouteProgress) {
        if (!isEnabled || routeID != progress.route.id || !progress.location.isOnRoute) return
        val upcoming = progress.upcomingManeuver ?: return
        val distance = progress.distanceToUpcomingManeuver
        val thresholds = thresholds(progress)
        val previousPoint = progress.route.maneuver(at = upcoming.index - 1)?.distanceFromStart ?: 0.0
        val stretch = upcoming.distanceFromStart - previousPoint

        if (!isAnnouncedOnReaching(upcoming) && distance <= thresholds.now && upcoming.index !in announcedManeuvers) {
            announcedManeuvers += upcoming.index
            preparedManeuvers += upcoming.index
            val following = progress.followingManeuver
            speakPrompt { it.spokenInstruction(upcoming, distance = null, then = following) }
        } else if (distance <= thresholds.prepare && distance > thresholds.now * 1.5 &&
            stretch > thresholds.now * 2 && upcoming.index !in preparedManeuvers
        ) {
            preparedManeuvers += upcoming.index
            speakPrompt { it.spokenInstruction(upcoming, distance = distance) }
        }
    }

    /** The arrival and an intermediate stop get no "now" prompt: the navigator announces them when reached. */
    private fun isAnnouncedOnReaching(maneuver: Maneuver): Boolean =
        maneuver.kind == Maneuver.Kind.ARRIVE || maneuver.kind == Maneuver.Kind.WAYPOINT

    /** A guidance prompt: interrupts the one in progress, unless that is a stop announcement. */
    private fun speakPrompt(text: (NavigationLocalizer) -> String) {
        request(interrupt = !queuesNextPrompt, text = text)
        queuesNextPrompt = false
    }

    internal fun announceArrival() {
        if (!isEnabled) return
        request(interrupt = true) { it.arrivedPrompt }
    }

    /**
     * "Вы прибыли в промежуточную точку 2" ([number] only when the trip has several stops); the
     * trip goes on. Chained with a U-turn the route makes right there ([following]: "..., затем
     * развернитесь"), which gets no prompt of its own after that.
     */
    internal fun announceStopReached(number: Int?, following: Maneuver? = null) {
        if (!isEnabled) return
        if (following != null) {
            announcedManeuvers += following.index
            preparedManeuvers += following.index
        }
        request(interrupt = true) { it.stopReachedPrompt(number, then = following) }
        queuesNextPrompt = true
    }

    internal fun announceReroute() {
        if (!isEnabled) return
        request(interrupt = true) { it.reroutedPrompt }
    }

    /**
     * A reroute failed while the user needs one: said once per streak of failures (the navigator
     * retries silently), so a driver who can't look at the screen knows the old route no longer
     * applies.
     */
    internal fun announceRerouteFailure() {
        if (!isEnabled) return
        request(interrupt = true) { it.rerouteFailedPrompt }
    }

    /** Navigation ended: stop talking, hand the audio focus back and release the engine. */
    internal fun endSession() {
        routeID = null
        stopSpeaking()
        shutdownEngine()
    }

    // --- Timing ---

    private class Thresholds(val prepare: Double, val now: Double)

    /** Distances (m) at which the "prepare" and "now" prompts fire for the current speed. */
    private fun thresholds(progress: RouteProgress): Thresholds {
        val speed = progress.location.speed
        return when (progress.route.profile) {
            RouteProfile.CAR -> {
                val v = max(speed, 8.0) // assume >= ~30 km/h when slow
                Thresholds(prepare = clamp(v * 30, 250.0, 1000.0), now = clamp(v * 6, 50.0, 150.0))
            }
            RouteProfile.BICYCLE -> {
                val v = max(speed, 3.0)
                Thresholds(prepare = clamp(v * 25, 80.0, 250.0), now = clamp(v * 5, 20.0, 50.0))
            }
            RouteProfile.FOOT -> Thresholds(prepare = 80.0, now = 20.0)
        }
    }

    private fun clamp(value: Double, low: Double, high: Double): Double = min(max(value, low), high)

    // --- Voice selection ---

    private val preferredLanguage: NavigationLocalizer.Language
        get() = NavigationLocalizer.resolve(language ?: YarrowMaps.language)

    /**
     * The language of the voice that will speak: the preferred one, else Russian, else English,
     * whichever has an installed voice first; the preferred one when none has (or the installed
     * voices are not known yet).
     */
    private val resolvedLanguage: NavigationLocalizer.Language
        get() {
            val preferred = preferredLanguage
            if (!VoiceCatalog.isResolved) return preferred
            val candidates = linkedSetOf(preferred, NavigationLocalizer.Language.RU, NavigationLocalizer.Language.EN)
            return candidates.firstOrNull { VoiceCatalog.voiceFor(it) != null } ?: preferred
        }

    /** The localizer matching the voice that will speak (so Uzbek text is never read by a Russian voice). */
    private val promptLocalizer: NavigationLocalizer
        get() = NavigationLocalizer(resolvedLanguage)

    // --- Prompts ---

    /**
     * Every prompt of a session. Worded now when the speaking voice is known (or nothing will be
     * spoken); otherwise worded and spoken once the engine has initialised.
     */
    private fun request(interrupt: Boolean, text: (NavigationLocalizer) -> String) {
        val context = appContext
        if (VoiceCatalog.isResolved || isMuted || context == null || (engine != null && engineFailed)) {
            speak(text(promptLocalizer), interrupt)
            return
        }
        holdPrompt()
        enqueue(PendingPrompt(text, interrupt, delivered = false))
        ensureEngine(context)
    }

    private fun enqueue(prompt: PendingPrompt) {
        if (prompt.interrupt) for (earlier in pending) earlier.superseded = true
        pending += prompt
    }

    private fun speakNow(text: String, interrupt: Boolean) {
        val engine = engine ?: return
        holdPrompt()
        if (interrupt) {
            for (prompt in pending) prompt.superseded = true
            // QUEUE_FLUSH drops whatever is queued or speaking.
            activeUtterances.clear()
        }
        if (!activateAudioFocus()) {
            releasePromptHoldWhenIdle()
            return
        }
        engine.setVoice(VoiceCatalog.voiceFor(resolvedLanguage)?.name)
        if (rate != appliedRate) {
            engine.setSpeechRate(rate)
            appliedRate = rate
        }
        utteranceCounter += 1
        val id = "yarrow-voice-$utteranceCounter"
        activeUtterances += id
        engine.speak(text, if (interrupt) SpeechEngine.QUEUE_FLUSH else SpeechEngine.QUEUE_ADD, volume, id)
    }

    // --- Engine ---

    private fun ensureEngine(context: Context) {
        if (engine != null) return
        engineReady = false
        engineFailed = false
        appliedRate = DEFAULT_RATE
        lateinit var created: SpeechEngine
        // One listener per engine: a shut-down engine's late callbacks are ignored.
        val listener = object : SpeechEngine.Listener {
            override fun onInit(success: Boolean) {
                if (engine === created) engineInitialized(success)
            }

            override fun onUtteranceEnded(utteranceId: String) {
                if (engine === created) utteranceEnded(utteranceId)
            }
        }
        created = engineFactory(context, listener)
        engine = created
    }

    private fun engineInitialized(success: Boolean) {
        engineReady = success
        engineFailed = !success
        if (success) engine?.let { VoiceCatalog.resolve(it.voices) }
        if (!success) Log.e(logTag, "text-to-speech is unavailable: prompts reach onPrompt only")
        val localizer = if (success) promptLocalizer else NavigationLocalizer(preferredLanguage)
        val due = pending.toList()
        pending.clear()
        for (prompt in due) {
            val text = prompt.text(localizer).trim()
            if (text.isEmpty()) continue
            if (!prompt.delivered) onPrompt?.invoke(text)
            if (success && !prompt.superseded && !isMuted) speakNow(text, prompt.interrupt)
        }
        releasePromptHoldWhenIdle()
    }

    private fun utteranceEnded(utteranceId: String) {
        activeUtterances -= utteranceId
        if (isSpeaking) return
        deactivateAudioFocus()
        releasePromptHoldWhenIdle()
    }

    private fun shutdownEngine() {
        val current = engine ?: return
        // Prompts still waiting for the engine reach onPrompt (nothing is spoken).
        if (!engineReady && !engineFailed) engineInitialized(success = false)
        current.shutdown()
        engine = null
        engineReady = false
        engineFailed = false
        activeUtterances.clear()
        pending.clear()
        deactivateAudioFocus()
        releasePromptHoldWhenIdle()
    }

    // --- Audio focus ---

    /** Takes ducking audio focus for a prompt; `false` when it is denied (a call in progress). */
    private fun activateAudioFocus(): Boolean {
        if (!managesAudioSession || holdsFocus) return true
        val manager = audioManager ?: return true
        holdsFocus = manager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!holdsFocus) Log.e(logTag, "audio focus request failed")
        return holdsFocus
    }

    /** Hands the audio focus back once nothing is spoken or waiting: ducked audio comes back up. */
    private fun deactivateAudioFocus() {
        if (!holdsFocus || isSpeaking || pending.any { !it.superseded }) return
        holdsFocus = false
        audioManager?.abandonAudioFocusRequest(focusRequest)
    }

    // --- Prompt hold ---

    private fun holdPrompt() {
        if (promptHold.isActive) return
        promptHold.isActive = true
        // A safety release, should the engine never report the prompt finished.
        mainHandler.postDelayed(holdTimeout, PROMPT_HOLD_TIMEOUT_MS)
    }

    private fun releasePromptHoldWhenIdle() {
        if (!promptHold.isActive) return
        if (isSpeaking || pending.any { !it.superseded }) return
        endPromptHold()
    }

    private fun endPromptHold() {
        if (mainHandlerLazy.isInitialized()) mainHandler.removeCallbacks(holdTimeout)
        promptHold.isActive = false
    }

    internal companion object {
        private const val DEFAULT_RATE = 1.0f
        private const val PROMPT_HOLD_TIMEOUT_MS = 30_000L

        /** Creates the speech engine; tests replace it. */
        @Volatile
        var engineFactory: (Context, SpeechEngine.Listener) -> SpeechEngine =
            { context, listener -> TextToSpeechEngine(context, listener) }
    }
}
