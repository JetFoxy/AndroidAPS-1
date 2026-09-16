package app.aaps.pump.xindana.connectivity

enum class CnCommandId(val opcode: Byte) {
	// Device commands (request)
	InjectionMealSetting(0x06.toByte()),              // Bolus
	TimeSetting(0x35.toByte()),                       // Time setting (with subtype)
	SerialNumInquire(0x35.toByte()),                  // Serial number (with subtype 0x00)
	TempBasalSetting(0x35.toByte()),                  // TBR (with subtype 0x0A)
	TimeInquire(0x4F.toByte()),                       // Time request
	BigAPSMainInfoInquire(0x54.toByte()),             // Status request

	// Device responses
	InjectionMealSettingResponse(0x86.toByte()),      // Bolus response
	TimeInquireResponse(0x8F.toByte()),               // Time response
	BigAPSMainInfoInquireResponse(0x94.toByte()),     // Status response
	SerialNumInquireResponse(0xB5.toByte()),          // Serial response
	TempBasalSettingResponse(0xB5.toByte()),          // TBR response

	// Other opcodes (placeholder for future use)
	Unknown(0x00.toByte());

	companion object {
		fun fromByte(byte: Byte): CnCommandId = values().firstOrNull { it.opcode == byte } ?: Unknown
	}
}
