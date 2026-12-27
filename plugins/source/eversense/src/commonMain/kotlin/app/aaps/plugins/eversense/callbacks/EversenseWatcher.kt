package app.aaps.plugins.eversense.callbacks

import app.aaps.plugins.eversense.enums.CalibrationPhase
import app.aaps.plugins.eversense.enums.EversenseType
import app.aaps.plugins.eversense.models.ActiveAlarm
import app.aaps.plugins.eversense.models.EversenseCGMResult
import app.aaps.plugins.eversense.models.EversenseState

interface EversenseWatcher {
    fun onCGMRead(type: EversenseType, readings: List<EversenseCGMResult>)
    fun onStateChanged(state: EversenseState)
    fun onConnectionChanged(connected: Boolean)
    fun onAlarmReceived(alarm: ActiveAlarm) {}
    fun onTransmitterNotPlaced() {}
    fun onTransmitterReady() {}
    /** From a completed 365 sync. Null means the active-alarm query failed. */
    fun on365SensorStatus(deviceId: String, phase: CalibrationPhase, sensorMissing: Boolean?) {}
    /** From the current glucose command, never from the glucose log. */
    fun on365LiveGlucose(deviceId: String, timestamp: Long) {}
}
