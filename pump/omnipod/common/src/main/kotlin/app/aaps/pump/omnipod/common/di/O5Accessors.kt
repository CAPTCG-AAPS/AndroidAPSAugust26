package app.aaps.pump.omnipod.common.di

import app.aaps.pump.omnipod.common.bledriver.comm.O5PairingTransport
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo

@ContributesTo(AppScope::class)
interface O5Accessors {

    val o5PairingTransport: O5PairingTransport
    val o5DriverFactory: O5DriverFactory
}
