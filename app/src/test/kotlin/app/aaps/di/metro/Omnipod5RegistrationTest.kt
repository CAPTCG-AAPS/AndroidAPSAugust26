package app.aaps.di.metro

import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.plugin.PluginBase
import com.google.common.truth.Truth.assertThat
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.IntoMap
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.createGraphFactory
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class Omnipod5RegistrationTest {

    @Test
    fun `the August26 Omnipod 5 key can bind into the Metro pump map`() {
        val placeholder = mock<PluginBase>()
        val graph = createGraphFactory<RegistrationGraph.Factory>().create(placeholder)

        assertThat(graph.pumps).containsExactly(OMNIPOD_5_KEY, placeholder)
    }

    @Test
    fun `the app graph leaves the Omnipod 5 key free until the driver is integrated`() {
        val graph = testRoot()

        assertThat(graph.contributedPumpDriverPlugins).doesNotContainKey(OMNIPOD_5_KEY)
        assertThat(graph.contributedPlugins).doesNotContainKey(OMNIPOD_5_KEY)
    }

    @Test
    fun onlyPumpVariantsExposeOmnipod5CertificateSetup() {
        val graph = testRoot()
        val expected = if (graph.config.PUMPDRIVERS && !graph.config.AAPSCLIENT) listOf("omnipod_5_certificate_store") else emptyList()

        assertThat(graph.builtInSearchables.pumpSetup.map { it.key }).isEqualTo(expected)
        assertThat(graph.contributedPumpDriverPlugins).doesNotContainKey(OMNIPOD_5_KEY)
    }

    @DependencyGraph
    interface RegistrationGraph {

        @PumpDriver
        val pumps: Map<Int, PluginBase>

        @Provides
        @IntoMap
        @PumpDriver
        @IntKey(OMNIPOD_5_KEY)
        fun registerOmnipod5(placeholder: PluginBase): PluginBase = placeholder

        @DependencyGraph.Factory
        fun interface Factory {

            fun create(@Provides placeholder: PluginBase): RegistrationGraph
        }
    }

    companion object {

        private const val OMNIPOD_5_KEY = 1140
    }
}
