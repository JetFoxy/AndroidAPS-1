package app.aaps.pump.aaruy.protocol

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class AaruyProtocolTest {

    private val key = "Aaruyyiliao12345".toByteArray(Charsets.US_ASCII)

    @Test
    fun `read request frame round-trips`() {
        val wire = AaruyFrameCodec.encode(AaruyCommands.TYPE_READ, AaruyCommands.READ_CURRENT_STATUS, seq = 0x1234)
        assertEquals(AaruyFrameCodec.MAGIC, wire[0])

        val frame = AaruyFrameCodec.decode(wire)
        assertNotNull(frame)
        assertEquals(AaruyCommands.TYPE_READ, frame!!.type)
        assertEquals(AaruyCommands.READ_CURRENT_STATUS, frame.opcode)
        assertEquals(0x1234, frame.seq)
        assertEquals(0, frame.payload.size)
    }

    @Test
    fun `write frame round-trips with payload`() {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val wire = AaruyFrameCodec.encode(AaruyCommands.TYPE_WRITE, AaruyCommands.WRITE_ACTION, seq = 0xFFFF, payload = payload)
        val frame = AaruyFrameCodec.decode(wire)!!
        assertEquals(AaruyCommands.TYPE_WRITE, frame.type)
        assertEquals(AaruyCommands.WRITE_ACTION, frame.opcode)
        assertEquals(0xFFFF, frame.seq)
        assertArrayEquals(payload, frame.payload)
    }

    @Test
    fun `plaintext layout is len type opcode seq`() {
        val payload = byteArrayOf(9, 9, 9)
        val wire = AaruyFrameCodec.encode(AaruyCommands.TYPE_WRITE, 4, seq = 7, payload = payload)
        val encLen = (wire[1].toInt() and 0xFF) or ((wire[2].toInt() and 0xFF) shl 8)
        val ciphertext = wire.copyOfRange(3, 3 + encLen)
        val plain = Cipher.getInstance("AES/ECB/PKCS5Padding")
            .apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES")) }
            .doFinal(ciphertext)
        val bb = ByteBuffer.wrap(plain).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(payload.size + 5, bb.short.toInt() and 0xFFFF)
        assertEquals(AaruyCommands.TYPE_WRITE, bb.get().toInt() and 0xFF)
        assertEquals(4, bb.short.toInt())
        assertEquals(7, bb.short.toInt() and 0xFFFF)
        assertArrayEquals(payload, plain.copyOfRange(7, plain.size))
    }

    @Test
    fun `a corrupt frame decodes to null`() {
        assertNull(AaruyFrameCodec.decode(byteArrayOf(0, 0, 0)))
        assertNull(AaruyFrameCodec.decode(byteArrayOf(AaruyFrameCodec.MAGIC, 10, 0, 1, 2)))
    }

    @Test
    fun `bolus payload round-trips`() {
        val payload = AaruyPayloads.buildBolus(settingTime = 100, total = 1.5, immediate = 1.0, delayMinutes = 30)
        assertEquals(16, payload.size)
        val parsed = AaruyPayloads.parseBolus(payload)
        assertEquals(100, parsed.settingTime)
        assertEquals(1500, parsed.bolus)
        assertEquals(1000, parsed.bolusNow)
        assertEquals(30, parsed.bolusDelayTime)
    }

    @Test
    fun `temp basal payload round-trips`() {
        val set = AaruyPayloads.buildTempBasal(settingTime = 5, set = true, rate = 0.8, durationMinutes = 60)
        assertEquals(9, set.size)
        assertEquals(AaruyPayloads.TempBasalSetting(5, 1, 800, 60), AaruyPayloads.parseTempBasal(set))

        val cancel = AaruyPayloads.buildTempBasal(settingTime = 6, set = false, rate = 0.0, durationMinutes = 0)
        assertEquals(AaruyPayloads.TempBasalSetting(6, 0, 0, 0), AaruyPayloads.parseTempBasal(cancel))
    }

    @Test
    fun `current status basal running parses`() {
        val payload = ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(1000)      // settingTime
            .putShort(1200)    // remainAmount
            .put(1)            // runningStatus = basal
            .put(2)            // index
            .putShort(800)     // curValue
            .putShort(45)      // remainTime
            .putShort(15)      // runningTime
            .array()
        val status = AaruyPayloads.parseCurrentStatus(payload)
        assertEquals(1000, status.settingTime)
        assertEquals(1200, status.remainAmount)
        assertEquals(1, status.runningStatus)
        assertEquals(AaruyPayloads.BasalValue(2, 800, 45, 15, null), status.basalValue)
        assertNull(status.bolusValue)
    }

    @Test
    fun `current status bolus parses`() {
        val payload = ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(2000).putShort(500).put(3)
            .put(1).putShort(250).putShort(0).putShort(10)
            .array()
        val status = AaruyPayloads.parseCurrentStatus(payload)
        assertEquals(3, status.runningStatus)
        assertEquals(AaruyPayloads.BolusValue(1, 250, 0, 10, null), status.bolusValue)
    }

    @Test
    fun `basic param round-trips`() {
        val param = AaruyPayloads.BasicParamSetting(settingTime = 42, maxBasal = 2500, maxBolus = 12000, pumpType = 2)
        val bytes = AaruyPayloads.buildBasicParam(param)
        assertEquals(32, bytes.size)
        val parsed = AaruyPayloads.parseBasicParam(bytes)
        assertEquals(42, parsed.settingTime)
        assertEquals(2500, parsed.maxBasal)
        assertEquals(12000, parsed.maxBolus)
        assertEquals(2, parsed.pumpType)
        assertEquals(25, parsed.precision)
    }

    @Test
    fun `report device parses`() {
        val payload = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(7).put(1).put(6).putShort(1234)
            .array()
        assertEquals(AaruyPayloads.ReportDeviceInfo(7, 1, 6, 1234), AaruyPayloads.parseReportDevice(payload))
    }

    @Test
    fun `setup basal payload has header and 3-byte segments`() {
        val info = AaruyPayloads.BasalInfo(
            injectPerDay = 12.0,
            segment = 1,
            totalArea = 3,
            items = listOf(
                AaruyPayloads.BasalItem(0, 500),
                AaruyPayloads.BasalItem(8, 750)
            )
        )
        val bytes = AaruyPayloads.buildSetupBasal(settingTime = 9, totalBasal = 1, curIndex = 0, info = info)
        assertEquals(8 + 4 + 6, bytes.size)
        // injectPerDay is transmitted as value * 10: 12.0 -> 120
        assertEquals(120, (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8))
        val parsed = AaruyPayloads.parseBasalInfo(bytes.copyOfRange(8, bytes.size))
        assertEquals(12.0, parsed.injectPerDay)
        assertEquals(1, parsed.segment)
        assertEquals(3, parsed.totalArea)
        assertEquals(listOf(AaruyPayloads.BasalItem(0, 500), AaruyPayloads.BasalItem(8, 750)), parsed.items)
    }

    @Test
    fun `action extended and plain`() {
        assertArrayEquals(
            byteArrayOf(9, 0, 0, 0, AaruyCommands.ACTION_PUSH_POSITION.toByte()),
            AaruyPayloads.buildAction(settingTime = 9, action = AaruyCommands.ACTION_PUSH_POSITION)
        )
        assertArrayEquals(
            byteArrayOf(9, 0, 0, 0, AaruyCommands.ACTION_NEEDLE_PUSH_AIR.toByte(), 2),
            AaruyPayloads.buildAction(settingTime = 9, action = AaruyCommands.ACTION_NEEDLE_PUSH_AIR, extra = 2, extendedPayload = true)
        )
    }
}
