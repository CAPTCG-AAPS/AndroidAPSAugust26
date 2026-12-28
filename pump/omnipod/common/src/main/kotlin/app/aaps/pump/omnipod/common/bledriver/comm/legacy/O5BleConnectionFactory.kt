package app.aaps.pump.omnipod.common.bledriver.comm.legacy

import android.bluetooth.BluetoothManager
import android.content.Context
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.ConnectException
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.UnknownPodAddressException
import app.aaps.pump.omnipod.common.bledriver.comm.interfaces.session.BleConnection
import app.aaps.pump.omnipod.common.bledriver.comm.legacy.scan.O5PodScanner
import app.aaps.pump.omnipod.common.bledriver.comm.legacy.session.O5Connection
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5CertificateStore
import app.aaps.pump.omnipod.common.bledriver.pod.util.P256KeyGenerator
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

@SingleIn(AppScope::class)
@Inject
class O5BleConnectionFactory(
    private val context: Context,
    private val config: Config,
    private val logger: AAPSLogger,
    private val p256: P256KeyGenerator
) {

    fun discover(): String = O5PodScanner(adapter()).scan().address

    fun discoverPaired(controllerId: Long): String = O5PodScanner(adapter()).scanPaired(controllerId).address

    fun create(podAddress: String, controllerId: Long): BleConnection =
        create(podAddress, O5CertificateStore(logger, p256, controllerId))

    fun create(podAddress: String, certificates: O5CertificateStore): BleConnection {
        val adapter = adapter()
        val device = try {
            adapter.getRemoteDevice(podAddress)
        } catch (_: IllegalArgumentException) {
            throw UnknownPodAddressException()
        }
        return O5Connection(device, logger, config, context, certificates)
    }

    private fun adapter() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        ?: throw ConnectException("Bluetooth not available")
}
