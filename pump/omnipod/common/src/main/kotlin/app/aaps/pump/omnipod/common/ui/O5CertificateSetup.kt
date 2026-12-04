package app.aaps.pump.omnipod.common.ui

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.ComposeScreenContent
import app.aaps.core.ui.compose.configuration.PumpSetupScreen
import app.aaps.pump.omnipod.common.R
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject

@ContributesIntoSet(AppScope::class, binding = dev.zacsweers.metro.binding<PumpSetupScreen>())
@Inject
class O5CertificateSetup : PumpSetupScreen {
    override val key = "omnipod_5_certificate_store"
    override val title = TextRef.AndroidRes(R.string.omnipod_5_certificate_store_setup)
    override val content = ComposeScreenContent { onBack -> O5CertificateStoreScreen(onBack) }
}
