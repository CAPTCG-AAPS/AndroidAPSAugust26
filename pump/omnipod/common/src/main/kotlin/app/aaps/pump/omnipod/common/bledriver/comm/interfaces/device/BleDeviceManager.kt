package app.aaps.pump.omnipod.common.bledriver.comm.interfaces.device

import app.aaps.pump.omnipod.common.bledriver.comm.interfaces.scan.PodScanner

/**
 * Abstraction for BLE device access and bonding.
 * Implemented by Bluetooth library-specific adapters.
 */
interface BleDeviceManager {

    /** Remove a legacy bond when the pod is removed. */
    fun removeBondIfPresent(podAddress: String)

    /**
     * Check if Bluetooth adapter is available.
     */
    fun isBluetoothAvailable(): Boolean

    /**
     * Create a PodScanner for discovering pods.
     */
    fun createPodScanner(): PodScanner
}
