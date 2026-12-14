package app.aaps.plugins.source.sibionics

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SibionicsQrDecoderTest {

    @Test
    fun decodesAnEncodedQrValue() {
        val payload = "HELLO-QR-123"
        val matrix = MultiFormatWriter().encode(payload, BarcodeFormat.QR_CODE, 256, 256)
        val pixels = IntArray(256 * 256)
        for (y in 0 until 256) {
            for (x in 0 until 256) {
                pixels[y * 256 + x] = if (matrix[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
        }
        assertEquals(payload, SibionicsQrDecoder.decode(pixels, 256, 256))
    }

    @Test
    fun largePhotosAreDownsampledToTheDecodeLimit() {
        assertEquals(2, SibionicsQrDecoder.sampleSizeFor(4000, 3000, maxSide = 2048))
        assertEquals(4, SibionicsQrDecoder.sampleSizeFor(8000, 4000, maxSide = 2048))
        assertEquals(1, SibionicsQrDecoder.sampleSizeFor(1000, 800, maxSide = 2048))
    }

    @Test
    fun blankBitmapIsRejected() {
        assertNull(SibionicsQrDecoder.decode(IntArray(64 * 64), 64, 64))
    }

    @Test
    fun sibionics2QrWithAProbeCodePairsWithoutDecodingSensitivity() {
        val fake = FakePreferences()
        val registry = SibionicsRegistry(fake.prefs)
        val qr = "\u001D0106972831641483112411201726051910LT46241155C\u001D21P22411J6EP"

        val record = registry.addSensorAndStart(qr, "AA:BB:CC:DD:EE:09", null, SibionicsConstants.Variant.SIBIONICS2, null)

        assertTrue(record.sensorId.isNotBlank())
        assertTrue(record.bleName.isNotBlank())
        assertTrue(
            "probe code stored under ${fake.store.keys}",
            fake.store.keys.none { it.contains("probe", ignoreCase = true) },
        )
    }
}
