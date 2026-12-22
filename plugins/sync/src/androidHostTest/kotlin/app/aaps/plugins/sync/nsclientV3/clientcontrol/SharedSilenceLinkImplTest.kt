package app.aaps.plugins.sync.nsclientV3.clientcontrol

import app.aaps.core.interfaces.alerts.AlertSeverity
import app.aaps.core.interfaces.alerts.AlertStage
import app.aaps.core.interfaces.alerts.BgAlert
import app.aaps.core.interfaces.alerts.SharedSilence
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.nsclient.NSClientRepository
import app.aaps.core.interfaces.scenes.ClientControlSendResult
import app.aaps.core.interfaces.sync.NsClient
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.nssdk.localmodel.clientcontrol.ClientControlMessage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever

/** How a Dismiss on a client gets to the master when one of the two has no network (found on two phones, 2026-12-17). */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedSilenceLinkImplTest {

    @Mock lateinit var config: Config
    @Mock lateinit var preferences: Preferences
    @Mock lateinit var pairingRepository: ClientPairingRepository
    @Mock lateinit var authorizedRepository: AuthorizedClientsRepository
    @Mock lateinit var publisher: ClientControlPublisher
    @Mock lateinit var nsClient: NsClient
    @Mock lateinit var nsClientRepository: NSClientRepository
    @Mock lateinit var dateUtil: DateUtil
    @Mock lateinit var aapsLogger: AAPSLogger

    /** The master's list, as its status doc brought it to this client. */
    private val masterList = MutableStateFlow("[]")
    private val masterReachable = MutableStateFlow(true)

    /** What each send gives. */
    private var result: ClientControlSendResult = ClientControlSendResult.Success
    private val sent = mutableListOf<ClientControlMessage>()

    @BeforeEach
    fun setup() {
        MockitoAnnotations.openMocks(this)
        whenever(config.AAPSCLIENT).thenReturn(true)
        whenever(preferences.observe(StringNonKey.AlertSharedSilences)).thenReturn(masterList)
        whenever(nsClient.masterReachable).thenReturn(masterReachable)
        whenever(authorizedRepository.observe()).thenReturn(flowOf(emptyList()))
    }

    private suspend fun TestScope.link(): SharedSilenceLinkImpl {
        whenever(dateUtil.now()).thenAnswer { NOW + testScheduler.currentTime }
        whenever(publisher.publish(any())).thenAnswer {
            sent += it.getArgument<ClientControlMessage>(0)
            result
        }
        return SharedSilenceLinkImpl(
            config, preferences, pairingRepository, authorizedRepository, { publisher }, { nsClient }, nsClientRepository, dateUtil, aapsLogger, backgroundScope
        )
    }

    private fun dismissed(minutes: Int = 30, sentAt: Long = NOW) =
        SharedSilence(BgAlert.SOURCE, "low", raisedAt = NOW - 1_000L, until = sentAt + minutes * 60_000L, sentAt = sentAt)

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun TestScope.setReachable(reachable: Boolean) {
        masterReachable.value = reachable
        pass(SETTLED_MS)
    }

    @Test
    fun aDismissalThatTheMasterTookIsSentOnce() = runTest {
        val silence = dismissed()
        link().send(silence)
        pass(2_000)
        masterList.value = SharedSilence.toJson(listOf(silence))
        runCurrent()

        setReachable(false)
        setReachable(true)
        pass(60 * 60_000L)

        assertThat(sent).hasSize(1)
    }

    @Test
    fun offlineDismissReachesTheMasterAndItsSharedListAfterReconnect() = runTest {
        masterReachable.value = false
        result = ClientControlSendResult.PublishFailed("no network")
        val silence = dismissed()
        link().send(silence)
        pass(5 * 60_000L)
        val inVain = sent.size

        result = ClientControlSendResult.Success
        setReachable(true)

        assertThat(sent).hasSize(inVain + 1)
        val message = sent.last() as ClientControlMessage.AlertSilence
        val received = SharedSilence(message.source, message.key, message.until, message.sentAt, raisedAt = message.raisedAt)
        assertThat(received).isEqualTo(silence)
        masterList.value = SharedSilence.toJson(SharedSilence.merge(emptyList(), received, NOW + testScheduler.currentTime))
        assertThat(SharedSilence.parse(masterList.value)).containsExactly(silence)
        pass(5 * 60_000L)
        assertThat(sent).hasSize(inVain + 1)
    }

    @Test
    fun aLegacyRelayThatDiscardsTheStageDoesNotSettleTheRetry() = runTest {
        val stage = AlertStage(AlertSeverity.CRITICAL, low = AlertStage.Depth(6000, 930))
        val dismissal = dismissed().copy(key = "glucose", stage = stage)
        masterReachable.value = false
        result = ClientControlSendResult.PublishFailed("offline")
        link().send(dismissal)
        pass(5_000)
        assertThat(sent).hasSize(1)

        result = ClientControlSendResult.Success
        setReachable(true)
        val retried = sent.last() as ClientControlMessage.AlertSilence
        assertThat(retried.raisedAt).isEqualTo(dismissal.raisedAt)
        assertThat(Json.decodeFromJsonElement(AlertStage.serializer(), checkNotNull(retried.stage))).isEqualTo(stage)

        masterList.value = SharedSilence.toJson(listOf(dismissal.copy(stage = null)))
        val before = sent.size
        pass(30_000)
        assertThat(sent.size).isGreaterThan(before)

        masterList.value = SharedSilence.toJson(listOf(dismissal))
        runCurrent()
        val confirmed = sent.size
        pass(120_000)
        assertThat(sent).hasSize(confirmed)
    }

    /** The WebSocket may live through a short gap, so the master never counts as out of reach. */
    @Test
    fun aFailedSendIsTriedAgainAlsoWhenTheMasterStaysInReach() = runTest {
        result = ClientControlSendResult.PublishFailed("timeout")
        link().send(dismissed())
        pass(9_000)
        assertThat(sent).hasSize(1)

        result = ClientControlSendResult.Success
        pass(2_000)

        assertThat(sent).hasSize(2)
    }

    @Test
    fun withoutNetworkItIsNotTriedAllTheTime() = runTest {
        masterReachable.value = false
        result = ClientControlSendResult.PublishFailed("no network")

        link().send(dismissed(minutes = 60))
        pass(60 * 60_000L)

        assertThat(sent.size).isIn(20..40)
    }

    /**
     * Nightscout took it, but the master's WebSocket was down and the master never reads what it missed. It counts as out of
     * reach only after 9 minutes, so a shorter gap must not need that.
     */
    @Test
    fun itIsSentUntilTheMasterHasItAlsoWhenNightscoutTookIt() = runTest {
        val silence = dismissed()
        link().send(silence)
        pass(7 * 60_000L)
        // The master is back: the next one comes within 2 minutes
        val missed = sent.size
        pass(2 * 60_000L)
        assertThat(sent.size).isGreaterThan(missed)

        masterList.value = SharedSilence.toJson(listOf(silence))
        runCurrent()
        val arrived = sent.size
        pass(20 * 60_000L)

        assertThat(sent).hasSize(arrived)
    }

    /** With nobody listening the flow starts with "out of reach" and corrects itself at once. */
    @Test
    fun theFirstMomentOfTheReachableFlowDoesNotSendItTwice() = runTest {
        masterReachable.value = false
        link().send(dismissed())
        pass(100)
        masterReachable.value = true

        pass(8_000)

        assertThat(sent).hasSize(1)
    }

    @Test
    fun aDismissalThatIsOverIsNotSentAnyMore() = runTest {
        masterReachable.value = false
        result = ClientControlSendResult.PublishFailed("no network")
        link().send(dismissed(minutes = 15))
        pass(16 * 60_000L)
        val inVain = sent.size

        setReachable(true)
        pass(10 * 60_000L)

        assertThat(sent).hasSize(inVain)
    }

    @Test
    fun aNewerDismissalTakesThePlaceOfTheOneThatWaits() = runTest {
        masterReachable.value = false
        result = ClientControlSendResult.PublishFailed("no network")
        val sut = link()
        sut.send(dismissed())
        pass(60_000L)
        val newer = dismissed(sentAt = NOW + 60_000L)
        sut.send(newer)
        pass(SETTLED_MS)
        sent.clear()

        setReachable(true)

        assertThat(sent.map { (it as ClientControlMessage.AlertSilence).sentAt }.distinct()).containsExactly(newer.sentAt)
    }

    @Test
    fun withoutAPairingItIsNotTriedAgain() = runTest {
        result = ClientControlSendResult.NotPaired

        link().send(dismissed())
        pass(30 * 60_000L)

        assertThat(sent).hasSize(1)
    }

    @Test
    fun theMasterSendsNothing() = runTest {
        whenever(config.AAPSCLIENT).thenReturn(false)

        link().send(dismissed())
        pass(60_000L)

        assertThat(sent).isEmpty()
    }

    private companion object {

        const val NOW = 1_700_000_000_000L

        /** Long enough for the link to believe that the master is in or out of reach. */
        const val SETTLED_MS = 1_500L
    }
}
