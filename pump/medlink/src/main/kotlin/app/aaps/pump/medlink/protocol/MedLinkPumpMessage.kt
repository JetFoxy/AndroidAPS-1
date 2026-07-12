package app.aaps.pump.medlink.protocol

/**
 * Container for a single Med-Link BLE command.
 *
 * @param commandType   which ASCII command to send
 * @param argument      optional argument appended to raw command (e.g. "  5.5" for bolus)
 * @param btSleepMs     delay after sending before processing response (RF round-trip time)
 */
data class MedLinkPumpMessage(
    val commandType: MedLinkCommandType,
    val argument: String = "",
    val btSleepMs: Long = 1000L,
) {
    fun toBytes(): ByteArray = commandType.toBytes(argument)
}
