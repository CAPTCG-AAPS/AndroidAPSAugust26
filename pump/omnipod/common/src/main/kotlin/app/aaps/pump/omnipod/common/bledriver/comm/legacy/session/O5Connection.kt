package app.aaps.pump.omnipod.common.bledriver.comm.legacy.session

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.content.Context
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.utils.extensions.connectGattCompat
import app.aaps.pump.omnipod.common.bledriver.comm.Ids
import app.aaps.pump.omnipod.common.bledriver.comm.endecrypt.EnDecrypt
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.ConnectException
import app.aaps.pump.omnipod.common.bledriver.comm.interfaces.io.BleSendSuccess
import app.aaps.pump.omnipod.common.bledriver.comm.interfaces.io.CharacteristicType
import app.aaps.pump.omnipod.common.bledriver.comm.legacy.io.CmdBleIO
import app.aaps.pump.omnipod.common.bledriver.comm.message.MessageIO
import app.aaps.pump.omnipod.common.bledriver.comm.message.MessagePacket
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5CertificateStore
import app.aaps.pump.omnipod.common.bledriver.comm.session.Session
import app.aaps.pump.omnipod.common.bledriver.comm.session.SessionKeys

class O5Connection(
    podDevice: BluetoothDevice,
    aapsLogger: AAPSLogger,
    config: Config,
    context: Context,
    private val certificates: O5CertificateStore
) : SharedBleConnection(podDevice, aapsLogger, config, context) {

    override val connectionName = "Omnipod 5"
    override val dataCharacteristicType = CharacteristicType.O5_DATA

    override fun recordConnectionAttempt() = Unit
    override fun updateConnectionState(state: LifecycleState) = Unit

    override fun connectGatt(): BluetoothGatt? =
        podDevice.connectGattCompat(context, false, bleCommCallbacks, BluetoothDevice.TRANSPORT_LE)

    override fun prepareGatt(gatt: BluetoothGatt) {
        bleCommCallbacks.beginMtuRequest()
        if (!gatt.requestMtu(REQUESTED_MTU)) throw ConnectException("Omnipod 5 MTU request failed")
        val mtu = bleCommCallbacks.awaitMtu(MTU_TIMEOUT_MS)
        if (mtu == null || mtu < MIN_REQUIRED_MTU) {
            throw ConnectException("Omnipod 5 could not negotiate its required Bluetooth MTU")
        }
    }

    override fun parsePacket(bytes: ByteArray): MessagePacket = MessagePacket.parseOmnipod5(bytes)

    override fun hello(cmdBleIO: CmdBleIO) {
        if (cmdBleIO.hello(certificates.controllerId.toInt()) !is BleSendSuccess) {
            throw ConnectException("Omnipod 5 BLE hello failed")
        }
    }

    override fun createSession(messageIO: MessageIO, ids: Ids, keys: SessionKeys, enDecrypt: EnDecrypt): Session =
        Session(aapsLogger, messageIO, ids, keys, enDecrypt, commandSigner = certificates)

    private companion object {
        const val REQUESTED_MTU = 512
        const val MIN_REQUIRED_MTU = 247
        const val MTU_TIMEOUT_MS = 5_000L
    }
}
