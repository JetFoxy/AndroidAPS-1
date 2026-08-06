package app.aaps.pump.lumipod.ui.pair

import android.os.Bundle
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.ui.activities.TranslatedDaggerAppCompatActivity
import app.aaps.core.ui.dialogs.OKDialog
import app.aaps.pump.lumipod.R
import javax.inject.Inject

class LumipodPairActivity : TranslatedDaggerAppCompatActivity() {

    @Inject lateinit var rh: ResourceHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.lumipod_pair_activity)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.fragment_container, LumipodPairFragment())
                .commit()
        }
    }

    fun exitActivityAfterConfirmation() {
        OKDialog.showConfirmation(
            this,
            rh.gs(app.aaps.pump.equil.R.string.equil_common_wizard_exit_confirmation_text),
            { finish() },
            null
        )
    }
}
