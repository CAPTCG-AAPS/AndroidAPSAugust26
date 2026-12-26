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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.aaps.core.interfaces.protection.ProtectionCheck
import app.aaps.core.interfaces.protection.ProtectionResult
import app.aaps.core.interfaces.pump.BlePreCheck
import app.aaps.core.interfaces.pump.PendingPatchChange
import app.aaps.pump.omnipod.common.ui.wizard.compose.OmnipodWizardStep
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.dialogs.OkCancelDialog
import app.aaps.core.ui.compose.dialogs.OkDialog
import app.aaps.core.ui.compose.pump.BlePreCheckHost
import app.aaps.core.ui.compose.pump.KeepScreenOnEffect
import app.aaps.core.ui.compose.pump.PumpOverviewScreen
import app.aaps.core.ui.compose.pump.PumpOverviewUiState
import app.aaps.pump.omnipod.common.ui.wizard.compose.ActivationType
import app.aaps.pump.omnipod.common.ui.wizard.compose.OmnipodOverviewEvent
import app.aaps.pump.omnipod.common.ui.wizard.compose.OmnipodWizardScreen
import app.aaps.pump.omnipod.common.ui.wizard.compose.OmnipodWizardViewModel
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import app.aaps.core.ui.R as CoreUiR

/** Shared overview and wizard host for BLE pods only. */
@Composable
fun OmnipodComposeHost(
    pluginName: String,
    blePreCheck: BlePreCheck,
    protectionCheck: ProtectionCheck,
    pendingPatchChange: PendingPatchChange,
    patchChangeEvent: () -> OmnipodOverviewEvent,
    setToolbarConfig: (ToolbarConfig) -> Unit,
    onNavigateBack: () -> Unit,
    onSettings: (() -> Unit)?,
    overviewState: StateFlow<PumpOverviewUiState>,
    overviewEvents: SharedFlow<OmnipodOverviewEvent>,
    wizardViewModel: @Composable () -> OmnipodWizardViewModel,
    onConfirmDiscardPod: () -> Unit,
    activationNeedsExtraContent: () -> Boolean = { false },
    historyContent: (@Composable (onBack: () -> Unit) -> Unit)? = null
) {
    val context = LocalContext.current
    var showWizard by remember { mutableStateOf(false) }
    var showExtraContent by remember { mutableStateOf(false) }
    var wizardActivationType by remember { mutableStateOf<ActivationType?>(null) }
    var isDeactivation by remember { mutableStateOf(false) }
    var showDialog by remember { mutableStateOf(false) }
    var dialogTitle by remember { mutableStateOf("") }
    var dialogMessage by remember { mutableStateOf("") }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    var showErrorDialog by remember { mutableStateOf(false) }
    var errorTitle by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf("") }
    var changingPatch by remember { mutableStateOf(false) }
    var nextActivation by remember { mutableStateOf<OmnipodOverviewEvent.StartActivation?>(null) }

    fun startActivation(event: OmnipodOverviewEvent.StartActivation) {
        if (activationNeedsExtraContent()) {
            showExtraContent = true
        } else {
            wizardActivationType = event.activationType
            isDeactivation = false
            showWizard = true
        }
    }

    fun startDeactivation() {
        isDeactivation = true
        showWizard = true
    }

    fun withBolusProtection(action: () -> Unit) {
        protectionCheck.requestProtection(ProtectionCheck.Protection.BOLUS) { result ->
            if (result == ProtectionResult.GRANTED) action()
        }
    }

    LaunchedEffect(pendingPatchChange) {
        while (true) {
            pendingPatchChange.take()
            if (showWizard || showExtraContent) continue
            when (val event = patchChangeEvent()) {
                is OmnipodOverviewEvent.StartActivation -> startActivation(event)
                OmnipodOverviewEvent.StartDeactivation -> {
                    changingPatch = true
                    startDeactivation()
                }
                else -> Unit
            }
        }
    }

    LaunchedEffect(nextActivation) {
        nextActivation?.let {
            nextActivation = null
            startActivation(it)
        }
    }


    val overviewNavIcon: @Composable () -> Unit = {
        IconButton(onClick = onNavigateBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(CoreUiR.string.back))
        }
    }
    val settingsAction: @Composable RowScope.() -> Unit = {
        onSettings?.let { action ->
            IconButton(onClick = action) {
                Icon(Icons.Filled.Settings, contentDescription = stringResource(CoreUiR.string.settings))
            }
        }
    }

    LaunchedEffect(showWizard, showExtraContent) {
        if (!showWizard && !showExtraContent) {
            setToolbarConfig(ToolbarConfig(title = pluginName, navigationIcon = overviewNavIcon, actions = settingsAction))
        }
    }

    // System back on a sub-screen (pod history) returns to the plugin page, the same as the toolbar
    // arrow. Without this handler the event reaches the app NavHost, which pops the whole plugin page.
    // The wizard has its own handler in WizardScreen, so it is not covered here.
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = showExtraContent,
        onBackCompleted = {
            showExtraContent = false
            wizardActivationType = null
        }
    )

    LaunchedEffect(overviewEvents) {
        overviewEvents.collect { event ->
            when (event) {
                is OmnipodOverviewEvent.StartActivation         -> withBolusProtection { startActivation(event) }

                is OmnipodOverviewEvent.StartDeactivation       -> withBolusProtection { startDeactivation() }

                is OmnipodOverviewEvent.ShowHistory             -> {
                    if (historyContent != null) showExtraContent = true
                }

                is OmnipodOverviewEvent.ShowDialog              -> {
                    dialogTitle = event.title
                    dialogMessage = event.message
                    showDialog = true
                }

                is OmnipodOverviewEvent.ConfirmDiscardPod        -> withBolusProtection {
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
                is OmnipodOverviewEvent.ShowRileyLinkPairWizard -> Unit
                is OmnipodOverviewEvent.ShowRileyLinkStats      -> Unit
                is OmnipodOverviewEvent.ShowSnackbar            -> Unit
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
                onConfirmDiscardPod()
            },
            onDismiss = { showDiscardConfirm = false }
        )
    }

    when {
        showWizard       -> {
            KeepScreenOnEffect()
            // The wizard uses Bluetooth, so it starts only after the check has passed
            var bleReady by remember { mutableStateOf(false) }
            BlePreCheckHost(blePreCheck = blePreCheck, onReady = { bleReady = true }, onFailed = {
                showWizard = false
                changingPatch = false
            })
            if (bleReady) {
                val viewModel = wizardViewModel()
                val wizardReady by viewModel.ready.collectAsStateWithLifecycle()
                LaunchedEffect(wizardReady, isDeactivation, wizardActivationType) {
                    if (!wizardReady) return@LaunchedEffect
                    if (isDeactivation) {
                        viewModel.initializeDeactivation()
                    } else {
                        wizardActivationType?.let(viewModel::initializeActivation)
                    }
                }
                OmnipodWizardScreen(
                    viewModel = viewModel,
                    onFinish = {
                        showWizard = false
                        if (changingPatch) {
                            changingPatch = false
                            val step = viewModel.currentStep.value
                            if (step == OmnipodWizardStep.POD_DEACTIVATED || step == OmnipodWizardStep.POD_DISCARDED) {
                                nextActivation = patchChangeEvent() as? OmnipodOverviewEvent.StartActivation
                            }
                        }
                    },
                    setToolbarConfig = setToolbarConfig
                )
            }
        }

        showExtraContent -> historyContent?.invoke { showExtraContent = false }
        else             -> {
            val uiState by overviewState.collectAsStateWithLifecycle()
            PumpOverviewScreen(state = uiState, customContent = { PodImage() })
        }
    }
}
