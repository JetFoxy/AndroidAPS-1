package app.aaps.pump.apex.connectivity

/**
 * Scan-result matching for the configured pump.
 *
 * Matching used to be a bare `name.startsWith("APEX")` prefix check. After a status=147
 * address wipe the driver re-discovers by name, so a second APEX pump in radio range
 * (2026-11-21 field log: APEX32310111 next to the configured APEX34310237) captured the
 * reconnection attempts and was answered with the stored password — harmless, since the
 * wrong pump rejects it before any command can pass, but it stalls recovery and pollutes
 * the log. Once the user's serial is known, rediscovery must match it exactly; the
 * prefix-only path stays available for first-time pairing, where the serial is only
 * learned from the advertisement itself.
 */
object ApexScanFilter {

    const val NAME_PREFIX = "APEX"

    /**
     * @param deviceName       the advertised device name, may be null
     * @param configuredSerial the configured pump serial ("APEX" suffix), may be blank
     *                         when nothing has been paired yet
     */
    fun isOurPump(deviceName: String?, configuredSerial: String): Boolean {
        if (deviceName == null || !deviceName.startsWith(NAME_PREFIX)) return false
        if (configuredSerial.isBlank()) return true // first-time pairing: accept any APEX device
        return deviceName == NAME_PREFIX + configuredSerial
    }
}
