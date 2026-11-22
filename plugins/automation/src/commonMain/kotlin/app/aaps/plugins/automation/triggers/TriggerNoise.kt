package app.aaps.plugins.automation.triggers

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.utils.lenientDouble
import app.aaps.core.utils.lenientStringOrNull
import app.aaps.plugins.automation.AutomationStrings
import app.aaps.plugins.automation.elements.Comparator
import app.aaps.plugins.automation.elements.InputDouble
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class TriggerNoise(deps: TriggerDeps) : Trigger(deps) {

    var noiseLevel: InputDouble = InputDouble(0.0, 0.0, 4.0, 1.0, NumberFormat.INTEGER)
    var comparator: Comparator = Comparator(rh)

    private constructor(deps: TriggerDeps, triggerNoise: TriggerNoise) : this(deps) {
        noiseLevel = InputDouble(triggerNoise.noiseLevel)
        comparator = Comparator(rh, triggerNoise.comparator.value)
    }

    fun setValue(value: Double): TriggerNoise {
        noiseLevel.value = value
        return this
    }

    fun comparator(comparator: Comparator.Compare): TriggerNoise {
        this.comparator.value = comparator
        return this
    }

    override suspend fun shouldRun(): Boolean {
        val gv = iobCobCalculator.ads.getBgReadingsDataTableCopy().firstOrNull()
        val level = gv?.takeIf { dateUtil.now() - it.timestamp <= T.mins(7).msecs() }?.noise
        if (level == null) {
            return if (comparator.value == Comparator.Compare.IS_NOT_AVAILABLE) {
                aapsLogger.debug(LTag.AUTOMATION, "Ready for execution: " + friendlyDescription())
                true
            } else {
                aapsLogger.debug(LTag.AUTOMATION, "NOT ready for execution: " + friendlyDescription())
                false
            }
        }
        if (comparator.value.check(level, noiseLevel.value)) {
            aapsLogger.debug(LTag.AUTOMATION, "Ready for execution: " + friendlyDescription())
            return true
        }
        aapsLogger.debug(LTag.AUTOMATION, "NOT ready for execution: " + friendlyDescription())
        return false
    }

    override fun dataJSON(): JsonObject =
        buildJsonObject {
            put("level", noiseLevel.value)
            put("comparator", comparator.value.toString())
        }

    override fun fromJSON(data: String): Trigger {
        val d = jsonOf(data)
        noiseLevel.setValue(d.lenientDouble("level"))
        d.lenientStringOrNull("comparator")?.let { name ->
            Comparator.Compare.entries.firstOrNull { it.name == name }?.let { comparator.setValue(it) }
        }
        return this
    }

    override fun friendlyName(): TextRef = AutomationStrings.triggerNoiseLabel

    override fun friendlyDescription(): String =
        rh.gs(AutomationStrings.triggerNoiseDesc, rh.gs(comparator.value.stringRes), noiseLevel.value)

    override fun composeIcon() = Icons.Filled.GraphicEq

    override fun elementType() = ElementType.AUTOMATION

    override fun duplicate(): Trigger = TriggerNoise(deps, this)
}
