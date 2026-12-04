package app.aaps.ui.compose.afrezzaDialog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import app.aaps.core.objects.insulin.AfrezzaDoseLogger
import app.aaps.core.ui.compose.metroViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Inject
class AfrezzaDialogViewModel(val logger: AfrezzaDoseLogger) : ViewModel()

@Composable
fun AfrezzaDialogScreen(onDismiss: () -> Unit, onWizard: () -> Unit) {
    val model = metroViewModel<AfrezzaDialogViewModel>()
    val scope = rememberCoroutineScope()
    var selection by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var logged by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val selected = selection
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Afrezza") },
        text = {
            when {
                logged -> Text("Inhaled dose recorded. Open the bolus calculator to enter carbs?")
                error -> Text("The dose could not be recorded. Check the treatment history and insulin settings before trying again.")
                selected != null -> Text("Record the $selected U cartridge you already inhaled?")
                model.logger.configuration() == null -> Text("Set up a valid Afrezza profile in Insulin Management first.")
                else -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(4, 8, 12).forEach { units ->
                        TextButton(onClick = { selection = units }) { Text("$units U") }
                    }
                }
            }
        },
        confirmButton = {
            if (logged) TextButton(onClick = onWizard) { Text("Bolus calculator") }
            else if (selected != null && !error) TextButton(
                enabled = !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            logged = model.logger.record(selected)
                            error = !logged
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            error = true
                        } finally {
                            busy = false
                        }
                    }
                }
            ) { Text("Record dose") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Close") } }
    )
}
