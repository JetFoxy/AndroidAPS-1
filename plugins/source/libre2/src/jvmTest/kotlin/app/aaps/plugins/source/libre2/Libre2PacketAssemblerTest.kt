package app.aaps.plugins.source.libre2

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Libre2PacketAssemblerTest {

    @Test
    fun `three fragments make one packet`() {
        val assembler = Libre2PacketAssembler()
        val packet = ByteArray(46) { it.toByte() }
        assertNull(assembler.accept(packet.copyOfRange(0, 20), 1_000))
        assertNull(assembler.accept(packet.copyOfRange(20, 38), 1_010))
        assertArrayEquals(packet, assembler.accept(packet.copyOfRange(38, 46), 1_020))
    }

    @Test
    fun `a new first fragment restarts the packet`() {
        val assembler = Libre2PacketAssembler()
        val first = ByteArray(20) { 1 }
        val second = ByteArray(20) { 2 }
        assembler.accept(first, 1_000)
        assertNull(assembler.accept(second, 1_010))
        assertNull(assembler.accept(ByteArray(18), 1_020))
        assertArrayEquals(second + ByteArray(18) + ByteArray(8), assembler.accept(ByteArray(8), 1_030))
    }

    @Test
    fun `a wrong length or a late fragment is dropped`() {
        val assembler = Libre2PacketAssembler(timeoutMs = 5_000)
        assembler.accept(ByteArray(20), 1_000)
        assertNull("wrong middle length", assembler.accept(ByteArray(7), 1_010))
        assembler.accept(ByteArray(20), 2_000)
        assertNull("timed out", assembler.accept(ByteArray(18), 7_100))
        assembler.accept(ByteArray(20), 8_000)
        assertNull("negative time", assembler.accept(ByteArray(18), -1))
    }
}
