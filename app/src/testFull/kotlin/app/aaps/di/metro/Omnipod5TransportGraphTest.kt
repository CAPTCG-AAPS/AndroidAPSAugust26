package app.aaps.di.metro

import app.aaps.pump.omnipod.common.di.O5Accessors
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class Omnipod5TransportGraphTest {

    @Test
    fun buildsTheScopedPairingTransportFromTheProductionGraph() {
        val graph = testRoot() as O5Accessors

        assertThat(graph.o5PairingTransport).isSameInstanceAs(graph.o5PairingTransport)
    }
}
