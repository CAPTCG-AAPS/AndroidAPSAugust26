package app.aaps.pump.omnipod.common.bledriver.comm

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.ConnectException
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.PairingException
import app.aaps.pump.omnipod.common.bledriver.comm.interfaces.session.BleConnection
import app.aaps.pump.omnipod.common.bledriver.comm.legacy.O5BleConnectionFactory
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5CertificateStore
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5LTKExchanger
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5PodTrust
import app.aaps.pump.omnipod.common.bledriver.comm.pair.PairResult
import app.aaps.pump.omnipod.common.bledriver.comm.session.ConnectionWaitCondition
import app.aaps.pump.omnipod.common.bledriver.comm.session.EapSqn
import app.aaps.pump.omnipod.common.bledriver.pod.util.P256KeyGenerator
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** Runs unpaired-pod discovery, authenticated key exchange, and EAP session establishment. */
@SingleIn(AppScope::class)
@Inject
class O5PairingTransport(
    private val factory: O5BleConnectionFactory,
    private val p256: P256KeyGenerator,
    private val logger: AAPSLogger
) {

    data class PairedConnection(
        val address: String,
        val ids: Ids,
        val pairing: PairResult,
        val eapSequence: Long,
        val connection: BleConnection
    )

    /** Persists the authenticated pairing before EAP so a session failure can be retried. */
    fun pair(
        controllerId: Long,
        podTrust: O5PodTrust,
        savePairing: (address: String, ids: Ids, pairing: PairResult) -> Unit,
        saveSessionSequence: (Long) -> Unit
    ): PairedConnection {
        val certificates = O5CertificateStore(logger, p256, controllerId)
        val controller = Id.fromLong(controllerId)
        val ids = Ids(controller, controller.increment())
        val address = factory.discover()
        val connection = factory.create(address, certificates)
        var ready = false
        try {
            connection.connect(ConnectionWaitCondition(timeoutMs = BleConnection.DEFAULT_CONNECT_TIMEOUT_MS))
            val messages = connection.msgIO ?: throw ConnectException("Omnipod 5 connection lost before pairing")
            val pairing = O5LTKExchanger(logger, messages, certificates, ids.myId, ids.podId, podTrust).o5NegotiateLTK()
            savePairing(address, ids, pairing)
            var sequence = EapSqn(1)
            val resynchronized = connection.establishSession(pairing.ltk, pairing.msgSeq, ids, sequence.value)
            if (resynchronized != null) {
                sequence = resynchronized.increment()
                if (connection.establishSession(pairing.ltk, pairing.msgSeq, ids, sequence.value) != null) {
                    throw PairingException("Omnipod 5 requested EAP resynchronization twice")
                }
            }
            if (connection.session == null) throw PairingException("Omnipod 5 session was not established")
            saveSessionSequence(sequence.toLong())
            ready = true
            return PairedConnection(address, ids, pairing, sequence.toLong(), connection)
        } finally {
            if (!ready) runCatching { connection.disconnect(closeGatt = true) }
        }
    }
}
