package app.aaps.pump.omnipod.common.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5RegistrationData
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5RegistrationData.O5RegistrationSource
import app.aaps.pump.omnipod.common.bledriver.pod.definition.ActivationProgress
import app.aaps.pump.omnipod.common.bledriver.pod.security.SecureO5RegistrationStorage
import app.aaps.pump.omnipod.common.keys.O5StringNonPreferenceKey
import com.google.gson.JsonParser
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

data class InstalledCredentialRow(val controllerId: Long, val source: O5RegistrationSource)

sealed interface ImportResult {
    data object None : ImportResult
    data class Success(val controllerId: Long) : ImportResult
    data class Failure(val reason: String) : ImportResult
}

@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
class O5CredentialImportViewModel @Inject constructor(
    private val storage: SecureO5RegistrationStorage,
    private val preferences: Preferences,
    private val claimClient: O5CredentialClaimClient
) : ViewModel() {

    private val input = MutableStateFlow("")
    val inputText = input.asStateFlow()
    private val token = MutableStateFlow("")
    val tokenInput = token.asStateFlow()
    private val downloading = MutableStateFlow(false)
    val isDownloading = downloading.asStateFlow()
    private val result = MutableStateFlow<ImportResult>(ImportResult.None)
    val importResult = result.asStateFlow()
    private val installed = MutableStateFlow(emptyList<InstalledCredentialRow>())
    val installedCredentials = installed.asStateFlow()
    val tokenDownloadAvailable = true

    init {
        storage.loadAndInstallAll()
        refresh()
    }

    fun onInputChanged(text: String) {
        input.value = text
        result.value = ImportResult.None
    }

    fun onTokenChanged(text: String) {
        token.value = text
        result.value = ImportResult.None
    }

    fun downloadWithToken() {
        val value = token.value.trim()
        if (value.isEmpty()) return importFailed("Enter your token first.")
        if (!downloading.compareAndSet(false, true)) return
        result.value = ImportResult.None
        viewModelScope.launch {
            try {
                when (val response = withContext(Dispatchers.IO) { claimClient.claim(value, deviceId()) }) {
                    is O5CredentialClaimClient.ClaimResult.Success -> if (importCredential(response.credential)) token.compareAndSet(value, "")
                    is O5CredentialClaimClient.ClaimResult.Failure -> importFailed(response.message)
                }
            } finally {
                downloading.value = false
            }
        }
    }

    fun importCurrentInput() {
        if (importCredential(input.value)) input.value = ""
    }

    fun importFromWebMessage(text: String) {
        importCredential(text)
    }

    fun importFromFile(readText: () -> String?) {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) { runCatching(readText).getOrNull() }
            if (text == null) importFailed("Could not read that file.") else importCredential(text)
        }
    }

    fun importFailed(message: String) {
        result.value = ImportResult.Failure(message)
    }

    private fun importCredential(text: String): Boolean {
        val data = O5RegistrationData.parseFromText(text)
        if (data == null) {
            importFailed("Could not parse that credential.")
            return false
        }
        if (protectedCredential(data.controllerId)) {
            importFailed("Deactivate the pod before replacing its credential.")
            return false
        }
        if (!storage.persistEntry(data, O5RegistrationSource.IMPORTED)) {
            importFailed("Could not save the credential.")
            return false
        }
        O5RegistrationData.install(data, O5RegistrationSource.IMPORTED)
        refresh()
        result.value = ImportResult.Success(data.controllerId)
        return true
    }

    fun removeCredential(controllerId: Long) {
        if (protectedCredential(controllerId)) return importFailed("Deactivate the pod before removing its credential.")
        if (!storage.removeEntry(controllerId)) return importFailed("Could not remove the saved credential.")
        O5RegistrationData.remove(controllerId)
        refresh()
    }

    private fun protectedCredential(controllerId: Long): Boolean {
        val savedState = preferences.getIfExists(O5StringNonPreferenceKey.PodState) ?: return false
        return runCatching {
            val state = JsonParser.parseString(savedState).asJsonObject
            val progress = ActivationProgress.valueOf(state["activationProgress"].asString)
            val activeController = state["controllerId"]?.takeUnless { it.isJsonNull }?.asLong
            progress == ActivationProgress.COMPLETED && (activeController == null || activeController == controllerId)
        }.getOrDefault(true)
    }

    private fun deviceId(): String {
        val key = O5StringNonPreferenceKey.CredentialClaimDeviceId
        return preferences.getIfExists(key)?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString().also { preferences.put(key, it) }
    }

    private fun refresh() {
        installed.value = O5RegistrationData.allValues.mapNotNull { data ->
            O5RegistrationData.source(data.controllerId)?.let { InstalledCredentialRow(data.controllerId, it) }
        }
    }
}
