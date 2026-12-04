package app.aaps.pump.omnipod.common.bledriver.comm

import app.aaps.pump.omnipod.common.bledriver.comm.interfaces.scan.PodScanner
import app.aaps.pump.omnipod.common.bledriver.pod.state.OmnipodDashPodStateManager

class Ids(val myId: Id, val podId: Id) {

    constructor(podState: OmnipodDashPodStateManager) : this(
        Id.fromInt(OmnipodDashBleManagerImpl.CONTROLLER_ID),
        podState.uniqueId?.let(Id::fromLong)
            ?: Id.fromInt(OmnipodDashBleManagerImpl.CONTROLLER_ID).increment()
    )
    companion object {

        fun notActivated(): Id {
            return Id.fromLong(
                PodScanner.POD_ID_NOT_ACTIVATED
            )
        }
    }
}
