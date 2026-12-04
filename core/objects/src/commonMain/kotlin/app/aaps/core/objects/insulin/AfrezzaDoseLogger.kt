package app.aaps.core.objects.insulin

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.insulin.InsulinManager
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.HardLimits
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** Records a user-confirmed inhalation in the treatment history. */
@SingleIn(AppScope::class)
@Inject
class AfrezzaDoseLogger(
    private val config: Config,
    private val insulinManager: InsulinManager,
    private val hardLimits: HardLimits,
    private val persistence: PersistenceLayer,
    private val dateUtil: DateUtil
) {

    fun configuration(): ICfg? =
        if (config.AAPSCLIENT) null
        else insulinManager.insulins.firstOrNull {
            it.isInhaled && it.isUsable && it.dia in hardLimits.diaInhaledRange() && it.peak in hardLimits.peakInhaledRange()
        }?.copy()

    suspend fun record(units: Int, source: Sources = Sources.InsulinDialog): Boolean {
        val amount = recordedAmount(units) ?: return false
        val insulin = configuration() ?: return false
        val result = persistence.insertOrUpdateBolus(
            bolus = BS(timestamp = dateUtil.now(), amount = amount, type = BS.Type.NORMAL, notes = "Afrezza inhaled ($units U)", iCfg = insulin),
            action = Action.BOLUS,
            source = source
        )
        return result.inserted.isNotEmpty()
    }

    companion object {

        // August26 models cartridge units with its U100-equivalent record convention.
        fun recordedAmount(units: Int): Double? = when (units) {
            4, 8, 12 -> units / 2.0
            else -> null
        }
    }
}
