package app.aaps.pump.omnipod.common.bledriver.comm

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.BusyException
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.ConnectException
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.UnknownPodAddressException
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.CouldNotSendCommandException
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.FailedToConnectException
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.MessageIOException
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.NotConnectedException
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.PairingException
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.SessionEstablishmentException
import app.aaps.pump.omnipod.common.bledriver.comm.interfaces.device.BleDeviceManager
import app.aaps.pump.omnipod.common.bledriver.comm.interfaces.session.BleConnection
import app.aaps.pump.omnipod.common.bledriver.comm.legacy.O5BleConnectionFactory
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5CertificateStore
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5LTKExchanger
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5RegistrationData
import app.aaps.pump.omnipod.common.bledriver.comm.session.CommandAckError
import app.aaps.pump.omnipod.common.bledriver.comm.session.CommandReceiveError
import app.aaps.pump.omnipod.common.bledriver.comm.session.CommandReceiveSuccess
import app.aaps.pump.omnipod.common.bledriver.comm.session.CommandSendErrorConfirming
import app.aaps.pump.omnipod.common.bledriver.comm.session.CommandSendErrorSending
import app.aaps.pump.omnipod.common.bledriver.comm.session.CommandSendSuccess
import app.aaps.pump.omnipod.common.bledriver.comm.session.Connected
import app.aaps.pump.omnipod.common.bledriver.comm.session.ConnectionState
import app.aaps.pump.omnipod.common.bledriver.comm.session.ConnectionWaitCondition
import app.aaps.pump.omnipod.common.bledriver.comm.session.NotConnected
import app.aaps.pump.omnipod.common.bledriver.comm.session.Session
import app.aaps.pump.omnipod.common.bledriver.event.PodEvent
import app.aaps.pump.omnipod.common.bledriver.pod.command.aid.O5AidSetupCommands
import app.aaps.pump.omnipod.common.bledriver.pod.command.base.Command
import app.aaps.pump.omnipod.common.bledriver.pod.response.AlarmStatusResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.DefaultStatusResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.PodInfoActivationTimeResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.PodInfoTriggeredAlertsResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.Response
import app.aaps.pump.omnipod.common.bledriver.pod.response.SetUniqueIdResponse
import app.aaps.pump.omnipod.common.bledriver.pod.response.VersionResponse
import app.aaps.pump.omnipod.common.bledriver.pod.state.O5PodStateManager
import app.aaps.pump.omnipod.common.bledriver.pod.security.SecureO5RegistrationStorage
import app.aaps.pump.omnipod.common.bledriver.pod.util.P256KeyGenerator
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.core.ObservableEmitter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.reflect.KClass

/**
 * Omnipod 5 equivalent of [OmnipodDashBleManagerImpl] - parallel to it rather than a
 * modification, for the same reason [O5Connection] is parallel to [Connection]: that
 * class is coupled throughout to [app.aaps.pump.omnipod.common.bledriver.pod.state
 * .OmnipodDashPodStateManager]'s much larger state surface.
 *
 * The command/response layer itself ([Command], [Response], [PodEvent], [Session]) is
 * reused completely unmodified - it turns out to have no Dash-specific assumptions baked
 * in (see [app.aaps.pump.omnipod.common.bledriver.pod.command.base.HeaderEnabledCommand],
 * which only needs a generic `uniqueId: Int` supplied externally). Only pairing and
 * connection setup actually differ between the two pod types.
 *
 * Also restores previously-imported credentials (via [SecureO5RegistrationStorage]) into
 * [O5RegistrationData]'s in-memory registry on construction - see the `init` block below.
 */
/** Pause before the single pairing retry, giving the pod time to settle after a
 *  failed attempt and the BLE link time to drop cleanly. */
private const val RETRY_DELAY_MS = 3_000L

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class O5BleManagerImpl @Inject constructor(
    private val aapsLogger: AAPSLogger,
    private val podState: O5PodStateManager,
    private val bleConnectionFactory: O5BleConnectionFactory,
    private val bleDeviceManager: BleDeviceManager,
    private val secureO5RegistrationStorage: SecureO5RegistrationStorage,
    private val p256KeyGenerator: P256KeyGenerator
) : O5BleManager {

    init {
        // Restore any previously-imported credentials into O5RegistrationData's in-memory
        // registry before this class can be used for anything - O5BleManagerImpl must be
        // constructed before pairNewPod()/connect() can be called on it, so this guarantees
        // registration data is available by the time it's actually needed, without requiring
        // a separate app-startup hook.
        secureO5RegistrationStorage.loadAndInstallAll()
    }

    private val busy = AtomicBoolean(false)
    private var connection: BleConnection? = null

    override fun sendCommand(cmd: Command, responseType: KClass<out Response>): Observable<PodEvent> =
        Observable.create { emitter ->
            if (!busy.compareAndSet(false, true)) {
                throw BusyException()
            }
            try {
                val session = assertSessionEstablished()

                emitter.onNext(PodEvent.CommandSending(cmd))
                when (session.sendCommand(cmd)) {
                    is CommandSendErrorSending    -> {
                        emitter.tryOnError(CouldNotSendCommandException())
                        return@create
                    }

                    is CommandSendSuccess         -> {
                        emitter.onNext(PodEvent.CommandSent(cmd))
                        podState.increaseMessageSequenceNumber()
                    }

                    is CommandSendErrorConfirming -> {
                        emitter.onNext(PodEvent.CommandSendNotConfirmed(cmd))
                        podState.increaseMessageSequenceNumber()
                    }
                }
                when (val readResult = session.readAndAckResponse()) {
                    is CommandReceiveSuccess -> {
                        recordStatusIfPresent(readResult.result)
                        emitter.onNext(PodEvent.ResponseReceived(cmd, readResult.result))
                        podState.increaseMessageSequenceNumber()
                    }

                    is CommandAckError       -> {
                        recordStatusIfPresent(readResult.result)
                        emitter.onNext(PodEvent.ResponseReceived(cmd, readResult.result))
                        podState.increaseMessageSequenceNumber()
                    }

                    is CommandReceiveError   -> {
                        // Still a failed command, but record whatever pod state the reply carried
                        // first: a pod fault is delivered *as* a failed command (an alarm-status
                        // response), so dropping it here would leave the fault entirely unrecorded
                        // and O5PumpPlugin.checkPodFault() with nothing to report.
                        readResult.result?.let { recordStatusIfPresent(it) }
                        emitter.tryOnError(MessageIOException("Could not read response: $readResult"))
                        return@create
                    }
                }
                // Release the busy flag BEFORE onComplete, not only in finally. An `andThen`
                // downstream subscribes the next source synchronously inside onComplete, so a
                // chained sendCommand would still see busy=true and throw BusyException. That is
                // exactly what broke fetchStatus() and cancelBolus() - ensureConnected().andThen(...)
                // - on the first paired pod (2026-09-10). The finally below stays as a safety net.
                busy.set(false)
                emitter.onComplete()
            } catch (ex: Exception) {
                disconnect(false)
                emitter.tryOnError(ex)
            } finally {
                busy.set(false)
            }
        }

    private fun recordStatusIfPresent(response: Response) {
        when (response) {
            is VersionResponse                -> podState.updateFromVersionResponse(response)
            is DefaultStatusResponse           -> podState.updateFromDefaultStatusResponse(response)
            is AlarmStatusResponse             -> podState.updateFromAlarmStatusResponse(response)
            is SetUniqueIdResponse             -> podState.updateFromSetUniqueIdResponse(response)
            is PodInfoActivationTimeResponse   -> podState.updateFromActivationTimeResponse(response)
            is PodInfoTriggeredAlertsResponse  -> podState.updateFromTriggeredAlertsResponse(response)
            else                               -> Unit // other response types (Nak, pulse-log dumps) don't carry general status
        }
    }

    private fun assertSessionEstablished(): Session {
        val conn = assertConnected()
        return conn.session
            ?: throw NotConnectedException("Missing session")
    }

    override fun getStatus(): ConnectionState =
        connection?.connectionState() ?: NotConnected

    // used for sync connections
    override fun connect(timeoutMs: Long): Observable<PodEvent> =
        connect(ConnectionWaitCondition(timeoutMs = timeoutMs))

    // used for async connections
    override fun connect(stopConnectionLatch: CountDownLatch): Observable<PodEvent> =
        connect(ConnectionWaitCondition(stopConnection = stopConnectionLatch))

    private fun connect(connectionWaitCond: ConnectionWaitCondition): Observable<PodEvent> = Observable
        .create { emitter ->
            if (!busy.compareAndSet(false, true)) {
                throw BusyException()
            }
            var rediscoveredAddress: String? = null
            try {
                emitter.onNext(PodEvent.BluetoothConnecting)

                val podAddress = podState.bluetoothAddress
                    ?: throw FailedToConnectException("Missing bluetoothAddress, activate the pod first")

                if (!bleDeviceManager.isBluetoothAvailable()) {
                    throw ConnectException("Bluetooth not available")
                }

                val conn = try {
                    connection ?: connectionForExistingPod(podAddress)
                } catch (ex: UnknownPodAddressException) {
                    if (podState.ltk == null || connectionWaitCond.stopConnection?.count == 0L) throw ex
                    val controllerId = podState.controllerId ?: throw ex
                    emitter.onNext(PodEvent.Scanning)
                    val found = bleConnectionFactory.discoverPaired(controllerId)
                    if (connectionWaitCond.stopConnection?.count == 0L) throw ConnectException("stopConnecting called")
                    rediscoveredAddress = found
                    connectionForExistingPod(found)
                }
                connection = conn
                if (conn.connectionState() is Connected && conn.session != null) {
                    emitter.onNext(PodEvent.AlreadyConnected(podAddress))
                    // See sendCommand(): release before onComplete so a chained call can run.
                    busy.set(false)
                    emitter.onComplete()
                    return@create
                }

                conn.connect(connectionWaitCond)

                emitter.onNext(PodEvent.BluetoothConnected(rediscoveredAddress ?: podAddress))
                emitter.onNext(PodEvent.EstablishingSession)
                establishSession(1.toByte())
                rediscoveredAddress?.let { podState.bluetoothAddress = it }
                emitter.onNext(PodEvent.Connected)

                // See sendCommand(): release before onComplete so a chained call can run.
                busy.set(false)
                emitter.onComplete()
            } catch (ex: Exception) {
                disconnect(rediscoveredAddress != null)
                if (rediscoveredAddress != null) connection = null
                emitter.tryOnError(ex)
            } finally {
                busy.set(false)
            }
        }

    private fun establishSession(msgSeq: Byte) {
        val conn = assertConnected()
        val ltk = assertPaired()
        val ids = assertIdentity()

        val eapSqn = podState.increaseEapAkaSequenceNumber()
        var newSqn = conn.establishSession(ltk, msgSeq, ids, eapSqn)

        if (newSqn != null) {
            aapsLogger.info(LTag.PUMPBTCOMM, "Updating O5 EAP SQN to: $newSqn")
            podState.eapAkaSequenceNumber = newSqn.toLong()
            newSqn = conn.establishSession(ltk, msgSeq, ids, podState.increaseEapAkaSequenceNumber())
            if (newSqn != null) {
                throw SessionEstablishmentException("Received resynchronization SQN for the second time (O5)")
            }
        }
        podState.successfulConnections++
        podState.commitEapAkaSequenceNumber()
    }

    private fun assertPaired(): ByteArray =
        podState.ltk ?: throw FailedToConnectException("Missing LTK, activate the O5 pod first")

    private fun assertIdentity(): Ids {
        val controllerId = podState.controllerId
            ?: throw FailedToConnectException("Missing controllerId, activate the O5 pod first")
        val podId = podState.podId
            ?: throw FailedToConnectException("Missing podId, activate the O5 pod first")
        return Ids(Id.fromLong(controllerId), Id.fromLong(podId))
    }

    private fun connectionForExistingPod(address: String): BleConnection =
        bleConnectionFactory.create(
            address,
            podState.controllerId ?: throw FailedToConnectException("Missing Omnipod 5 controller ID")
        )

    private fun assertConnected(): BleConnection =
        connection ?: throw FailedToConnectException("connection lost (O5)")

    override fun pairNewPod(): Observable<PodEvent> = Observable.create { emitter ->
        if (!busy.compareAndSet(false, true)) {
            throw BusyException()
        }
        try {
            // A new activation must look for the pod that is actually here. A saved address is
            // only kept once the pod is paired (it has an LTK) - before that it can belong to an
            // earlier pod that failed to pair and was never discarded. pairNewPodAttempt() only
            // scans when no address is saved, so without this it would keep trying to reach a
            // pod that no longer exists: on 2026-09-10 every attempt went to the pod from the
            // 10 August failure and timed out with GATT status 147. The retry below still
            // reuses the address that this activation's own scan finds.
            if (podState.ltk == null && podState.bluetoothAddress != null) {
                aapsLogger.info(LTag.PUMPBTCOMM, "Forgetting saved O5 address ${podState.bluetoothAddress} of an unpaired pod - scanning instead")
                podState.bluetoothAddress = null
            }
            // One retry. A pairing attempt that fails partway can leave the pod having already
            // accepted an id, so the second attempt reuses the podId recorded below rather than
            // starting over - see the id resolution in [pairNewPodAttempt]. Only retry when we
            // actually have a podId to resume from and the pod is still usable; otherwise a
            // second attempt just wastes time on a pod that is not going to answer.
            var lastError: Exception? = null
            for (attempt in 0..1) {
                try {
                    pairNewPodAttempt(emitter)
                    emitter.onComplete()
                    return@create
                } catch (ex: Exception) {
                    lastError = ex
                    disconnect(true)
                    if (attempt == 0 && podState.podId != null && !podState.isPodKaput) {
                        Thread.sleep(RETRY_DELAY_MS)
                    } else {
                        break
                    }
                }
            }
            throw requireNotNull(lastError)
        } catch (ex: Exception) {
            aapsLogger.error(LTag.PUMPBTCOMM, "O5 pod activation failed", ex)
            disconnect(true)
            emitter.tryOnError(ex)
        } finally {
            busy.set(false)
        }
    }

    private fun pairNewPodAttempt(emitter: ObservableEmitter<PodEvent>) {
        // Already has an LTK: the pod is paired, so reconnect and bring the session up rather
        // than trying to pair it again.
        if (podState.ltk != null) {
            emitter.onNext(PodEvent.AlreadyPaired)
            val podAddress = podState.bluetoothAddress
                ?: throw FailedToConnectException("Missing bluetoothAddress, activate the pod first")
            emitter.onNext(PodEvent.BluetoothConnecting)
            val conn = connectionForExistingPod(podAddress)
            connection = conn
            conn.connect(ConnectionWaitCondition(timeoutMs = BleConnection.DEFAULT_CONNECT_TIMEOUT_MS))
            emitter.onNext(PodEvent.BluetoothConnected(podAddress))
            establishSession(podState.msgSequenceNumber)
            emitter.onNext(PodEvent.Connected)
            return
        }
        aapsLogger.info(LTag.PUMPBTCOMM, "Starting new O5 pod activation")

        // Prefer the controller id already in state, so a retry keeps the identity the pod has
        // seen - but only if the certificate store still holds it.
        val controllerId = podState.controllerId
            ?.takeIf(O5RegistrationData::contains)
            ?: O5RegistrationData.pickControllerId
        if (controllerId == 0L) {
            throw PairingException(
                "No O5 registration data available - cannot pair an Omnipod 5 pod without " +
                    "real Insulet-issued controller credentials (see O5RegistrationData)"
            )
        }
        val certStore = O5CertificateStore(aapsLogger, p256KeyGenerator, controllerId)

        val podAddress = podState.bluetoothAddress ?: run {
            emitter.onNext(PodEvent.Scanning)
            bleConnectionFactory.discover().also { podState.bluetoothAddress = it }
        }

        // The pod's real id is not known before pairing, so it has to be predicted. Resume the
        // one already in state when it belongs to this controller, else the next id in the
        // rotation left behind by a previous pod, else the first id for this controller. Getting
        // this wrong on a retry means addressing a pod that has already moved on.
        val podIdLong = podState.podId
            ?.takeIf { podState.controllerId == controllerId }
            ?: podState.nextPodId
                ?.takeIf {
                    O5IdRotation.controllerIdForPodId(it) == O5IdRotation.controllerIdForPodId(controllerId)
                }
            ?: O5IdRotation.firstPodId(controllerId)
        podState.controllerId = controllerId
        podState.podId = podIdLong
        podState.nextPodId = null

        emitter.onNext(PodEvent.BluetoothConnecting)
        // Pass the id we picked, so the 'hello' handshake announces the same controller id the
        // pairing messages below use.
        val conn = bleConnectionFactory.create(podAddress, certStore)
        connection = conn
        conn.connect(ConnectionWaitCondition(timeoutMs = BleConnection.DEFAULT_CONNECT_TIMEOUT_MS))
        emitter.onNext(PodEvent.BluetoothConnected(podAddress))

        emitter.onNext(PodEvent.Pairing)
        val mIO = conn.msgIO ?: throw ConnectException("Connection lost")

        val myId = Id.fromLong(certStore.controllerId)
        val podId = Id.fromLong(podIdLong)

        val ltkExchanger = O5LTKExchanger(aapsLogger, mIO, certStore, myId, podId)
        val pairResult = ltkExchanger.o5NegotiateLTK()
        emitter.onNext(PodEvent.Paired(podId))

        podState.updateFromPairing(certStore.controllerId, podId.toLong(), pairResult)

        emitter.onNext(PodEvent.EstablishingSession)
        establishSession(pairResult.msgSeq)
        podState.successfulConnections++
        emitter.onNext(PodEvent.Connected)
    }

    override fun sendAidSetupCommands(): Completable = Completable.fromAction {
        if (!busy.compareAndSet(false, true)) {
            throw BusyException()
        }
        try {
            val session = assertSessionEstablished()
            O5AidSetupCommands.send(session)
        } catch (ex: Exception) {
            disconnect(false)
            throw ex
        } finally {
            busy.set(false)
        }
    }

    override fun disconnect(closeGatt: Boolean) {
        connection?.disconnect(closeGatt)
            ?: aapsLogger.info(LTag.PUMPBTCOMM, "Trying to disconnect a null O5 connection")
    }

    override fun removeBond() {
        val address = podState.bluetoothAddress
        if (address == null) {
            aapsLogger.error(LTag.PUMPBTCOMM, "removeBond (O5): MAC address not found")
            return
        }
        bleDeviceManager.removeBondIfPresent(address)
    }
}
