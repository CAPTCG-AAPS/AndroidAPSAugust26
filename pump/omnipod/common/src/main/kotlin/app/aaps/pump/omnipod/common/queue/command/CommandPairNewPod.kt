package app.aaps.pump.omnipod.common.queue.command

import app.aaps.core.interfaces.queue.CustomCommand

/**
 * Triggers [app.aaps.pump.omnipod.common.bledriver.comm.O5BleManager.pairNewPod] via
 * [app.aaps.pump.omnipod.common.O5PumpPlugin.executeCustomCommand].
 */
class CommandPairNewPod : CustomCommand {

    override val statusDescription = "PAIR NEW POD"
}
