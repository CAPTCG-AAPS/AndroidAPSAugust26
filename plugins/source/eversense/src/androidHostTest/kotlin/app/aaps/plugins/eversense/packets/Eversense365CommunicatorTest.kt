package app.aaps.plugins.eversense.packets

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.plugins.eversense.connection.EversenseLink
import app.aaps.plugins.eversense.enums.EversenseTrendArrow
import app.aaps.plugins.eversense.models.GlucoseHistoryItem
import app.aaps.plugins.eversense.packets.e365.GetGlucoseLogValuesPacket
import app.aaps.plugins.eversense.packets.e365.GetLogRangePacket365
import app.aaps.plugins.eversense.packets.e365.LogType
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.isA
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class Eversense365CommunicatorTest {

    @Test
    fun `a skipped DMS glucose record logs its sensor and timestamp without raw packet data`() = runTest {
        val logger = mock<AAPSLogger>()
        val link = mock<EversenseLink>()
        val invalid = GlucoseHistoryItem(
            valueInMgDl = 120,
            datetime = 0L,
            trend = EversenseTrendArrow.FLAT,
            rawResponseHex = "deadbeef",
            recordNumber = 41,
            sensorId = "test-sensor"
        )
        val valid = invalid.copy(datetime = 1_735_689_610_000L, recordNumber = 42)
        whenever(link.aapsLogger).thenReturn(logger)
        whenever(link.writePacket<GetLogRangePacket365.Response>(isA<GetLogRangePacket365>(), any()))
            .thenReturn(GetLogRangePacket365.Response(41, 42))
        whenever(link.writePacket<GetGlucoseLogValuesPacket.Response>(isA<GetGlucoseLogValuesPacket>(), any()))
            .thenReturn(GetGlucoseLogValuesPacket.Response(2, listOf(invalid, valid), listOf(41, 42)))

        val page = Eversense365Communicator.readUploadPage(link, LogType.GLUCOSE, cursor = 40, limit = null, initialSince = null)

        assertThat(page.skippedInvalidGlucose).isTrue()
        assertThat(page.glucose.map { it.recordNumber }).containsExactly(42)
        val warning = argumentCaptor<String>()
        verify(logger).warn(eq(LTag.BGSOURCE), warning.capture())
        assertThat(warning.firstValue).contains("record 41")
        assertThat(warning.firstValue).contains("sensor ID 'test-sensor'")
        assertThat(warning.firstValue).contains("timestamp 0 ms since epoch")
        assertThat(warning.firstValue).doesNotContain(invalid.rawResponseHex)
    }
}
