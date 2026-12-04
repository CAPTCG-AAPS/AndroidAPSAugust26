package app.aaps.pump.omnipod.common.ui

import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5RegistrationData
import app.aaps.pump.omnipod.common.bledriver.pod.security.SecureO5RegistrationStorage
import app.aaps.pump.omnipod.common.keys.O5StringNonPreferenceKey
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class O5CredentialImportViewModelTest {

    private val storage = mock<SecureO5RegistrationStorage>()
    private val preferences = mock<Preferences>()
    private val controllerId = 4321L

    @AfterEach
    fun clearCredential() {
        O5RegistrationData.remove(controllerId)
    }

    @Test
    fun `the web flow installs a credential only after encrypted persistence succeeds`() {
        val viewModel = O5CredentialImportViewModel(storage, preferences)
        viewModel.importFromWebMessage(fixture)
        assertThat(O5RegistrationData.get(controllerId)).isNull()
        assertThat(viewModel.importResult.value).isInstanceOf(ImportResult.Failure::class.java)

        whenever(storage.persistEntry(any(), any())).thenReturn(true)
        viewModel.importFromWebMessage(fixture)
        assertThat(viewModel.importResult.value).isEqualTo(ImportResult.Success(controllerId))
        assertThat(O5RegistrationData.get(controllerId)).isNotNull()
    }

    @Test
    fun `the active pod credential cannot be replaced or removed`() {
        whenever(preferences.getIfExists(O5StringNonPreferenceKey.PodState))
            .thenReturn("""{"activationProgress":"COMPLETED","controllerId":$controllerId}""")
        val viewModel = O5CredentialImportViewModel(storage, preferences)

        viewModel.importFromWebMessage(fixture)
        viewModel.removeCredential(controllerId)

        verify(storage, never()).persistEntry(any(), any())
        verify(storage, never()).removeEntry(controllerId)
    }

    private val fixture get() = "$controllerId|AQIDBA==|BQYHCA==||"
}
