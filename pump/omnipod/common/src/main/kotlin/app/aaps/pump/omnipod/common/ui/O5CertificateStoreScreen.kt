package app.aaps.pump.omnipod.common.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.aaps.core.ui.compose.metroViewModel
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.ui.compose.AapsTopAppBar
import app.aaps.pump.omnipod.common.R

/**
 * Wraps [O5CredentialImportScreen] in a titled, back-navigable screen so it can be reached from
 * the Omnipod 5 preference screen as well as from the activation wizard.
 */
@Composable
fun O5CertificateStoreScreen(
    rh: ResourceHelper,
    onBack: () -> Unit
) {
    val viewModel: O5CredentialImportViewModel = metroViewModel()
    Scaffold(
        topBar = {
            AapsTopAppBar(
                title = { Text(stringResource(R.string.omnipod_5_certificate_store)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(app.aaps.core.ui.R.string.back)
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            O5CredentialImportScreen(viewModel = viewModel, rh = rh)
        }
    }
}
