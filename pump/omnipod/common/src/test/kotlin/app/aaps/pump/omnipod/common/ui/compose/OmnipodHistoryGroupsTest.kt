package app.aaps.pump.omnipod.common.ui.compose

import app.aaps.pump.common.defs.PumpHistoryEntryGroup
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class OmnipodHistoryGroupsTest {

    @Test
    fun `history includes All and only categories mapped from Omnipod commands`() {
        assertThat(omnipodHistoryGroups()).containsExactly(
            PumpHistoryEntryGroup.All,
            PumpHistoryEntryGroup.Bolus,
            PumpHistoryEntryGroup.Basal,
            PumpHistoryEntryGroup.Prime,
            PumpHistoryEntryGroup.Configuration,
            PumpHistoryEntryGroup.Alarm,
            PumpHistoryEntryGroup.Unknown
        ).inOrder()
    }
}
