package app.aaps.pump.omnipod.common.ui

import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5RegistrationData
import app.aaps.pump.omnipod.common.bledriver.pod.security.SecureO5RegistrationStorage
import app.aaps.pump.omnipod.common.keys.O5StringNonPreferenceKey
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection

@OptIn(ExperimentalCoroutinesApi::class)
class O5CredentialImportViewModelTest {

    private val storage = mock<SecureO5RegistrationStorage>()
    private val preferences = mock<Preferences>()
    private val controllerId = 4321L
    private val connection = mock<HttpURLConnection>()
    private fun createViewModel() = O5CredentialImportViewModel(storage, preferences, O5CredentialClaimClient { connection })

    @AfterEach
    fun clearCredential() {
        O5RegistrationData.remove(controllerId)
    }

    @Test
    fun `the web flow installs a credential only after encrypted persistence succeeds`() {
        val viewModel = createViewModel()
        viewModel.importFromWebMessage(webFixture)
        assertThat(O5RegistrationData.get(controllerId)).isNull()
        assertThat(viewModel.importResult.value).isInstanceOf(ImportResult.Failure::class.java)

        whenever(storage.persistEntry(any(), any())).thenReturn(true)
        viewModel.importFromWebMessage(webFixture)
        assertThat(viewModel.importResult.value).isEqualTo(ImportResult.Success(controllerId))
        assertThat(O5RegistrationData.get(controllerId)).isNotNull()
    }

    @Test
    fun `the active pod credential cannot be replaced or removed`() {
        whenever(preferences.getIfExists(O5StringNonPreferenceKey.PodState))
            .thenReturn("""{"activationProgress":"COMPLETED","controllerId":$controllerId}""")
        val viewModel = createViewModel()

        viewModel.importFromWebMessage(webFixture)
        viewModel.removeCredential(controllerId)

        verify(storage, never()).persistEntry(any(), any())
        verify(storage, never()).removeEntry(controllerId)
    }

    @Test
    fun `paste saves a synthetic credential and clears the input`() {
        whenever(storage.persistEntry(any(), any())).thenReturn(true)
        val screen = createViewModel()
        screen.onInputChanged(fixture)
        screen.importCurrentInput()

        assertThat(screen.importResult.value).isEqualTo(ImportResult.Success(controllerId))
        assertThat(screen.inputText.value).isEmpty()
    }

    @Test
    fun `an invalid pasted credential is kept for correction`() {
        val screen = createViewModel()
        screen.onInputChanged("invalid fixture")
        screen.importCurrentInput()

        assertThat(screen.importResult.value).isInstanceOf(ImportResult.Failure::class.java)
        assertThat(screen.inputText.value).isEqualTo("invalid fixture")
        verify(storage, never()).persistEntry(any(), any())
    }

    @Test
    fun `file import saves a synthetic credential and reports an unreadable file`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            whenever(storage.persistEntry(any(), any())).thenReturn(true)
            val screen = createViewModel()
            screen.importFromFile { fixture }
            assertThat(screen.importResult.first { it is ImportResult.Success }).isEqualTo(ImportResult.Success(controllerId))

            screen.importFromFile { null }
            assertThat(screen.importResult.first { it is ImportResult.Failure })
                .isEqualTo(ImportResult.Failure("Could not read that file."))
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `secure store claims use synthetic responses and report refused requests`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            whenever(storage.persistEntry(any(), any())).thenReturn(true)
            whenever(preferences.getIfExists(O5StringNonPreferenceKey.CredentialClaimDeviceId)).thenReturn("test-install")
            whenever(connection.outputStream).thenAnswer { ByteArrayOutputStream() }
            whenever(connection.responseCode).thenReturn(200, 403)
            whenever(connection.inputStream).thenReturn("""{"credential":"$fixture"}""".byteInputStream())
            val screen = createViewModel()
            screen.onTokenChanged("synthetic-token")
            screen.downloadWithToken()
            assertThat(screen.importResult.first { it is ImportResult.Success }).isEqualTo(ImportResult.Success(controllerId))

            screen.isDownloading.first { !it }
            screen.onTokenChanged("rejected-synthetic-token")
            screen.downloadWithToken()
            assertThat(screen.importResult.first { it is ImportResult.Failure })
                .isEqualTo(ImportResult.Failure("The credential store refused the request (HTTP 403)."))
            assertThat(O5RegistrationData.get(controllerId)).isNotNull()
            verify(storage).persistEntry(any(), any())
        } finally {
            Dispatchers.resetMain()
        }
    }

    private val webFixture get() =
        """{"controllerId":"$controllerId","privateKey":"01020304","publicKey":"05060708","intermediateCA":"","tlsCertificate":""}"""

    private val fixture get() = "$controllerId|AQIDBA==|BQYHCA==||"
}
