package app.aaps.plugins.configuration.configBuilder

import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.alerts.EatReminder
import app.aaps.core.interfaces.alerts.EatReminderState
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.configuration.InitProgress
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.nsclient.NSClientRepository
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.pump.PumpWithConcentration
import app.aaps.core.interfaces.pump.VirtualPump
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventConfigBuilderChange
import app.aaps.core.interfaces.scenes.ActiveSceneSnapshot
import app.aaps.core.interfaces.scenes.ActiveSceneSync
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.interfaces.source.CgmSecondSensor
import app.aaps.core.interfaces.source.CgmSensorState
import app.aaps.core.interfaces.source.CgmWarmup
import app.aaps.core.interfaces.source.NSClientSource
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.SyncChannel
import app.aaps.core.keys.interfaces.SyncDirection
import app.aaps.core.nssdk.localmodel.configuration.NSActiveScene
import app.aaps.core.nssdk.localmodel.configuration.NSEatReminder
import app.aaps.core.nssdk.localmodel.configuration.NSRunningConfiguration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Guards the cold/hot settings-doc split: applying the cold config doc must never touch the
 * active-scene state, because the cold doc carries no `activeScene` and the apply used to clear
 * it unconditionally. Only the hot doc ([RunningConfigurationImpl.applyHot]) owns scene state.
 */
internal class RunningConfigurationImplTest {

    @Mock private lateinit var activePlugin: ActivePlugin
    @Mock private lateinit var activeSceneSync: ActiveSceneSync
    @Mock private lateinit var preferences: Preferences
    @Mock private lateinit var aapsLogger: AAPSLogger
    @Mock private lateinit var config: Config
    @Mock private lateinit var pumpSync: PumpSync
    @Mock private lateinit var notificationManager: NotificationManager
    @Mock private lateinit var nsClientRepository: NSClientRepository
    @Mock private lateinit var constraintsChecker: ConstraintsChecker
    @Mock private lateinit var eatReminder: EatReminder
    @Mock private lateinit var rxBus: RxBus
    @Mock private lateinit var nsClientSource: NSClientSource

    private val eatReminderState = MutableStateFlow<EatReminderState?>(null)

    private lateinit var sut: RunningConfigurationImpl

    @BeforeEach
    fun setUp() {
        MockitoAnnotations.openMocks(this)
        whenever(config.AAPSCLIENT).thenReturn(true)
        whenever(eatReminder.state).thenReturn(eatReminderState)
        sut = RunningConfigurationImpl(
            activePlugin, activeSceneSync,
            preferences, aapsLogger, config, pumpSync, notificationManager, nsClientRepository, constraintsChecker, eatReminder,
            rxBus, nsClientSource
        )
    }

    /** Empty cold doc — nothing to apply, and crucially the active scene and the eat timer are left alone. */
    @Test
    fun applyColdEmptyDoesNotTouchActiveScene() {
        sut.applyCold(NSRunningConfiguration())
        verify(activeSceneSync, never()).applyActiveScene(anyOrNull())
        verify(eatReminder, never()).applyRemote(anyOrNull())
    }

    /** The master's "time to eat" timer rides the hot doc, so a client can show its bar. */
    @Test
    fun theHotDocCarriesTheEatReminder() {
        eatReminderState.value = EatReminderState(startedAt = 1_000L, endsAt = 1_201_000L, durationMs = 1_200_000L)

        val wire = sut.hotConfiguration()["eatReminder"]?.jsonObject

        assertEquals(JsonPrimitive(1_000L), wire?.get("startedAt"))
        assertEquals(JsonPrimitive(1_201_000L), wire?.get("endsAt"))
        assertEquals(JsonPrimitive(1_200_000L), wire?.get("durationMs"))
    }

    @Test
    fun theHotDocHasNoEatReminderWithoutATimer() {
        assertNull(sut.hotConfiguration()["eatReminder"])
    }

    /** A change of the timer publishes the hot doc, like a scene change. */
    @Test
    fun theEatReminderIsAHotKey() {
        assertTrue(StringNonKey.EatReminder in sut.hotKeys())
    }

    @Test
    fun applyHotTakesTheTimerOfTheMaster() {
        sut.applyHot(NSRunningConfiguration(eatReminder = NSEatReminder(startedAt = 1_000L, endsAt = 1_201_000L, durationMs = 1_200_000L)))
        verify(eatReminder).applyRemote(eq(EatReminderState(startedAt = 1_000L, endsAt = 1_201_000L, durationMs = 1_200_000L)))
    }

    // -- the BG alarm silences given for every phone (ALARMS.md, step 2f) -------------------------------

    private val silences = """[{"source":"bg","key":"low","raisedAt":1,"until":2,"sentAt":1}]"""

    /** The master's list of shared silences rides the hot doc, and a change of it publishes the doc. */
    @Test
    fun theHotDocCarriesTheSharedSilences() {
        whenever(preferences.get(StringNonKey.AlertSharedSilences)).thenReturn(silences)

        assertEquals(Json.parseToJsonElement(silences), sut.hotConfiguration()["alertSilences"])
        assertTrue(StringNonKey.AlertSharedSilences in sut.hotKeys())
    }

    @Test
    fun theHotDocHasNoSilencesWhenThereAreNone() {
        whenever(preferences.get(StringNonKey.AlertSharedSilences)).thenReturn("[]")

        assertNull(sut.hotConfiguration()["alertSilences"])
    }

    /** A client keeps the master's list as it is; the BG alarms check each silence again. None in the doc: none. */
    @Test
    fun applyHotKeepsTheMastersSilences() {
        sut.applyHot(NSRunningConfiguration(alertSilences = Json.parseToJsonElement(silences).jsonArray))
        verify(preferences).put(StringNonKey.AlertSharedSilences, Json.parseToJsonElement(silences).toString())

        sut.applyHot(NSRunningConfiguration())
        verify(preferences).put(StringNonKey.AlertSharedSilences, "[]")
    }

    // -- what the BG source tells about its sensors ----------------------------------------------------

    private class SourceWithSensors(state: CgmSensorState) : BgSource {

        override val sensorState = MutableStateFlow(state)
    }

    private val preSoak = CgmSecondSensor(
        phase = CgmSecondSensor.Phase.SETTLING, startedAtMs = 1_000L, readyAtMs = 43_201_000L, readings = 3,
        lastValueMgdl = 101.0, lastValueAtMs = 900_000L, switchedByUser = true
    )

    /** The names are part of the message between two phones that can have different versions. */
    @Test
    fun theHotDocCarriesTheSensorState() {
        val source = SourceWithSensors(CgmSensorState(CgmWarmup(endsAtMs = 1_801_000L, totalMs = 1_800_000L, saidBySensor = true), 5_000L, preSoak))
        whenever(activePlugin.activeBgSource).thenReturn(source)

        val expected = """{
            "warmup":{"endsAtMs":1801000,"totalMs":1800000,"saidBySensor":false},
            "problemSinceMs":5000,
            "secondSensor":{"phase":"SETTLING","startedAtMs":1000,"readyAtMs":43201000,"readings":3,"lastValueMgdl":101.0,"lastValueAtMs":900000,"switchedByUser":true}
        }"""
        assertEquals(Json.parseToJsonElement(expected), sut.hotConfiguration()["sensorState"])
    }

    @Test
    fun theHotDocHasNoSensorStateWhenThereIsNothingToTell() {
        assertNull(sut.hotConfiguration()["sensorState"])
        val source = SourceWithSensors(CgmSensorState())
        whenever(activePlugin.activeBgSource).thenReturn(source)
        assertNull(sut.hotConfiguration()["sensorState"])
    }

    /** From the master's source, through the text of the doc, to the client's source. */
    @Test
    fun aClientShowsTheSensorStateOfTheMaster() {
        val state = CgmSensorState(warmup = CgmWarmup(endsAtMs = null, totalMs = null, saidBySensor = true), secondSensor = preSoak)
        val source = SourceWithSensors(state)
        whenever(activePlugin.activeBgSource).thenReturn(source)
        val doc = sut.hotConfiguration().toString()

        sut.applyHot(Json.decodeFromString(NSRunningConfiguration.serializer(), doc))

        verify(nsClientSource).showMasterSensorState(state)
    }

    /** Nothing in the doc: the master has nothing to tell, or it is an older one. The rows on the client go away. */
    @Test
    fun applyHotWithoutASensorStateClearsIt() {
        val reported = CgmSensorState(problemSinceMs = 5_000L)
        sut.applyHot(NSRunningConfiguration(sensorState = Json.parseToJsonElement("""{"problemSinceMs":5000}""").jsonObject))
        verify(nsClientSource).showMasterSensorState(reported)

        val olderMasterDoc = """{"eatReminder":{"startedAt":1000,"endsAt":121000,"durationMs":120000}}"""
        sut.applyHot(Json.decodeFromString(NSRunningConfiguration.serializer(), olderMasterDoc))
        verify(nsClientSource).showMasterSensorState(CgmSensorState())
        verify(eatReminder).applyRemote(EatReminderState(startedAt = 1_000L, endsAt = 121_000L, durationMs = 120_000L))
    }

    @Test
    fun applyHotTakesAStateWithANewFieldAndShowsNothingForOneItCannotRead() {
        sut.applyHot(NSRunningConfiguration(sensorState = Json.parseToJsonElement("""{"problemSinceMs":5000,"later":1}""").jsonObject))
        verify(nsClientSource).showMasterSensorState(CgmSensorState(problemSinceMs = 5_000L))

        sut.applyHot(NSRunningConfiguration(sensorState = Json.parseToJsonElement("""{"secondSensor":{"phase":"LATER","switchedByUser":true}}""").jsonObject))
        verify(nsClientSource).showMasterSensorState(CgmSensorState())
    }

    /** Each change counts once, a new pre-soak value alone waits, and another BG source is followed from then on. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aChangeOfTheSensorStateIsAHotChange() = runTest {
        val sourceSwitches = MutableSharedFlow<EventConfigBuilderChange>()
        whenever(rxBus.toFlow(EventConfigBuilderChange::class)).thenReturn(sourceSwitches)
        whenever(config.initProgressFlow).thenReturn(MutableStateFlow(InitProgress(done = true)))
        val first = SourceWithSensors(CgmSensorState(secondSensor = preSoak))
        whenever(activePlugin.activeBgSource).thenReturn(first)
        sut.hotConfiguration()
        var changes = 0
        // As the publisher does it: each change builds a new doc
        sut.hotChanges().onEach { changes++; sut.hotConfiguration() }.launchIn(backgroundScope)
        runCurrent()
        assertEquals(0, changes)

        first.sensorState.value = CgmSensorState(secondSensor = preSoak.copy(readings = 4, lastValueAtMs = 1_200_000L))
        runCurrent()
        assertEquals(0, changes)
        first.sensorState.value = CgmSensorState(secondSensor = preSoak.copy(readings = 5, lastValueAtMs = 1_800_000L))
        runCurrent()
        assertEquals(1, changes)
        first.sensorState.value = CgmSensorState()
        runCurrent()
        assertEquals(2, changes)

        val second = SourceWithSensors(CgmSensorState())
        whenever(activePlugin.activeBgSource).thenReturn(second)
        sourceSwitches.emit(EventConfigBuilderChange())
        runCurrent()
        assertEquals(2, changes)
        second.sensorState.value = CgmSensorState(problemSinceMs = 5_000L)
        runCurrent()
        assertEquals(3, changes)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun switchingAwayFromAReportingSourceRemovesItsSensorState() = runTest {
        val switches = MutableSharedFlow<EventConfigBuilderChange>()
        whenever(rxBus.toFlow(EventConfigBuilderChange::class)).thenReturn(switches)
        whenever(config.initProgressFlow).thenReturn(MutableStateFlow(InitProgress(done = true)))
        val previous = SourceWithSensors(CgmSensorState(problemSinceMs = 5_000L))
        whenever(activePlugin.activeBgSource).thenReturn(previous)
        assertNotNull(sut.hotConfiguration()["sensorState"])
        val updates = mutableListOf<JsonObject>()
        sut.hotChanges().onEach { updates += sut.hotConfiguration() }.launchIn(backgroundScope)
        runCurrent()

        whenever(activePlugin.activeBgSource).thenReturn(SourceWithSensors(CgmSensorState()))
        switches.emit(EventConfigBuilderChange())
        runCurrent()
        assertNull(updates.single()["sensorState"])

        previous.sensorState.value = CgmSensorState(warmup = CgmWarmup(null, null, true))
        runCurrent()
        assertEquals(1, updates.size)
    }

    /** The publisher starts while the plugins are still being loaded, and the start sends no EventConfigBuilderChange. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theSourceIsFollowedWhenItIsSelectedAfterThePublisherStarted() = runTest {
        whenever(rxBus.toFlow(EventConfigBuilderChange::class)).thenReturn(MutableSharedFlow())
        val start = MutableStateFlow(InitProgress())
        whenever(config.initProgressFlow).thenReturn(start)
        sut.hotConfiguration()
        var changes = 0
        sut.hotChanges().onEach { changes++; sut.hotConfiguration() }.launchIn(backgroundScope)
        runCurrent()

        val source = SourceWithSensors(CgmSensorState())
        whenever(activePlugin.activeBgSource).thenReturn(source)
        start.value = InitProgress(done = true)
        runCurrent()
        assertEquals(0, changes)
        source.sensorState.value = CgmSensorState(problemSinceMs = 5_000L)
        runCurrent()
        assertEquals(1, changes)
    }

    /** The doc at the start takes seconds to upload, and only then the publisher begins to follow the changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aChangeBetweenTheFirstDocAndTheFollowingIsNotLost() = runTest {
        whenever(rxBus.toFlow(EventConfigBuilderChange::class)).thenReturn(MutableSharedFlow())
        whenever(config.initProgressFlow).thenReturn(MutableStateFlow(InitProgress(done = true)))
        val source = SourceWithSensors(CgmSensorState())
        whenever(activePlugin.activeBgSource).thenReturn(source)
        sut.hotConfiguration()
        source.sensorState.value = CgmSensorState(problemSinceMs = 5_000L)

        var changes = 0
        sut.hotChanges().onEach { changes++; sut.hotConfiguration() }.launchIn(backgroundScope)
        runCurrent()

        assertEquals(1, changes)
    }

    /** The first doc goes out when Nightscout is connected, and it carries the state. Nothing is sent before it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun thereIsNoHotChangeBeforeTheFirstDoc() = runTest {
        whenever(rxBus.toFlow(EventConfigBuilderChange::class)).thenReturn(MutableSharedFlow())
        whenever(config.initProgressFlow).thenReturn(MutableStateFlow(InitProgress(done = true)))
        val source = SourceWithSensors(CgmSensorState(problemSinceMs = 5_000L))
        whenever(activePlugin.activeBgSource).thenReturn(source)
        var changes = 0
        sut.hotChanges().onEach { changes++ }.launchIn(backgroundScope)
        runCurrent()

        assertEquals(0, changes)
    }

    /** No timer in the hot doc ends the client's copy: the master stopped it, or an older master has none. */
    @Test
    fun applyHotWithoutATimerEndsTheCopy() {
        sut.applyHot(NSRunningConfiguration())
        verify(eatReminder).applyRemote(isNull())
    }

    /**
     * Scene *definitions* now ride the cold `syncedPrefs` block (StringNonKey.SceneDefinitions, Bidirectional).
     * Adopting them must NOT clear the running scene — definitions (cold) and active-scene state (hot) are
     * independent; SceneRepository.scenesFlow reloads from the key.
     */
    @Test
    fun applyColdWithSceneDefinitionsDoesNotTouchActiveScene() {
        whenever(preferences.get(StringNonKey.SceneDefinitions.key)).thenReturn(StringNonKey.SceneDefinitions)
        sut.applyCold(NSRunningConfiguration(syncedPrefs = mapOf(StringNonKey.SceneDefinitions.key to "[]")))
        verify(preferences).putRemote(StringNonKey.SceneDefinitions, "[]", 0L)
        verify(activeSceneSync, never()).applyActiveScene(anyOrNull())
    }

    /** The hot doc owns scene state: a null activeScene clears it (master-side dismissal propagates). */
    @Test
    fun applyHotWithNullActiveSceneClearsIt() {
        sut.applyHot(NSRunningConfiguration(activeScene = null))
        verify(activeSceneSync, times(1)).applyActiveScene(isNull())
    }

    /**
     * Whether autosens is used is worked out from cold settings, so it goes in the cold doc. In the hot doc, which is
     * sent only when the scene changes, switching autosens off on the master did not reach the client.
     */
    @Test
    fun theColdDocCarriesWhetherAutosensIsUsedAndTheHotDocDoesNot() {
        val pump = mock<PumpWithConcentration>()
        whenever(config.appInitialized).thenReturn(true)
        whenever(config.VERSION_NAME).thenReturn("3.4.0")
        whenever(activePlugin.activePump).thenReturn(pump)
        whenever(pump.isInitialized()).thenReturn(true)
        whenever(pump.model()).thenReturn(PumpType.GENERIC_AAPS)
        val autosens = mock<Constraint<Boolean>>().also { whenever(it.value()).thenReturn(false) }
        whenever(constraintsChecker.isAutosensModeEnabled()).thenReturn(autosens)

        assertEquals(JsonPrimitive(false), sut.configuration()["usedAutosensOnMainPhone"])
        assertNull(sut.hotConfiguration()["usedAutosensOnMainPhone"])
    }

    @Test
    fun applyColdPutsWhetherAutosensIsUsedOnTheMaster() {
        sut.applyCold(NSRunningConfiguration(usedAutosensOnMainPhone = false))
        verify(preferences).put(eq(BooleanNonKey.AutosensUsedOnMainPhone), eq(false))
    }

    /** The hot doc applies a present scene snapshot. */
    @Test
    fun applyHotWithActiveSceneAppliesSnapshot() {
        val scene = NSActiveScene(sceneId = "scene-1", activatedAt = 1_000L, durationMs = 60_000L, lifecycle = "ACTIVE")
        sut.applyHot(NSRunningConfiguration(activeScene = scene))
        verify(activeSceneSync).applyActiveScene(
            eq(ActiveSceneSnapshot(sceneId = "scene-1", activatedAt = 1_000L, durationMs = 60_000L))
        )
    }

    /**
     * The skipped follow-up is said on the banner and nowhere else, so a client that does not carry the
     * reason over would show an ended scene with no word about the scene that never started.
     */
    @Test
    fun theReasonAFollowUpDidNotStartTravelsToTheClient() {
        whenever(activeSceneSync.activeSceneSnapshot()).thenReturn(
            ActiveSceneSnapshot(sceneId = "scene-1", activatedAt = 1_000L, durationMs = 60_000L, chainSkipReason = "the next scene is disabled")
        )

        val wire = sut.hotConfiguration()["activeScene"]?.jsonObject
        assertEquals(JsonPrimitive("the next scene is disabled"), wire?.get("chainSkipReason"))

        sut.applyHot(NSRunningConfiguration(activeScene = NSActiveScene(sceneId = "scene-1", activatedAt = 1_000L, durationMs = 60_000L, chainSkipReason = "the next scene is disabled")))
        verify(activeSceneSync).applyActiveScene(
            eq(ActiveSceneSnapshot(sceneId = "scene-1", activatedAt = 1_000L, durationMs = 60_000L, chainSkipReason = "the next scene is disabled"))
        )
    }

    /**
     * A String cold-channel key carried in the cold doc's `syncedPrefs` (e.g. AutomationEvents, which
     * moved onto the generic channel) must be adopted via `putRemote` — master-wins, version floored to
     * 0, no client→master echo — not a plain `put`. Guards the downlink apply path at the config layer.
     */
    @Test
    fun applyColdSyncedPrefsAdoptsStringColdKeyViaPutRemote() {
        val json = """[{"id":"x","title":"from-master"}]"""
        whenever(preferences.get(StringNonKey.AutomationEvents.key)).thenReturn(StringNonKey.AutomationEvents)
        sut.applyCold(NSRunningConfiguration(syncedPrefs = mapOf(StringNonKey.AutomationEvents.key to json)))
        verify(preferences).putRemote(StringNonKey.AutomationEvents, json, 0L)
    }

    /**
     * Plugin settings ride ONLY the generic cold `syncedPrefs` block now (flagged `SyncSpec(Cold, Bidirectional)`
     * — the legacy `apsConfiguration`/`sensitivityConfiguration`/`safetyConfiguration` sub-docs were deleted).
     * Representative guard that a plugin-settings key is flagged for the cold path, and that — carried in
     * `syncedPrefs` — it is adopted on the client via `putRemote` (master-wins, version floored).
     */
    @Test
    fun applyColdSyncedPrefsAdoptsPluginSettingDoubleViaPutRemote() {
        assertEquals(SyncChannel.Cold, DoubleKey.AutosensMin.sync?.channel)
        assertEquals(SyncDirection.Bidirectional, DoubleKey.AutosensMin.sync?.direction)
        whenever(preferences.get(DoubleKey.AutosensMin.key)).thenReturn(DoubleKey.AutosensMin)
        sut.applyCold(NSRunningConfiguration(syncedPrefs = mapOf(DoubleKey.AutosensMin.key to "0.85")))
        verify(preferences).putRemote(DoubleKey.AutosensMin, 0.85, 0L)
    }

    /**
     * The master's computed `isFakingTempsByExtendedBoluses` rides the cold doc; the client mirrors it READ-ONLY onto
     * its VirtualPump.fakeDataDetected. A `true` propagates.
     */
    @Test
    fun applyColdMirrorsFakingTrueOntoVirtualPump() {
        val pump = mock<Pump>(extraInterfaces = arrayOf(VirtualPump::class))
        whenever(activePlugin.activePumpInternal).thenReturn(pump)
        sut.applyCold(NSRunningConfiguration(isFakingTempsByExtendedBoluses = true))
        verify(pump as VirtualPump).fakeDataDetected = true
    }

    /** Mirror is verbatim, not one-way: `false` propagates too (the master turning the mode off reaches the client). */
    @Test
    fun applyColdMirrorsFakingFalseOntoVirtualPump() {
        val pump = mock<Pump>(extraInterfaces = arrayOf(VirtualPump::class))
        whenever(activePlugin.activePumpInternal).thenReturn(pump)
        sut.applyCold(NSRunningConfiguration(isFakingTempsByExtendedBoluses = false))
        verify(pump as VirtualPump).fakeDataDetected = false
    }

    /** Older master omits the field (null) → the client's flag is left untouched (no write). */
    @Test
    fun applyColdNullFakingLeavesVirtualPumpUntouched() {
        val pump = mock<Pump>(extraInterfaces = arrayOf(VirtualPump::class))
        whenever(activePlugin.activePumpInternal).thenReturn(pump)
        sut.applyCold(NSRunningConfiguration())
        verify(pump as VirtualPump, never()).fakeDataDetected = any()
    }

    /**
     * The pump type of the master goes into the driver's own description. Through the concentration wrapper
     * it would go into a copy when the insulin is not U100, and be lost.
     */
    @Test
    fun applyColdPutsThePumpTypeOfTheMasterIntoTheDriversOwnDescription() {
        val description = PumpDescription()
        val driver = mock<Pump>()
        whenever(driver.pumpDescription).thenReturn(description)
        whenever(activePlugin.activePumpInternal).thenReturn(driver)
        whenever(preferences.get(StringKey.VirtualPumpType)).thenReturn("Generic AAPS")

        sut.applyCold(NSRunningConfiguration(pump = "Accu-Chek Combo"))

        assertEquals(PumpType.ACCU_CHEK_COMBO, description.pumpType)
        verify(activePlugin, never()).activePump
    }

    /**
     * Pre-init guard: before init completes no pump is selected, and activePump.isInitialized() would throw
     * "No pump selected" (PluginStore.activePumpInternal). configuration() must short-circuit to an empty doc
     * without touching the pump — RunningConfigurationPublisher then skips the empty payload and retries.
     */
    @Test
    fun configurationBeforeAppInitializedReturnsEmptyWithoutTouchingPump() {
        whenever(config.appInitialized).thenReturn(false)
        val result = sut.configuration()
        assertEquals(0, result.size)
        verify(activePlugin, never()).activePump
    }

    private fun pumpThatIsInitialized(initialized: Boolean): PumpWithConcentration {
        val pump = mock<PumpWithConcentration>()
        whenever(config.appInitialized).thenReturn(true)
        whenever(config.VERSION_NAME).thenReturn("4.0.0")
        whenever(activePlugin.activePump).thenReturn(pump)
        whenever(pump.isInitialized()).thenReturn(initialized)
        whenever(pump.model()).thenReturn(PumpType.GENERIC_AAPS)
        val autosens = mock<Constraint<Boolean>>().also { whenever(it.value()).thenReturn(false) }
        whenever(constraintsChecker.isAutosensModeEnabled()).thenReturn(autosens)
        return pump
    }

    /**
     * A pod change, or a pump not paired yet, must not stop the doc. The client-control switch travels in `syncedPrefs`:
     * without it a client shows a master that is online as offline, or says that client control is off.
     */
    @Test
    fun aPumpThatIsNotInitializedLeavesOutOnlyWhatComesFromThePump() {
        pumpThatIsInitialized(false)

        val doc = sut.configuration()

        assertTrue("syncedPrefs" in doc)
        assertEquals(JsonPrimitive("4.0.0"), doc["version"])
        assertEquals(JsonPrimitive(false), doc["usedAutosensOnMainPhone"])
        assertNull(doc["pump"])
        assertNull(doc["isFakingTempsByExtendedBoluses"])
    }

    @Test
    fun anInitializedPumpSendsItsTypeAndFakingFlag() {
        val pump = pumpThatIsInitialized(true)
        whenever(pump.isFakingTempsByExtendedBoluses).thenReturn(true)

        val doc = sut.configuration()

        assertEquals(JsonPrimitive(PumpType.GENERIC_AAPS.description), doc["pump"])
        assertEquals(JsonPrimitive(true), doc["isFakingTempsByExtendedBoluses"])
    }
}
