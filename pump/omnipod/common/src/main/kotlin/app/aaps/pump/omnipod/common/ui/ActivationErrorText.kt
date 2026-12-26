package app.aaps.pump.omnipod.common.ui

import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.pump.omnipod.common.R
import app.aaps.pump.omnipod.common.bledriver.pod.definition.AlarmType
import app.aaps.pump.omnipod.common.bledriver.pod.definition.PodStatus

fun activationErrorText(rh: ResourceHelper, alarmType: AlarmType?, podStatus: PodStatus?, fallback: () -> String): String =
    when {
        alarmType != null -> rh.gs(R.string.omnipod_common_pod_status_pod_fault_description, alarmType.code, alarmType.toString())
        podStatus?.isActivationTimeExceeded() == true -> rh.gs(R.string.omnipod_common_error_pod_fault_activation_time_exceeded)
        podStatus == PodStatus.ALARM -> rh.gs(R.string.omnipod_common_pod_status_pod_fault)
        else -> fallback()
    }
