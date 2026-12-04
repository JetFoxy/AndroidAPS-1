package app.aaps.pump.medlink.data

/**
 * Parses ASCII text responses from the Med-Link dongle into pump state.
 *
 * The dongle formats responses as plain text; individual fields are extracted
 * by keyword matching (same approach as in the original APK).
 */
object MedLinkResponseParser {

    fun tryParse(answer: String, pump: MedLinkPump): String? {
        val trimmed = answer.trim()
        if (trimmed.isBlank()) return null

        // "S" command response — pump state line, e.g.:
        //   "pump running"  / "pump stopped"  / "bolus active"
        return when {
            "pump running" in trimmed  -> { pump.isRunning = true;  pump.isBolusActive = false; trimmed }
            "pump stopped" in trimmed  -> { pump.isRunning = false; pump.isBolusActive = false; trimmed }
            "bolus active" in trimmed  -> { pump.isBolusActive = true; trimmed }
            trimmed.startsWith("batt:") -> { parseBattery(trimmed, pump); trimmed }
            trimmed.startsWith("res:")  -> { parseReservoir(trimmed, pump); trimmed }
            else -> null
        }
    }

    private fun parseBattery(line: String, pump: MedLinkPump) {
        // expected: "batt:1.35"
        line.substringAfter("batt:").trim().toDoubleOrNull()?.let { pump.updateBatteryVoltage(it) }
    }

    private fun parseReservoir(line: String, pump: MedLinkPump) {
        // expected: "res:120.5"
        line.substringAfter("res:").trim().toDoubleOrNull()?.let { pump.updateReservoirLevel(it) }
    }
}
