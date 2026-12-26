package app.aaps.pump.omnipod.common.bledriver.comm.legacy

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.ConnectException
import app.aaps.pump.omnipod.common.bledriver.comm.interfaces.device.BleDeviceManager
import app.aaps.pump.omnipod.common.bledriver.comm.interfaces.scan.PodScanner
import dev.zacsweers.metro.Inject
import app.aaps.pump.omnipod.common.bledriver.comm.legacy.scan.PodScanner as LegacyPodScanner

@Inject
class LegacyBleDeviceManager(
    private val context: Context,
    private val aapsLogger: AAPSLogger
) : BleDeviceManager {

    private val bluetoothAdapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager?)?.adapter

    override fun removeBondIfPresent(podAddress: String) {
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM ||
                ActivityCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            val adapter = bluetoothAdapter
            if (adapter == null) {
                aapsLogger.error(LTag.PUMPBTCOMM, "removeBond: Bluetooth not available, MAC address not found")
                return
            }
            val device = adapter.getRemoteDevice(podAddress)
            if (device.bondState == BluetoothDevice.BOND_NONE) return
            val removeBondMethod = device.javaClass.getMethod("removeBond")
            val result = removeBondMethod.invoke(device)
            aapsLogger.debug(LTag.PUMPBTCOMM, "Remove bond resulted $result")
        } catch (t: Throwable) {
            aapsLogger.error(LTag.PUMPBTCOMM, "Unpairing device with address $podAddress failed with error $t")
        }
    }

    override fun isBluetoothAvailable(): Boolean = bluetoothAdapter != null

    override fun createPodScanner(): PodScanner {
        val adapter = bluetoothAdapter ?: throw ConnectException("Bluetooth not available")
        return LegacyPodScanner(aapsLogger, adapter)
    }
}
