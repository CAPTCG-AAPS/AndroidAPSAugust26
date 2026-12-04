package app.aaps.pump.omnipod.common.ui

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection

class O5CredentialStoresTest {

    @Test
    fun `the token is posted to the August26 claim endpoint without following redirects`() {
        val connection = mock<HttpURLConnection>()
        val output = ByteArrayOutputStream()
        whenever(connection.outputStream).thenReturn(output)
        whenever(connection.responseCode).thenReturn(200)
        whenever(connection.inputStream).thenReturn("""{"credential":"test fixture"}""".byteInputStream())

        val result = O5CredentialClaimClient { endpoint ->
            assertThat(endpoint.toString()).isEqualTo("https://o5-credential-server.captcg-o5-8842.workers.dev/claim")
            connection
        }.claim("synthetic-token", "test-install")

        verify(connection).instanceFollowRedirects = false
        verify(connection).requestMethod = "POST"
        verify(connection).disconnect()
        assertThat(output.toString("UTF-8")).isEqualTo("""{"token":"synthetic-token","deviceId":"test-install"}""")
        assertThat((result as O5CredentialClaimClient.ClaimResult.Success).credential).isEqualTo("test fixture")
    }

    @Test
    fun `the key manager bridge accepts only the expected top-level origin`() {
        val origin = "https://api.osaid-keymanager.org"
        assertThat(O5CredentialStores.KEY_MANAGER_START_URL).isEqualTo("$origin/o5/aaps/start")
        assertThat(O5CredentialStores.acceptsKeyManagerMessage(origin, true)).isTrue()
        assertThat(O5CredentialStores.acceptsKeyManagerMessage(origin, false)).isFalse()
        assertThat(O5CredentialStores.acceptsKeyManagerMessage("$origin.example.com", true)).isFalse()
    }
}
