package app.aaps.pump.medlink.protocol

/**
 * Med-Link ASCII command protocol.
 * Commands are sent as raw string + "\r\n" over BLE characteristic 0000ffe1.
 * Source: reverse engineering of app-full-debug APK (MedLinkCommandType.kt decompiled)
 */
enum class MedLinkCommandType(val raw: String, val needsActivePump: Boolean = false) {
    NoCommand(""),
    GetState("S"),
    StopStartPump("A"),
    Bolus("X", needsActivePump = true),
    BolusAmount("BOLUS", needsActivePump = true),
    StartPump("START", needsActivePump = true),
    StopPump("STOP", needsActivePump = true),
    IsigHistory("I"),
    PreviousIsigHistory("J"),
    BGHistory("C"),
    PreviousBGHistory("P"),
    BolusHistory("H"),
    PreviousBolusHistory("G"),
    ActiveBasalProfile("E"),
    BaseProfile("F"),
    Calibrate("K", needsActivePump = true),
    CalibrateFrequency("U"),
    CalibrateValue("CAL", needsActivePump = true),
    BolusStatus("M"),
    SMBBolus("X", needsActivePump = true),

    /** TBRBolus maps to the same "X" command - there is no dedicated TBR command in the protocol.
     *  TBR is simulated via micro-boluses (>100%) or SUSPEND/REACTIVATE cycles (<100%). */
    TBRBolus("X", needsActivePump = true);

    /** Build the byte array to write to BLE characteristic. */
    fun toBytes(argument: String = ""): ByteArray = "$raw$argument\r\n".toByteArray(Charsets.UTF_8)
}
