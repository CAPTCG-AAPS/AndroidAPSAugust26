package app.aaps.di.metro

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class Omnipod5RegistrationTest {

    @Test
    fun onlyPumpVariantsExposeOmnipod5() {
        val graph = testRoot()
        val expected = graph.config.PUMPDRIVERS && !graph.config.AAPSCLIENT

        assertThat(graph.builtInSearchables.pumpSetup.map { it.key })
            .isEqualTo(if (expected) listOf("omnipod_5_certificate_store") else emptyList())
        assertThat(graph.contributedPumpDriverPlugins.containsKey(1085)).isEqualTo(expected)
        assertThat(graph.contributedPlugins.containsKey(1085)).isFalse()
    }
}
