package app.aaps.plugins.source.libre2

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import java.io.File

/**
 * Sensor identity and the saved decoder state.
 *
 * Both live outside the preference store on purpose: the enable-streaming record is the sensor's
 * login secret and must never travel in a settings export or backup.
 */
internal class Libre2Store(context: Context) {

    private val pairingPreferences = context.getSharedPreferences("libre2_pairing", Context.MODE_PRIVATE)
    private val directory = context.getDir("libre2", Context.MODE_PRIVATE)
    private val stateFile = File(directory, "state.bin")
    private val stateBackup = File(directory, "state.bin.prev")
    private val stateTemp = File(directory, "state.bin.tmp")

    fun pairing(): Libre2Pairing? {
        val uid = pairingPreferences.decode("uid") ?: return null
        val patchInfo = pairingPreferences.decode("patchInfo") ?: return null
        val auth = pairingPreferences.decode("auth") ?: ByteArray(0)
        val address = pairingPreferences.getString("address", null) ?: return null
        return Libre2Pairing(
            uid = uid,
            patchInfo = patchInfo,
            auth = auth,
            generation2 = pairingPreferences.getBoolean("generation2", true),
            enabledAtSeconds = pairingPreferences.getLong("enabledAtSeconds", 0L),
            sensorStartSeconds = pairingPreferences.getLong("sensorStart", 0L),
            address = address,
        )
    }

    fun savePairing(pairing: Libre2Pairing) {
        pairingPreferences.edit()
            .putString("uid", encode(pairing.uid))
            .putString("patchInfo", encode(pairing.patchInfo))
            .putString("auth", encode(pairing.auth))
            .putBoolean("generation2", pairing.generation2)
            .putLong("enabledAtSeconds", pairing.enabledAtSeconds)
            .putLong("sensorStart", pairing.sensorStartSeconds)
            .putString("address", pairing.address)
            .apply()
    }

    fun clearPairing() {
        pairingPreferences.edit().clear().apply()
    }

    /** The unlock counter must grow on every first-generation login; the sensor rejects reuse. */
    fun nextUnlockCounter(): Int {
        val next = pairingPreferences.getInt("unlockCounter", 0)
        pairingPreferences.edit().putInt("unlockCounter", next + 1).apply()
        return next
    }

    /** A newly paired sensor starts its own counter. */
    fun resetUnlockCounter() {
        pairingPreferences.edit().putInt("unlockCounter", 0).apply()
    }

    /** Null when there is no state or it is not a valid state this backend wrote. */
    fun loadState(): ByteArray? = readValid(stateFile) ?: readValid(stateBackup)

    private fun readValid(file: File): ByteArray? {
        if (!file.isFile) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        return bytes.takeIf {
            it.size == Libre2PersistentState.STATE_SIZE && Libre2PersistentState.validState(it)
        }
    }

    /**
     * Write to a temporary file, sync it and rename it over the old one, keeping the previous
     * state as a backup. A failed rename never removes the only good state.
     */
    fun saveState(state: ByteArray) {
        require(state.size == Libre2PersistentState.STATE_SIZE)
        stateTemp.writeBytes(state)
        java.io.FileOutputStream(stateTemp, true).use { it.fd.sync() }
        if (stateFile.isFile) {
            stateBackup.delete()
            stateFile.renameTo(stateBackup)
        }
        if (!stateTemp.renameTo(stateFile)) {
            if (!stateFile.isFile && stateBackup.isFile) stateBackup.renameTo(stateFile)
            stateTemp.delete()
            throw java.io.IOException("Libre2 state file could not be replaced")
        }
    }

    fun clearState() {
        stateFile.delete()
        stateBackup.delete()
        stateTemp.delete()
    }

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun SharedPreferences.decode(key: String): ByteArray? =
        getString(key, null)?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
}
