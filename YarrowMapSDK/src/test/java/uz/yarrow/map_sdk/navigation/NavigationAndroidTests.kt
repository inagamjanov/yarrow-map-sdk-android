// Android-only engine behaviour: what iOS gets from the platform and Android maps onto its own
// API. The background-execution signal the host's foreground service follows, the synchronous
// observer channel the map renderer uses (published in the iOS order), muting through the
// navigator, and the device source of a navigator created without a Context.

package uz.yarrow.map_sdk.navigation

import android.content.ContextWrapper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.navigation.core.NavigationManager
import uz.yarrow.map_sdk.navigation.core.NavigationManager.LocationSource
import uz.yarrow.map_sdk.navigation.core.NavigationManager.State
import uz.yarrow.map_sdk.navigation.core.NavigationObserver
import uz.yarrow.map_sdk.navigation.core.SimulatedLocationProvider
import uz.yarrow.map_sdk.navigation.guidance.VoiceCatalog
import uz.yarrow.map_sdk.navigation.guidance.VoiceInfo
import uz.yarrow.map_sdk.navigation.models.NavigationRoute
import uz.yarrow.map_sdk.navigation.models.RouteProgress
import uz.yarrow.map_sdk.service.RoutingManager

class NavigationAndroidTests {

    private val navigators = mutableListOf<NavigationManager>()

    @Before
    fun setUp() {
        NavigationTestSupport.install()
        VoiceCatalog.reset()
        FakeSpeechEngine.reset()
    }

    @After
    fun tearDown() {
        runMain { navigators.forEach { it.stop() } }
        VoiceCatalog.reset()
    }

    private fun makeNavigator(
        source: LocationSource,
        allowsBackground: Boolean = true,
        voice: Boolean = false,
        context: android.content.Context? = null,
    ): NavigationManager = NavigationManager(
        context,
        NavigationManager.Options(
            locationSource = source, voiceGuidanceEnabled = voice,
            allowsBackgroundLocationUpdates = allowsBackground, keepsScreenOn = false,
        ),
    ).also { navigators += it }

    @Test
    fun testASimulatedDriveAsksToKeepRunningInTheBackground() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")

        val simulated = makeNavigator(LocationSource.Simulation(speedMultiplier = 2.0))
        assertFalse(simulated.needsBackgroundExecution.value)
        simulated.start(route)
        assertTrue(simulated.needsBackgroundExecution.value)
        simulated.stop()
        assertFalse(simulated.needsBackgroundExecution.value)

        // A custom SimulatedLocationProvider is still a simulation.
        val custom = makeNavigator(LocationSource.Custom(SimulatedLocationProvider(speedMultiplier = 2.0, updateInterval = 0.5)))
        custom.start(route)
        assertTrue(custom.needsBackgroundExecution.value)
        custom.stop()

        // Opted out, or a source the host owns: nothing to keep alive.
        val optedOut = makeNavigator(LocationSource.Simulation(), allowsBackground = false)
        optedOut.start(route)
        assertFalse(optedOut.needsBackgroundExecution.value)
        val manual = makeNavigator(LocationSource.Manual)
        manual.start(route)
        assertFalse(manual.needsBackgroundExecution.value)
    }

    @Test
    fun testASpokenPromptKeepsTheSessionAliveUntilItIsSaid() = runMain {
        val route = RouteFixtures.navigationRoute("route_gw")
        val navigator = makeNavigator(LocationSource.Manual, voice = true, context = ContextWrapper(null))
        navigator.start(route)
        // The start prompt waits for the engine, and the session for the prompt.
        assertTrue(navigator.needsBackgroundExecution.value)
        val engine = FakeSpeechEngine.created.single()
        engine.finishInit(
            success = true,
            voices = listOf(VoiceInfo("ru-ru-x-local", "ru-RU", 400, networkRequired = false, installed = true)),
        )
        assertEquals(1, engine.spoken.size)
        assertTrue(engine.spoken.single().text.startsWith("Через"))
        assertTrue(navigator.needsBackgroundExecution.value)
        engine.finishAll()
        assertFalse(navigator.needsBackgroundExecution.value)
    }

    @Test
    fun testObserversSeeTheTripOriginAndStopBeforeTheRoute() = runMain {
        val origin = SyntheticRoute.origin
        val stop = origin.destination(meters = 600.0, bearing = 0.0).destination(meters = 400.0, bearing = 90.0)
        val end = stop.destination(meters = 500.0, bearing = 0.0).destination(meters = 300.0, bearing = 90.0)
        val route = NavigationRoute(
            RoutingManager.merge(listOf(StretchStub.route(origin, stop), StretchStub.route(stop, end)), listOf(origin, stop, end))
        )
        val navigator = makeNavigator(LocationSource.Manual)
        val events = mutableListOf<String>()
        val observer = object : NavigationObserver {
            override fun tripOriginDidChange(origin: Coordinate?) {
                events += "origin:${origin != null}"
            }

            override fun routeDidChange(route: NavigationRoute?) {
                events += "route:${route != null}"
            }

            override fun progressDidChange(progress: RouteProgress?) {
                events += "progress:${progress != null}"
            }

            override fun stateDidChange(state: State) {
                events += "state:${state.rawValue}"
            }

            override fun nextStopDidChange(index: Int?) {
                events += "stop:$index"
            }
        }
        navigator.addObserver(observer)
        // The current values are replayed.
        assertEquals(listOf("origin:false", "route:false", "progress:false", "state:idle", "stop:null"), events)
        events.clear()

        navigator.start(route)
        assertEquals(listOf("stop:0", "origin:true", "route:true", "state:navigating", "progress:true"), events)
        events.clear()

        navigator.stop()
        assertEquals(listOf("route:false", "progress:false", "stop:null", "origin:false", "state:idle"), events)
        navigator.removeObserver(observer)
        navigator.start(route)
        assertEquals(5, events.size)
    }

    @Test
    fun testMutingThroughTheNavigator() = runMain {
        val navigator = makeNavigator(LocationSource.Manual)
        assertFalse(navigator.isVoiceMuted.value)
        navigator.setVoiceMuted(true)
        assertTrue(navigator.isVoiceMuted.value)
        assertTrue(navigator.voice.isMuted)
        navigator.start(RouteFixtures.navigationRoute("route_gw"))
        assertTrue("a new session keeps the choice", navigator.voice.isMuted)
        navigator.setVoiceMuted(false)
        assertFalse(navigator.voice.isMuted)
    }

    @Test
    fun testTheDeviceSourceNeedsAContext() = runMain {
        val navigator = makeNavigator(LocationSource.Device)
        navigator.start(RouteFixtures.navigationRoute("route_gw"))
        assertEquals(State.NAVIGATING, navigator.state.value)
        assertTrue(navigator.lastError.value is YarrowError.LocationUnavailable)
        // start(to) without `from` needs the device location too.
        try {
            navigator.start(to = SyntheticRoute.origin.destination(meters = 500.0, bearing = 0.0))
            throw AssertionError("expected LocationUnavailable")
        } catch (error: YarrowError.LocationUnavailable) {
            assertTrue(navigator.lastError.value is YarrowError.LocationUnavailable)
        }
    }
}
