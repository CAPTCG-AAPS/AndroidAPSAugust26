package app.aaps.pump.omnipod.common.bledriver.comm.legacy.scan

import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.ParcelUuid
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.ScanException
import app.aaps.pump.omnipod.common.bledriver.comm.exceptions.ScanFailFoundTooManyException
import app.aaps.pump.omnipod.common.bledriver.comm.interfaces.scan.BleDiscoveredDevice
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Discover an unpaired Omnipod 5 without changing the Dash scan path. */
class O5PodScanner(private val bluetoothAdapter: BluetoothAdapter) {

    fun scan(): BleDiscoveredDevice =
        scan(O5Advertisement.unpairedServiceUuid, "No unpaired Omnipod 5 was found", O5Advertisement::isPairable)

    fun scanPaired(controllerId: Long): BleDiscoveredDevice =
        scan(O5Advertisement.serviceUuid(controllerId), "The paired Omnipod 5 was not found") {
            O5Advertisement.matchesController(it, controllerId)
        }

    private fun scan(serviceUuid: UUID, notFound: String, matchesPod: (List<UUID>) -> Boolean): BleDiscoveredDevice {
        val scanner = bluetoothAdapter.bluetoothLeScanner ?: throw ScanException("Bluetooth scanner unavailable")
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(serviceUuid)).build()
        val settings = ScanSettings.Builder().setLegacy(false).setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val matches = ConcurrentHashMap<String, BleDiscoveredDevice>()
        val error = AtomicInteger()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val uuids = result.scanRecord?.serviceUuids.orEmpty().map { it.uuid }
                if (matchesPod(uuids)) {
                    val address = result.device.address
                    matches[address] = Match(address)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                error.set(errorCode)
            }
        }
        scanner.startScan(listOf(filter), settings, callback)
        try {
            Thread.sleep(SCAN_DURATION_MS)
        } finally {
            scanner.stopScan(callback)
        }
        error.get().takeIf { it != 0 }?.let { throw ScanException(it) }
        val devices = matches.values.toList()
        if (devices.isEmpty()) throw ScanException(notFound)
        if (devices.size > 1) throw ScanFailFoundTooManyException(devices)
        return devices.single()
    }

    private data class Match(override val address: String) : BleDiscoveredDevice

    private companion object {
        const val SCAN_DURATION_MS = 5_000L
    }
}
