package app.aaps.pump.lumipod.ui.fill

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewStub
import android.widget.Button
import android.widget.TextView
import app.aaps.pump.lumipod.R
import dagger.android.support.DaggerFragment

abstract class LumipodWizardBaseFragment : DaggerFragment() {

    protected abstract val contentLayoutId: Int

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.lumipod_wizard_base, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.findViewById<ViewStub>(R.id.lumipod_wizard_content).apply {
            layoutResource = contentLayoutId
            inflate()
        }
        view.findViewById<Button>(R.id.lumipod_wizard_cancel).setOnClickListener {
            (activity as? LumipodFillActivity)?.exitActivityAfterConfirmation()
        }
    }

    protected fun setWizardStep(textRes: Int) {
        view?.findViewById<TextView>(R.id.lumipod_wizard_progress)?.setText(textRes)
    }

    override fun onDestroyView() {
        view?.findViewById<Button>(R.id.lumipod_wizard_cancel)?.setOnClickListener(null)
        super.onDestroyView()
    }
}
