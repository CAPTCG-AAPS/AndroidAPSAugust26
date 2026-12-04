package app.aaps.pump.omnipod.common.bledriver.comm.legacy.scan

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.util.UUID

class O5AdvertisementTest {

    @Test
    fun acceptsOnlyTheUnpairedOmnipod5Advertisement() {
        val unpaired = UUID.fromString("ce1f923d-c539-48ea-7300-0afffffffe00")
        val paired = UUID.fromString("ce1f923d-c539-48ea-7300-0a0012345600")
        val unrelated = UUID.fromString("00000000-0000-0000-0000-0afffffffe00")

        assertThat(O5Advertisement.isPairable(listOf(unpaired))).isTrue()
        assertThat(O5Advertisement.isPairable(listOf(paired))).isFalse()
        assertThat(O5Advertisement.isPairable(listOf(unrelated))).isFalse()
        assertThat(O5Advertisement.isPairable(listOf(unpaired, unrelated))).isFalse()
        assertThat(O5Advertisement.controllerId(paired)).isEqualTo(0x00123456L)
        assertThat(O5Advertisement.controllerId(unrelated)).isNull()
    }
}
