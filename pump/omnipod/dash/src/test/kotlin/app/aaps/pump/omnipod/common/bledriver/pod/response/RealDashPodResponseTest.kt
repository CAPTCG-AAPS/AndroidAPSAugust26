package app.aaps.pump.omnipod.common.bledriver.pod.response

import app.aaps.pump.omnipod.common.bledriver.comm.session.ResponseUtil
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlarmType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.DeliveryStatus
import app.aaps.pump.omnipod.common.bledriver.pod.definition.NakErrorType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodStatus
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** Captured Dash firmware 4.10.0 responses from Nightscout commits b20b91c34d and 2155156668. */
class RealDashPodResponseTest {

    @Test
    fun `a refused status page leaves the temp basal running`() {
        val before = parse("000010913c0a1d2800f05000004207ff828c", sequence = 15) as DefaultStatusResponse
        val refusal = parse("00001091040506030700088152", sequence = 1) as NakResponse
        val after = parse("00001091080a1d2800f0500000420bff812b", sequence = 2) as DefaultStatusResponse

        assertThat(refusal.messageLength.toInt()).isEqualTo(3)
        assertThat(refusal.nakErrorType).isEqualTo(NakErrorType.ILLEGAL_PARAM)
        assertThat(refusal.alarmType).isEqualTo(AlarmType.NONE)
        assertThat(refusal.podStatus).isEqualTo(PodStatus.RUNNING_ABOVE_MIN_VOLUME)
        assertThat(refusal.securityNakSyncCount.toInt()).isEqualTo(0)

        for (status in listOf(before, after)) {
            assertThat(status.deliveryStatus).isEqualTo(DeliveryStatus.TEMP_BASAL_ACTIVE)
            assertThat(status.podStatus).isEqualTo(PodStatus.RUNNING_ABOVE_MIN_VOLUME)
            assertThat(status.totalPulsesDelivered.toInt()).isEqualTo(480)
            assertThat(status.sequenceNumberOfLastProgrammingCommand.toInt()).isEqualTo(10)
            assertThat(status.bolusPulsesRemaining.toInt()).isEqualTo(0)
        }
        assertThat(before.minutesSinceActivation.toInt()).isEqualTo(4225)
        assertThat(after.minutesSinceActivation.toInt()).isEqualTo(4226)
    }

    @Test
    fun `a Dash pod reports both expiration alerts in its last hour`() {
        val status = parse("000010910c0a1d2906e10000424a3c7481c6", sequence = 3) as DefaultStatusResponse

        assertThat(status.deliveryStatus).isEqualTo(DeliveryStatus.TEMP_BASAL_ACTIVE)
        assertThat(status.podStatus).isEqualTo(PodStatus.RUNNING_BELOW_MIN_VOLUME)
        assertThat(status.totalPulsesDelivered.toInt()).isEqualTo(3522)
        assertThat(status.sequenceNumberOfLastProgrammingCommand.toInt()).isEqualTo(0)
        assertThat(status.bolusPulsesRemaining.toInt()).isEqualTo(0)
        assertThat(status.minutesSinceActivation.toInt()).isEqualTo(4751)
        assertThat(status.reservoirPulsesRemaining.toInt()).isEqualTo(116)
        assertThat(status.activeAlerts).containsExactly(AlertType.EXPIRATION_IMMINENT, AlertType.EXPIRATION)
    }

    @Test
    fun `a Dash pod that expired at 80 hours answers stop delivery with its fault`() {
        val fault = parse("000010910c180216020d0000000e0dc21c12c0007412c3840009000009228323", sequence = 3) as AlarmStatusResponse

        assertThat(fault.messageLength.toInt()).isEqualTo(22)
        assertThat(fault.podStatus).isEqualTo(PodStatus.ALARM)
        assertThat(fault.deliveryStatus).isEqualTo(DeliveryStatus.SUSPENDED)
        assertThat(fault.bolusPulsesRemaining.toInt()).isEqualTo(0)
        assertThat(fault.sequenceNumberOfLastProgrammingCommand.toInt()).isEqualTo(14)
        assertThat(fault.totalPulsesDelivered.toInt()).isEqualTo(3522)
        assertThat(fault.alarmType).isEqualTo(AlarmType.ALARM_PUMP_EXPIRED)
        assertThat(fault.alarmTime.toInt()).isEqualTo(4800)
        assertThat(fault.reservoirPulsesRemaining.toInt()).isEqualTo(116)
        assertThat(fault.minutesSinceActivation.toInt()).isEqualTo(4803)
        assertThat(fault.activeAlerts).containsExactly(AlertType.EXPIRATION_IMMINENT, AlertType.EXPIRATION)
        assertThat(fault.occlusionAlarm).isFalse()
        assertThat(fault.pulseInfoInvalid).isFalse()
        assertThat(fault.podStatusWhenAlarmOccurred).isEqualTo(PodStatus.RUNNING_BELOW_MIN_VOLUME)
        assertThat(fault.immediateBolusWhenAlarmOccurred).isFalse()
        assertThat(fault.pdmRef).isEqualTo("16-00980-17605-028")
    }

    private fun parse(hex: String, sequence: Int): Response {
        val frame = hex.hexToByteArray()
        val body = frame.copyOfRange(6, frame.size - 2)
        assertThat((frame[4].toInt() ushr 2) and 0x0f).isEqualTo(sequence)
        assertThat(((frame[4].toInt() and 0x03) shl 8) or (frame[5].toInt() and 0xff)).isEqualTo(body.size)
        return ResponseUtil.parseResponse(body)
    }
}
