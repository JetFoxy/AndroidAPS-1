package app.aaps.pump.lumipod.ui.fill

import android.app.Activity
import android.content.Context
import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.ui.compose.MetroAppCompatActivity
import app.aaps.core.ui.locale.LocaleHelper
import app.aaps.pump.equil.R as EquilR
import app.aaps.pump.lumipod.R
import dev.zacsweers.metro.Inject

class LumipodFillActivity : MetroAppCompatActivity() {

    // MetroAppCompatActivity does not apply the language chosen in AAPS settings, so text read from
    // layouts (not through ResourceHelper) followed the phone's language instead.
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    @Inject lateinit var rh: ResourceHelper
    private var completed = false

    fun markCompleted() {
        completed = true
    }

    fun exitActivityAfterConfirmation() {
        if (completed) {
            setResult(Activity.RESULT_OK)
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setMessage(rh.gs(EquilR.string.equil_common_wizard_exit_confirmation_text))
            .setPositiveButton(app.aaps.core.ui.R.string.ok) { _, _ ->
                setResult(Activity.RESULT_CANCELED)
                finish()
            }
            .setNegativeButton(app.aaps.core.ui.R.string.cancel, null)
            .show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.lumipod_fill_activity)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.fragment_container, LumipodFillFragment())
                .commit()
        }
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    exitActivityAfterConfirmation()
                }
            }
        )
    }
}
