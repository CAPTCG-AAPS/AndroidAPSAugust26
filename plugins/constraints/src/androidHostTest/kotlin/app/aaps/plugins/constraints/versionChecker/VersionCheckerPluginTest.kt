package app.aaps.plugins.constraints.versionChecker

import app.aaps.core.interfaces.constraints.PluginConstraints
import app.aaps.plugins.constraints.ConstraintsStringsValues
import app.aaps.shared.tests.TestBaseWithProfile
import app.aaps.shared.tests.generatedTextResolver
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class VersionCheckerPluginTest : TestBaseWithProfile() {

    @Test
    fun versionCheckerDoesNotContributeADosingConstraint() {
        val plugin = VersionCheckerPlugin(
            aapsLogger, generatedTextResolver("constraints" to ConstraintsStringsValues::textOf), preferences, mock()
        )

        assertThat(PluginConstraints::class.java.isInstance(plugin)).isFalse()
    }
}
