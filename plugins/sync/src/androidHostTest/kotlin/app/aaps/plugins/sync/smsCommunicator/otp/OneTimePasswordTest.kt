package app.aaps.plugins.sync.smsCommunicator.otp

import android.util.Base64
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import com.eatthepath.otp.HmacOneTimePasswordGenerator
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.Locale
import javax.crypto.spec.SecretKeySpec

internal class OneTimePasswordTest {

    @Test
    fun otpIsAsciiDigitsRegardlessOfDeviceLocale() {
        val preferences = mock<Preferences>()
        val rh = mock<TextResolver>()
        val dateUtil = mock<DateUtil>()

        val secret = "12345678901234567890".toByteArray(Charsets.US_ASCII)
        val encodedSecret = java.util.Base64.getEncoder().encodeToString(secret)
        val key = SecretKeySpec(secret, "SHA1")
        val counter = 100L

        whenever(preferences.get(StringNonKey.SmsOtpSecret)).thenReturn(encodedSecret)
        whenever(preferences.get(StringKey.SmsOtpPassword)).thenReturn("1234")
        whenever(dateUtil.now()).thenReturn(counter * 30000L)

        val originalLocale = Locale.getDefault()

        try {
            Locale.setDefault(Locale.forLanguageTag("fa"))

            Mockito.mockStatic(Base64::class.java).use { base64Mock ->
                base64Mock.`when`<ByteArray> {
                    Base64.decode(encodedSecret, Base64.DEFAULT)
                }.thenReturn(secret)

                val otp = OneTimePassword(preferences, rh, dateUtil)

                val token = String.format(
                    Locale.ROOT,
                    "%06d",
                    HmacOneTimePasswordGenerator().generateOneTimePassword(key, counter)
                )

                assertThat(token).hasLength(6)
                assertThat(token.all { it in '0'..'9' }).isTrue()
                assertThat(otp.checkOTP(token + "1234"))
                    .isEqualTo(OneTimePasswordValidationResult.OK)
            }
        } finally {
            Locale.setDefault(originalLocale)
        }
    }
}
