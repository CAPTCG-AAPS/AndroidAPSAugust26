package app.aaps.pump.omnipod.common.bledriver.comm.legacy

import android.bluetooth.BluetoothManager
import android.content.Context
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.ConnectException
import app.aaps.pump.omnipod.common.bledriver.comm.legacy.scan.O5PodScanner
import app.aaps.pump.omnipod.common.bledriver.comm.legacy.session.O5Connection
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5CertificateStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

@SingleIn(AppScope::class)
@Inject
class O5BleConnectionFactory(
    private val context: Context,
    private val config: Config,
    private val logger: AAPSLogger
) {

    fun discover(): String = O5PodScanner(adapter()).scan().address

    fun create(podAddress: String, certificates: O5CertificateStore): O5Connection =
        O5Connection(adapter().getRemoteDevice(podAddress), logger, config, context, certificates)

    private fun adapter() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        ?: throw ConnectException("Bluetooth not available")
}
