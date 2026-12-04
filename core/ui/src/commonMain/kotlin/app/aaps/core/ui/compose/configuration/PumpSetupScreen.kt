package app.aaps.core.ui.compose.configuration

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.ComposeScreenContent

/** Pump setup that is available independently of the selected driver. */
interface PumpSetupScreen {
    val key: String
    val title: TextRef
    val content: ComposeScreenContent
}
