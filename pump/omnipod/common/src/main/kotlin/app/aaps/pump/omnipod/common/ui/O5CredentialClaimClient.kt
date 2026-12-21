package app.aaps.pump.omnipod.common.ui

import com.google.gson.JsonParser
import com.google.gson.JsonObject
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.net.HttpURLConnection
import java.net.URI

/** Claims a credential with a user-entered token and the installation identifier. */
@SingleIn(AppScope::class)
class O5CredentialClaimClient internal constructor(
    private val openConnection: (URI) -> HttpURLConnection
) {

    @Inject constructor() : this({ it.toURL().openConnection() as HttpURLConnection })

    sealed interface ClaimResult {
        class Success(val credential: String) : ClaimResult
        data class Failure(val message: String) : ClaimResult
    }

    /** Blocking network call. Invoke from a background dispatcher. */
    fun claim(token: String, deviceId: String): ClaimResult {
        val body = JsonObject().apply {
            addProperty("token", token)
            addProperty("deviceId", deviceId)
        }.toString()
        val connection = try {
            openConnection(URI(O5CredentialStores.TOKEN_CLAIM_URL))
        } catch (_: Exception) {
            return ClaimResult.Failure("Could not reach the credential store.")
        }

        return try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) {
                return ClaimResult.Failure("The credential store refused the request (HTTP $code).")
            }
            val credential = connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                JsonParser.parseReader(it).asJsonObject["credential"]?.asString
            }
            if (credential.isNullOrBlank()) ClaimResult.Failure("The store did not return a credential.")
            else ClaimResult.Success(credential)
        } catch (_: Exception) {
            ClaimResult.Failure("Could not read the response from the credential store.")
        } finally {
            connection.disconnect()
        }
    }

    companion object {

        private const val TIMEOUT_MS = 15_000
    }
}
