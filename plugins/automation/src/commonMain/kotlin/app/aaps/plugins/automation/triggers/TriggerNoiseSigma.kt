package app.aaps.plugins.automation.triggers

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.utils.lenientDouble
import app.aaps.core.utils.lenientString
import app.aaps.core.utils.lenientStringOrNull
import app.aaps.plugins.automation.AutomationStrings
import app.aaps.plugins.automation.elements.Comparator
import app.aaps.plugins.automation.elements.InputDouble
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class TriggerNoiseSigma(deps: TriggerDeps) : Trigger(deps) {

    var units: GlucoseUnit = GlucoseUnit.MGDL
    var sigma: InputDouble = InputDouble(0.0, 0.0, MGDL_MAX, 0.1, NumberFormat.DECIMAL_1)
    var comparator: Comparator = Comparator(rh)

    init {
        setUnits(profileFunction.getUnits())
    }

    private constructor(deps: TriggerDeps, triggerNoiseSigma: TriggerNoiseSigma) : this(deps) {
        units = triggerNoiseSigma.units
        sigma = InputDouble(triggerNoiseSigma.sigma)
        comparator = Comparator(rh, triggerNoiseSigma.comparator.value)
    }

    fun setValue(value: Double): TriggerNoiseSigma {
        sigma.value = value
        return this
    }

    fun setUnits(units: GlucoseUnit): TriggerNoiseSigma {
        this.units = units
        sigma = if (units == GlucoseUnit.MMOL)
            InputDouble(sigma.value, 0.0, MMOL_MAX, 0.01, NumberFormat.DECIMAL_2)
        else
            InputDouble(sigma.value, 0.0, MGDL_MAX, 0.1, NumberFormat.DECIMAL_1)
        return this
    }

    fun comparator(comparator: Comparator.Compare): TriggerNoiseSigma {
        this.comparator.value = comparator
        return this
    }

    override suspend fun shouldRun(): Boolean {
        val gv = iobCobCalculator.ads.getBgReadingsDataTableCopy().firstOrNull()
        val level = gv?.takeIf { dateUtil.now() - it.timestamp <= T.mins(7).msecs() }?.noiseSigma
        if (level == null) {
            return if (comparator.value == Comparator.Compare.IS_NOT_AVAILABLE) {
                aapsLogger.debug(LTag.AUTOMATION, "Ready for execution: " + friendlyDescription())
                true
            } else {
                aapsLogger.debug(LTag.AUTOMATION, "NOT ready for execution: " + friendlyDescription())
                false
            }
        }
        if (comparator.value.check(level, profileUtil.convertToMgdl(sigma.value, units))) {
            aapsLogger.debug(LTag.AUTOMATION, "Ready for execution: " + friendlyDescription())
            return true
        }
        aapsLogger.debug(LTag.AUTOMATION, "NOT ready for execution: " + friendlyDescription())
        return false
    }

    override fun dataJSON(): JsonObject =
        buildJsonObject {
            put("sigma", sigma.value)
            put("units", units.asText)
            put("comparator", comparator.value.toString())
        }

    override fun fromJSON(data: String): Trigger {
        val d = jsonOf(data)
        setUnits(GlucoseUnit.fromText(d.lenientString("units", GlucoseUnit.MGDL.asText)))
        sigma.setValue(d.lenientDouble("sigma"))
        d.lenientStringOrNull("comparator")?.let { name ->
            Comparator.Compare.entries.firstOrNull { it.name == name }?.let { comparator.setValue(it) }
        }
        return this
    }

    override fun friendlyName(): TextRef = AutomationStrings.triggerNoiseSigmaLabel

    override fun friendlyDescription(): String =
        if (comparator.value == Comparator.Compare.IS_NOT_AVAILABLE)
            rh.gs(AutomationStrings.triggerNoiseSigmaNotAvailable)
        else if (units == GlucoseUnit.MMOL)
            rh.gs(AutomationStrings.triggerNoiseSigmaDescMmol, rh.gs(comparator.value.stringRes), sigma.value)
        else
            rh.gs(AutomationStrings.triggerNoiseSigmaDescMgdl, rh.gs(comparator.value.stringRes), sigma.value)

    override fun composeIcon() = Icons.Filled.GraphicEq

    override fun elementType() = ElementType.AUTOMATION

    override fun duplicate(): Trigger = TriggerNoiseSigma(deps, this)

    companion object {
        const val MGDL_MAX = 100.0
        const val MMOL_MAX = 5.5
    }
}
