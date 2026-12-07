package app.aaps.plugins.source.libre2

import android.content.Intent
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.SecureRandom

/**
 * One-time NFC bootstrap: activate a new sensor, read its FRAM, enable streaming and save the
 * pairing. Nothing here runs periodically; glucose arrives over Bluetooth.
 */
class Libre2SetupActivity : ComponentActivity() {

    private val adapter by lazy { NfcAdapter.getDefaultAdapter(this) }
    private val random = SecureRandom()

    private var onTag: ((Tag) -> Unit)? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Libre2SetupScreen(
                    nfcAvailable = adapter != null,
                    register = { handler -> onTag = handler },
                    random = { bytes -> random.nextBytes(bytes) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val nfc = adapter ?: return
        runCatching {
            nfc.enableReaderMode(
                this,
                { tag -> mainHandler.post { onTag?.invoke(tag) } },
                NfcAdapter.FLAG_READER_NFC_V or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or
                    NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS,
                null,
            )
        }
    }

    override fun onPause() {
        runCatching { adapter?.disableReaderMode(this) }
        super.onPause()
    }

    companion object {
        fun intent(context: android.content.Context): Intent =
            Intent(context, Libre2SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

@Composable
private fun Libre2SetupScreen(
    nfcAvailable: Boolean,
    register: ((Tag) -> Unit) -> Unit,
    random: (ByteArray) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var newSensor by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Text(stringResource(R.string.libre2_setup_title), style = MaterialTheme.typography.headlineSmall)
        Text(
            if (nfcAvailable) stringResource(R.string.libre2_setup_hold) else stringResource(R.string.libre2_setup_nfc_off),
            modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.libre2_setup_new_sensor), modifier = Modifier.weight(1f))
            Switch(checked = newSensor, enabled = !busy, onCheckedChange = { newSensor = it })
        }
        Text(status ?: "", modifier = Modifier.padding(top = 24.dp))
    }

    DisposableEffect(Unit) {
        register { tag ->
            if (!busy) {
                busy = true
                status = context.getString(R.string.libre2_setup_progress)
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        runCatching { Libre2Provisioning.provision(tag, newSensor, random) }
                    }
                    busy = false
                    outcome.onSuccess { provisioned ->
                        val store = Libre2Store(context)
                        store.savePairing(
                            Libre2Pairing(
                                uid = provisioned.uid,
                                patchInfo = provisioned.patchInfo,
                                auth = provisioned.auth,
                                generation2 = provisioned.generation2,
                                enabledAtSeconds = provisioned.enabledAtSeconds,
                                sensorStartSeconds = provisioned.sensorStartSeconds,
                                address = provisioned.address,
                            ),
                        )
                        store.saveState(provisioned.state)
                        Libre2Provisioning.submitted?.invoke(provisioned)
                        status = context.getString(R.string.libre2_setup_done, provisioned.address)
                    }
                    outcome.onFailure { error ->
                        status = context.getString(R.string.libre2_setup_failed, error.message ?: error.javaClass.simpleName)
                    }
                }
            }
        }
        onDispose { register {} }
    }
}
