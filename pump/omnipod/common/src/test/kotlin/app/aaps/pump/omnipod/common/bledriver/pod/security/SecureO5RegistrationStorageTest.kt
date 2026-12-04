package app.aaps.pump.omnipod.common.bledriver.pod.security

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5RegistrationData
import app.aaps.pump.omnipod.common.keys.O5StringNonPreferenceKey
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class SecureO5RegistrationStorageTest {

    @Test
    fun `an unreadable stored entry set is preserved when updating or removing entries`() {
        val preferences = mock<Preferences>()
        val cipher = mock<O5RegistrationCipher>()
        val key = O5StringNonPreferenceKey.RegistrationData
        whenever(preferences.getIfExists(key)).thenReturn("unreadable ciphertext")
        whenever(cipher.decrypt("unreadable ciphertext")).thenThrow(IllegalArgumentException("bad ciphertext"))
        val storage = SecureO5RegistrationStorage(mock<AAPSLogger>(), preferences, cipher)
        val fixture = O5RegistrationData(1, "", "", "", "")

        storage.persistEntry(fixture, O5RegistrationData.O5RegistrationSource.IMPORTED)
        storage.removeEntry(fixture.controllerId)

        verify(preferences, never()).put(eq(key), any<String>())
    }
}
