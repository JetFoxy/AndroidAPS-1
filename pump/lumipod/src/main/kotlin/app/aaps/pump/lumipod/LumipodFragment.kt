package app.aaps.pump.lumipod

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.fragment.app.Fragment
import app.aaps.core.interfaces.di.injectMetroMembers
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.ui.pair.LumipodPairActivity
import app.aaps.pump.lumipod.ui.fill.LumipodFillActivity
import dev.zacsweers.metro.Inject

/**
 * Pairing-only status screen for the Lumipod driver (see [LumipodPumpPlugin] doc — this build
 * does not implement delivery yet). Shows pod address if paired, otherwise a Pair button.
 */
class LumipodFragment : Fragment() {

    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var equilManager: EquilManager

    private var statusText: TextView? = null
    private var pairButton: Button? = null
    private var fillButton: Button? = null

    override fun onAttach(context: Context) {
        context.injectMetroMembers(this)
        super.onAttach(context)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.lumipod_fragment, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        statusText = view.findViewById(R.id.lumipod_status_text)
        pairButton = view.findViewById(R.id.lumipod_pair_button)
        fillButton = view.findViewById(R.id.lumipod_fill_button)
        pairButton?.setOnClickListener {
            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod: launching pair screen")
            startActivity(Intent(context, LumipodPairActivity::class.java))
        }
        fillButton?.setOnClickListener {
            startActivity(Intent(context, LumipodFillActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        val address = equilManager.equilState?.address
        statusText?.text = if (address.isNullOrEmpty()) {
            fillButton?.isEnabled = false
            rh.gs(R.string.lumipod_not_paired)
        } else {
            fillButton?.isEnabled = true
            rh.gs(R.string.lumipod_paired_status, equilManager.equilState?.serialNumber ?: "", address)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        pairButton?.setOnClickListener(null)
        fillButton?.setOnClickListener(null)
        statusText = null
        pairButton = null
        fillButton = null
    }
}
