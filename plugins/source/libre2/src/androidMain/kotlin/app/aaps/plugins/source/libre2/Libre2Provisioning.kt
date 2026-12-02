package app.aaps.plugins.source.libre2

import android.nfc.Tag
import android.nfc.tech.NfcV
import java.io.IOException

/**
 * Android side of the one-time NFC bootstrap: the only place that touches a [Tag].
 * [submitted] tells a running client that a sensor was just provisioned.
 */
internal object Libre2Provisioning {

    @Volatile
    var submitted: ((Libre2Provisioned) -> Unit)? = null

    fun provision(tag: Tag, activate: Boolean, random: (ByteArray) -> Unit): Libre2Provisioned {
        val nfc = NfcV.get(tag) ?: throw IOException("Sensor does not support NFC-V")
        try {
            nfc.connect()
            return Libre2NfcBootstrap(nfc::transceive, random)
                .provision(tag.id, activate, System.currentTimeMillis() / 1000L)
        } finally {
            runCatching { nfc.close() }
        }
    }
}
