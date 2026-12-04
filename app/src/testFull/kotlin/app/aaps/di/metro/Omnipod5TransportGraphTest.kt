package app.aaps.di.metro

import app.aaps.core.data.pump.defs.PumpType
import app.aaps.pump.omnipod.common.bledriver.comm.pair.O5PodTrust
import app.aaps.pump.omnipod.common.di.O5Accessors
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.mock
import java.security.KeyStore

class Omnipod5TransportGraphTest {

    @Test
    fun buildsTheScopedPairingTransportFromTheProductionGraph() {
        val graph = testRoot() as O5Accessors

        assertThat(graph.o5PairingTransport).isSameInstanceAs(graph.o5PairingTransport)
    }

    @Test
    fun constructsTheDriverWithAnExplicitPodTrustPolicy() {
        val graph = testRoot() as O5Accessors
        val testKeyStore = mock<KeyStore>()
        val driver = mockStatic(KeyStore::class.java).use { keystores ->
            keystores.`when`<KeyStore> { KeyStore.getInstance("AndroidKeyStore") }.thenReturn(testKeyStore)
            graph.o5DriverFactory.create(O5PodTrust { _, _ -> null })
        }

        assertThat(driver.model()).isEqualTo(PumpType.OMNIPOD_5)
        assertThat(driver.isInitialized()).isFalse()
    }
}
