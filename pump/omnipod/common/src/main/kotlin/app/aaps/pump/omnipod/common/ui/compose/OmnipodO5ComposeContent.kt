package app.aaps.pump.omnipod.common.ui.compose

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.MutableCreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import app.aaps.core.ui.compose.LocalMetroViewModelFactory
import app.aaps.core.ui.compose.platformMetroViewModelFactory
import app.aaps.pump.omnipod.common.bledriver.comm.O5BleManager
import app.aaps.core.ui.compose.metroViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.interfaces.protection.ProtectionCheck
import app.aaps.core.interfaces.pump.BlePreCheck
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.dialogs.OkCancelDialog
import app.aaps.core.ui.compose.dialogs.OkDialog
import app.aaps.core.ui.compose.pump.BlePreCheckHost
import app.aaps.core.ui.compose.pump.KeepScreenOnEffect
import app.aaps.core.ui.compose.pump.PumpOverviewScreen
import app.aaps.pump.omnipod.common.R
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5RegistrationData
import app.aaps.pump.omnipod.common.ui.O5CredentialImportScreen
import app.aaps.pump.omnipod.common.ui.O5CredentialImportViewModel
import app.aaps.pump.omnipod.common.ui.wizard.compose.ActivationType
import app.aaps.pump.omnipod.common.ui.wizard.compose.O5OmnipodWizardViewModel
import app.aaps.pump.omnipod.common.ui.wizard.compose.OmnipodOverviewEvent
import app.aaps.pump.omnipod.common.ui.wizard.compose.OmnipodWizardScreen

/**
 * O5's plugin-settings entry composable - the `.composeContent {}` render target for
 * [app.aaps.pump.omnipod.common.O5PumpPlugin]. Mirrors
 * [app.aaps.pump.omnipod.dash.ui.compose.OmnipodDashComposeContent]'s overview/wizard
 * toggle, but with a credentials screen in place of Dash's pod-history screen (O5 has no
 * history feature) - the overview is always shown first; "Activate Pod" routes to
 * [O5CredentialImportScreen] first only if no registration credentials are installed yet
 * (matches the confirmed UX choice - no auto-gating the whole screen).
 */
class OmnipodO5ComposeContent(
    private val pluginName: String,
    private val protectionCheck: ProtectionCheck,
    private val blePreCheck: BlePreCheck,
    private val rh: ResourceHelper,
    private val bleManager: O5BleManager
) : ComposablePluginContent {

    @Composable
    override fun Render(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onSettings: (() -> Unit)?
    ) {
        val overviewViewModel: O5OverviewViewModel = metroViewModel()
        val context = LocalContext.current

        var showWizard by remember { mutableStateOf(false) }
        var showCredentials by remember { mutableStateOf(false) }
        var wizardActivationType by remember { mutableStateOf<ActivationType?>(null) }
        var isDeactivation by remember { mutableStateOf(false) }

        var showDialog by remember { mutableStateOf(false) }
        var dialogTitle by remember { mutableStateOf("") }
        var dialogMessage by remember { mutableStateOf("") }
        var showDiscardConfirm by remember { mutableStateOf(false) }
        var showErrorDialog by remember { mutableStateOf(false) }
        var errorTitle by remember { mutableStateOf("") }
        var errorMessage by remember { mutableStateOf("") }

        val overviewNavIcon: @Composable () -> Unit = {
            IconButton(onClick = onNavigateBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(app.aaps.core.ui.R.string.back))
            }
        }
        val settingsAction: @Composable RowScope.() -> Unit = {
            IconButton(onClick = { showCredentials = true }) {
                Icon(Icons.Filled.Settings, contentDescription = stringResource(app.aaps.core.ui.R.string.settings))
            }
        }

        LaunchedEffect(showWizard, showCredentials) {
            if (!showWizard && !showCredentials) {
                setToolbarConfig(ToolbarConfig(title = pluginName, navigationIcon = overviewNavIcon, actions = settingsAction))
            }
        }

        LaunchedEffect(overviewViewModel) {
            overviewViewModel.events.collect { event ->
                when (event) {
                    is OmnipodOverviewEvent.StartActivation         -> {
                        if (O5RegistrationData.pickControllerId == 0L) {
                            showCredentials = true
                        } else {
                            wizardActivationType = event.activationType
                            isDeactivation = false
                            showWizard = true
                        }
                    }

                    is OmnipodOverviewEvent.StartDeactivation       -> {
                        isDeactivation = true
                        showWizard = true
                    }

                    is OmnipodOverviewEvent.ShowHistory             -> Unit // O5 has no history feature

                    is OmnipodOverviewEvent.ShowDialog              -> {
                        dialogTitle = event.title
                        dialogMessage = event.message
                        showDialog = true
                    }

                    is OmnipodOverviewEvent.ConfirmDiscardPod       -> {
                        dialogTitle = event.title
                        dialogMessage = event.message
                        showDiscardConfirm = true
                    }
                    is OmnipodOverviewEvent.ShowErrorDialog         -> {
                        errorTitle = event.title
                        errorMessage = event.message
                        showErrorDialog = true
                    }

                    is OmnipodOverviewEvent.StartActivity           -> context.startActivity(event.intent)
                    is OmnipodOverviewEvent.ShowRileyLinkPairWizard -> Unit // Not applicable for O5
                    is OmnipodOverviewEvent.ShowRileyLinkStats      -> Unit // Not applicable for O5
                    is OmnipodOverviewEvent.ShowSnackbar            -> Unit // Not used by O5
                }
            }
        }

        if (showDialog) {
            OkDialog(title = dialogTitle, message = dialogMessage, onDismiss = { showDialog = false })
        }
        if (showErrorDialog) {
            OkDialog(title = errorTitle, message = errorMessage, onDismiss = { showErrorDialog = false })
        }
        if (showDiscardConfirm) {
            OkCancelDialog(
                title = dialogTitle,
                message = dialogMessage,
                onConfirm = {
                    showDiscardConfirm = false
                    overviewViewModel.confirmDiscardPod()
                },
                onDismiss = { showDiscardConfirm = false }
            )
        }

        when {
            showWizard      -> {
                KeepScreenOnEffect()
                BlePreCheckHost(blePreCheck = blePreCheck, onFailed = { showWizard = false })

                val wizardExtras = remember(bleManager) {
                    MutableCreationExtras().apply { set(O5OmnipodWizardViewModel.BleManagerKey, bleManager) }
                }
                val wizardViewModel: O5OmnipodWizardViewModel = viewModel(
                    factory = LocalMetroViewModelFactory.current ?: platformMetroViewModelFactory(),
                    extras = wizardExtras
                )
                val wizardReady by wizardViewModel.ready.collectAsStateWithLifecycle()
                LaunchedEffect(wizardReady, isDeactivation, wizardActivationType) {
                    if (!wizardReady) return@LaunchedEffect
                    if (isDeactivation) {
                        wizardViewModel.initializeDeactivation()
                    } else {
                        wizardActivationType?.let { wizardViewModel.initializeActivation(it) }
                    }
                }

                OmnipodWizardScreen(
                    viewModel = wizardViewModel,
                    onFinish = { showWizard = false },
                    setToolbarConfig = setToolbarConfig
                )
            }

            showCredentials -> {
                LaunchedEffect(Unit) {
                    setToolbarConfig(
                        ToolbarConfig(
                            title = rh.gs(R.string.omnipod_5_name),
                            navigationIcon = {
                                IconButton(onClick = { showCredentials = false }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(app.aaps.core.ui.R.string.back))
                                }
                            },
                            actions = {}
                        )
                    )
                }
                val credentialViewModel: O5CredentialImportViewModel = metroViewModel()
                O5CredentialImportScreen(viewModel = credentialViewModel)
            }

            else            -> {
                val uiState by overviewViewModel.uiState.collectAsStateWithLifecycle()
                PumpOverviewScreen(state = uiState, customContent = { PodImage() })
            }
        }
    }
}
