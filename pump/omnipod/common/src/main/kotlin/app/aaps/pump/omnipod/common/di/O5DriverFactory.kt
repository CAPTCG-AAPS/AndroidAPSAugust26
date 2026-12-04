package app.aaps.pump.omnipod.common.di

import app.aaps.pump.omnipod.common.O5PumpPlugin
import app.aaps.pump.omnipod.common.bledriver.comm.O5BleManagerImpl
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5PodTrust
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** Creates the pump and its activation wizard with the same BLE manager and pod trust policy. */
@Inject
@SingleIn(AppScope::class)
class O5DriverFactory(
    private val bleManagerFactory: O5BleManagerImpl.Factory,
    private val pumpFactory: O5PumpPlugin.Factory
) {
    fun create(podTrust: O5PodTrust): O5PumpPlugin = pumpFactory.create(bleManagerFactory.create(podTrust))
}