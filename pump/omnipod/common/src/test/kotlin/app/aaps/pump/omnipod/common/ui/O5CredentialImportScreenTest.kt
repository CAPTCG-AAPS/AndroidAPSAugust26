package app.aaps.pump.omnipod.common.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5RegistrationData
import app.aaps.pump.omnipod.common.bledriver.pod.security.SecureO5RegistrationStorage
import app.aaps.pump.omnipod.common.keys.O5StringNonPreferenceKey
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class O5CredentialImportScreenTest {

    @get:Rule val compose = createComposeRule()

    private val storage = mock<SecureO5RegistrationStorage>()
    private val preferences = mock<Preferences>()
    private val controllerId = 4322L

    @After
    fun clearCredential() {
        O5RegistrationData.remove(controllerId)
    }

    @Test
    fun aapsStoreShowsLoadErrorsAndRetryOpensAFreshPage() {
        var pageLoads = 0
        val claimClient = O5CredentialClaimClient { error("The token store was not selected") }
        val viewModel = O5CredentialImportViewModel(storage, preferences, claimClient)
        compose.setContent {
            MaterialTheme {
                O5CredentialImportScreen(viewModel) { _, onLoadError, _, modifier ->
                    DisposableEffect(Unit) {
                        pageLoads++
                        onDispose {}
                    }
                    Column(modifier) {
                        Text("AAPS sign-in page")
                        TextButton(onClick = { onLoadError(O5CredentialPageFailure.Connection) }) { Text("Simulate connection failure") }
                        TextButton(onClick = { onLoadError(O5CredentialPageFailure.Http(503)) }) { Text("Simulate HTTP failure") }
                    }
                }
            }
        }

        compose.onNodeWithText("Get a certificate (sign in)").performClick()
        compose.onNodeWithText("Simulate connection failure").performClick()
        val networkError = "Could not load the AAPS certificate store. Check your internet connection and try again."
        compose.onNodeWithText(networkError).assertIsDisplayed()
        compose.onNodeWithText("AAPS sign-in page").assertDoesNotExist()
        compose.onNodeWithText("Try again").performClick()
        compose.onNodeWithText("AAPS sign-in page").assertIsDisplayed()
        compose.onNodeWithText(networkError).assertDoesNotExist()
        compose.runOnIdle { assertThat(pageLoads).isEqualTo(2) }

        compose.onNodeWithText("Simulate HTTP failure").performClick()
        val httpError = "The AAPS certificate store could not load the page (HTTP 503)."
        compose.onNodeWithText(httpError).assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()
        compose.onNodeWithText("AAPS sign-in page").assertIsDisplayed()
        compose.onNodeWithText(httpError).assertDoesNotExist()
        compose.runOnIdle { assertThat(pageLoads).isEqualTo(3) }
    }

    @Test
    fun tokenStoreShowsConnectionAndHttpErrorsAndRetriesTheSameToken() {
        whenever(storage.persistEntry(any(), any())).thenReturn(true)
        whenever(preferences.getIfExists(O5StringNonPreferenceKey.CredentialClaimDeviceId)).thenReturn("test-install")
        val requestBody = ByteArrayOutputStream()
        val httpFailure = mock<HttpURLConnection>()
        whenever(httpFailure.outputStream).thenReturn(ByteArrayOutputStream())
        whenever(httpFailure.responseCode).thenReturn(503)
        val successful = mock<HttpURLConnection>()
        whenever(successful.outputStream).thenReturn(requestBody)
        whenever(successful.responseCode).thenReturn(200)
        whenever(successful.inputStream).thenReturn("""{"credential":"$controllerId|AQIDBA==|BQYHCA==||"}""".byteInputStream())
        val attempts = mutableListOf<URI>()
        val claimClient = O5CredentialClaimClient { uri ->
            attempts += uri
            when (attempts.size) {
                1    -> throw IOException("Synthetic connection failure")
                2    -> httpFailure
                else -> successful
            }
        }
        val viewModel = O5CredentialImportViewModel(storage, preferences, claimClient)
        compose.setContent { MaterialTheme { O5CredentialImportScreen(viewModel) } }

        compose.onNodeWithText("Token").performTextInput("synthetic-token")
        compose.onNodeWithText("Download credential").performClick()
        val connectionError = "Could not reach the credential store."
        assertResultShown(connectionError)

        compose.onNodeWithText("Download credential").performScrollTo().performClick()
        val refusal = "The credential store refused the request (HTTP 503)."
        assertResultShown(refusal)
        compose.onNodeWithText(connectionError).assertDoesNotExist()

        compose.onNodeWithText("Download credential").performScrollTo().performClick()
        assertResultShown("Imported credential for controller 0x000010E2")
        compose.onNodeWithText(refusal).assertDoesNotExist()
        assertThat(attempts).containsExactlyElementsIn(List(3) { URI(O5CredentialStores.TOKEN_CLAIM_URL) })
        assertThat(requestBody.toString(Charsets.UTF_8.name())).contains("synthetic-token")
        verify(storage).persistEntry(any(), any())
    }

    private fun assertResultShown(message: String) {
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(message).performScrollTo().assertIsDisplayed()
    }
}
