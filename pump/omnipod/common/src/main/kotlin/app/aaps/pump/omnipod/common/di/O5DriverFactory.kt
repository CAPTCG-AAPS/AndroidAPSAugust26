package app.aaps.pump.omnipod.common.di

import app.aaps.pump.omnipod.common.O5PumpPlugin
import app.aaps.pump.omnipod.common.bledriver.comm.O5BleManagerImpl
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5PodTrust
import app.aaps.pump.omnipod.common.ui.wizard.compose.O5OmnipodWizardViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** Creates the pump and its activation wizard with the same BLE manager and pod trust policy. */
@Inject
@SingleIn(AppScope::class)
class O5DriverFactory(
    private val bleManagerFactory: O5BleManagerImpl.Factory,
    private val wizardFactory: O5OmnipodWizardViewModel.Factory,
    private val pumpFactory: O5PumpPlugin.Factory
) {
    fun create(podTrust: O5PodTrust): O5PumpPlugin {
        val manager = bleManagerFactory.create(podTrust)
        return pumpFactory.create(manager) { wizardFactory.create(manager) }
    }
}