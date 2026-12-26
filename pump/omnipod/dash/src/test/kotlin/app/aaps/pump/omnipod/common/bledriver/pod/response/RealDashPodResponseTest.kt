package app.aaps.pump.omnipod.common.bledriver.pod.response

import app.aaps.pump.omnipod.common.bledriver.comm.session.ResponseUtil
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlarmType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlertType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.DeliveryStatus
import app.aaps.pump.omnipod.common.bledriver.pod.definition.NakErrorType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodStatus
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** Captured Dash firmware 4.10.0 responses from Nightscout commits b20b91c34d, 2155156668, c9aa87e874, 76f87dc19d, 86424bebf3, and 79320f2e18. */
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

    @Test
    fun `an empty pod answers a bolus with its fault`() {
        // The pod ran empty while the phone's Bluetooth was off. The requested bolus did not run.
        val fault = parse("0000109114180216020d0000000008a41812a4000012b00400090000cb0783a0", sequence = 5) as AlarmStatusResponse

        assertThat(fault.podStatus).isEqualTo(PodStatus.ALARM)
        assertThat(fault.deliveryStatus).isEqualTo(DeliveryStatus.SUSPENDED)
        assertThat(fault.bolusPulsesRemaining.toInt()).isEqualTo(0)
        assertThat(fault.sequenceNumberOfLastProgrammingCommand.toInt()).isEqualTo(0)
        assertThat(fault.totalPulsesDelivered.toInt()).isEqualTo(2212)
        assertThat(fault.alarmType).isEqualTo(AlarmType.ALARM_EMPTY_RESERVOIR)
        assertThat(fault.alarmTime.toInt()).isEqualTo(4772)
        assertThat(fault.reservoirPulsesRemaining.toInt()).isEqualTo(0)
        assertThat(fault.minutesSinceActivation.toInt()).isEqualTo(4784)
        assertThat(fault.activeAlerts).containsExactly(AlertType.EXPIRATION_IMMINENT)
        assertThat(fault.occlusionAlarm).isFalse()
        assertThat(fault.podStatusWhenAlarmOccurred).isEqualTo(PodStatus.RUNNING_BELOW_MIN_VOLUME)
    }

    @Test
    fun `a faulted pod answers deactivation with its alarm status`() {
        // The same empty pod replied to the deactivation command with sequence number 14.
        val fault = parse("000010913c180216020f0000000e08a41812a4000012b4040009000007cb00aa", sequence = 15) as AlarmStatusResponse

        assertThat(fault.podStatus).isEqualTo(PodStatus.DEACTIVATED)
        assertThat(fault.deliveryStatus).isEqualTo(DeliveryStatus.SUSPENDED)
        assertThat(fault.sequenceNumberOfLastProgrammingCommand.toInt()).isEqualTo(14)
        assertThat(fault.alarmType).isEqualTo(AlarmType.ALARM_EMPTY_RESERVOIR)
        assertThat(fault.alarmTime.toInt()).isEqualTo(4772)
        assertThat(fault.minutesSinceActivation.toInt()).isEqualTo(4788)
    }

    // ---- The reservoir goes below 50 U, 2026-12-10 ---------------------------------------------------------------

    @Test
    fun `the status at the start of a bolus of 10 U still says more than 50 U`() {
        // The answer to "program bolus" (sequence number 14) of 200 pulses. The pod held 1104 pulses (55.20 U) then,
        // as the next answer shows, and reported 1023.
        (parse("000010913c0a1d6804f370c8002033ff03ae", sequence = 15) as DefaultStatusResponse).shows(
            delivery = DeliveryStatus.BOLUS_AND_TEMP_BASAL_ACTIVE,
            pod = PodStatus.RUNNING_ABOVE_MIN_VOLUME,
            totalPulses = 2534,
            lastProgrammingSequence = 14,
            bolusPulsesRemaining = 200,
            minutes = 2060
        )
    }

    @Test
    fun `the status below 50 U gives the pulses that are left`() {
        // The answer to "get status" (sequence number 0), 7 minutes later, when the bolus had ended. The pod status
        // changed too. 904 pulses are 45.20 U.
        (parse("00001091040a1d290557700000204f88807c", sequence = 1) as DefaultStatusResponse).shows(
            delivery = DeliveryStatus.TEMP_BASAL_ACTIVE,
            pod = PodStatus.RUNNING_BELOW_MIN_VOLUME,
            totalPulses = 2734,
            lastProgrammingSequence = 14,
            bolusPulsesRemaining = 0,
            minutes = 2067,
            reservoirPulses = 904
        )
    }

    // ---- Alerts and their silence, 2026-12-11 --------------------------------------------------------------------

    @Test
    fun `the status with the low reservoir alert`() {
        // The answer to "get status" (sequence number 2). The limit was 20 U, which is 400 pulses. The status 15
        // minutes before had 405 pulses and no alert.
        (parse("000010910c0a1d29065470000838f98e80a6", sequence = 3) as DefaultStatusResponse).shows(
            delivery = DeliveryStatus.TEMP_BASAL_ACTIVE,
            pod = PodStatus.RUNNING_BELOW_MIN_VOLUME,
            totalPulses = 3240,
            lastProgrammingSequence = 14,
            bolusPulsesRemaining = 0,
            minutes = 3646,
            reservoirPulses = 398,
            alerts = setOf(AlertType.LOW_RESERVOIR)
        )
    }

    @Test
    fun `the status before a silence has the sequence number of the temp basal`() {
        // The answer to "get status" (sequence number 0), about seven hours later. The alert was still active.
        (parse("00001091040a1d29067d7000083f753c80ff", sequence = 1) as DefaultStatusResponse).shows(
            delivery = DeliveryStatus.TEMP_BASAL_ACTIVE,
            pod = PodStatus.RUNNING_BELOW_MIN_VOLUME,
            totalPulses = 3322,
            lastProgrammingSequence = 14,
            bolusPulsesRemaining = 0,
            minutes = 4061,
            reservoirPulses = 316,
            alerts = setOf(AlertType.LOW_RESERVOIR)
        )
    }

    @Test
    fun `a silence of alerts ends the alert and moves the sequence number of the last programming command`() {
        // The answer to "silence alerts" for the low reservoir slot (0000109108071105494e532e1001ae), sequence number
        // 2, sent 7 minutes after the status above. No other command was sent between the two.
        (parse("000010910c0a1d29067d1000003f913c016a", sequence = 3) as DefaultStatusResponse).shows(
            delivery = DeliveryStatus.TEMP_BASAL_ACTIVE,
            pod = PodStatus.RUNNING_BELOW_MIN_VOLUME,
            totalPulses = 3322,
            lastProgrammingSequence = 2,
            bolusPulsesRemaining = 0,
            minutes = 4068,
            reservoirPulses = 316
        )
    }

    @Test
    fun `a silenced alert comes back after its limit is programmed again`() {
        // The answer to "get status" (sequence number 8). The limit had been programmed again, with 15 U, which is
        // 300 pulses, and the reservoir went below it.
        (parse("00001091240a1d290686200008407d2a0175", sequence = 9) as DefaultStatusResponse).shows(
            delivery = DeliveryStatus.TEMP_BASAL_ACTIVE,
            pod = PodStatus.RUNNING_BELOW_MIN_VOLUME,
            totalPulses = 3340,
            lastProgrammingSequence = 4,
            bolusPulsesRemaining = 0,
            minutes = 4127,
            reservoirPulses = 298,
            alerts = setOf(AlertType.LOW_RESERVOIR)
        )
    }

    @Test
    fun `the status with two alerts`() {
        // The answer to "get status" (sequence number 0), 69 hours after the activation: the pod change reminder was
        // set to 3 hours before the 72 hours.
        (parse("00001091040a1d29068a70000c40c12280a4", sequence = 1) as DefaultStatusResponse).shows(
            delivery = DeliveryStatus.TEMP_BASAL_ACTIVE,
            pod = PodStatus.RUNNING_BELOW_MIN_VOLUME,
            totalPulses = 3348,
            lastProgrammingSequence = 14,
            bolusPulsesRemaining = 0,
            minutes = 4144,
            reservoirPulses = 290,
            alerts = setOf(AlertType.USER_SET_EXPIRATION, AlertType.LOW_RESERVOIR)
        )
    }

    @Test
    fun `a silence of one alert leaves the other alert active`() {
        // The answer to "silence alerts" for the slot of the pod change reminder only
        // (0000109108071105494e532e0801fe), sequence number 2, sent after the status above.
        (parse("000010910c0a1d29068a10000840c52281a1", sequence = 3) as DefaultStatusResponse).shows(
            delivery = DeliveryStatus.TEMP_BASAL_ACTIVE,
            pod = PodStatus.RUNNING_BELOW_MIN_VOLUME,
            totalPulses = 3348,
            lastProgrammingSequence = 2,
            bolusPulsesRemaining = 0,
            minutes = 4145,
            reservoirPulses = 290,
            alerts = setOf(AlertType.LOW_RESERVOIR)
        )
    }

    @Test
    fun `the other alert is still active at the next command`() {
        // The answer to "program bolus" (sequence number 4) of 6 pulses, 5 minutes after the silence above.
        (parse("00001091140a1d69068b20060840d92082ad", sequence = 5) as DefaultStatusResponse).shows(
            delivery = DeliveryStatus.BOLUS_AND_TEMP_BASAL_ACTIVE,
            pod = PodStatus.RUNNING_BELOW_MIN_VOLUME,
            totalPulses = 3350,
            lastProgrammingSequence = 4,
            bolusPulsesRemaining = 6,
            minutes = 4150,
            reservoirPulses = 288,
            alerts = setOf(AlertType.LOW_RESERVOIR)
        )
    }

    @Test
    fun `the silence of the last alert leaves none`() {
        // The answer to "silence alerts" for the low reservoir slot (0000109120071105494e532e1082de), sequence number
        // 8, one minute after the bolus above.
        (parse("00001091240a1d29068ec0000040dd1900d3", sequence = 9) as DefaultStatusResponse).shows(
            delivery = DeliveryStatus.TEMP_BASAL_ACTIVE,
            pod = PodStatus.RUNNING_BELOW_MIN_VOLUME,
            totalPulses = 3357,
            lastProgrammingSequence = 8,
            bolusPulsesRemaining = 0,
            minutes = 4151,
            reservoirPulses = 281
        )
    }

    @Test
    fun `a test beep advances the last programming sequence while the temp basal continues`() {
        // Captured from the same Dash pod. No other command was sent between the status read and the test beep.
        val before = parse("00001091040a1d2800d3f000001477ff8308", sequence = 1) as DefaultStatusResponse
        val beep = parse("000010910c0a1d2800d49000001497ff8303", sequence = 3) as DefaultStatusResponse

        before.shows(
            delivery = DeliveryStatus.TEMP_BASAL_ACTIVE,
            pod = PodStatus.RUNNING_ABOVE_MIN_VOLUME,
            totalPulses = 423,
            lastProgrammingSequence = 14,
            bolusPulsesRemaining = 0,
            minutes = 1309
        )
        beep.shows(
            delivery = DeliveryStatus.TEMP_BASAL_ACTIVE,
            pod = PodStatus.RUNNING_ABOVE_MIN_VOLUME,
            totalPulses = 425,
            lastProgrammingSequence = 2,
            bolusPulsesRemaining = 0,
            minutes = 1317
        )
    }

    private fun DefaultStatusResponse.shows(
        delivery: DeliveryStatus,
        pod: PodStatus,
        totalPulses: Int,
        lastProgrammingSequence: Int,
        bolusPulsesRemaining: Int,
        minutes: Int,
        reservoirPulses: Int = 1023,
        alerts: Set<AlertType> = emptySet()
    ) {
        assertThat(deliveryStatus).isEqualTo(delivery)
        assertThat(podStatus).isEqualTo(pod)
        assertThat(totalPulsesDelivered.toInt()).isEqualTo(totalPulses)
        assertThat(sequenceNumberOfLastProgrammingCommand.toInt()).isEqualTo(lastProgrammingSequence)
        assertThat(this.bolusPulsesRemaining.toInt()).isEqualTo(bolusPulsesRemaining)
        assertThat(minutesSinceActivation.toInt()).isEqualTo(minutes)
        assertThat(activeAlerts).containsExactlyElementsIn(alerts)
        assertThat(reservoirPulsesRemaining.toInt()).isEqualTo(reservoirPulses)
    }

    private fun parse(hex: String, sequence: Int): Response {
        val frame = hex.hexToByteArray()
        val body = frame.copyOfRange(6, frame.size - 2)
        assertThat((frame[4].toInt() ushr 2) and 0x0f).isEqualTo(sequence)
        assertThat(((frame[4].toInt() and 0x03) shl 8) or (frame[5].toInt() and 0xff)).isEqualTo(body.size)
        return ResponseUtil.parseResponse(body)
    }
}
