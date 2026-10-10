package app.aaps.ui.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.view.Display
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Defers widget refreshes while no display is on, and runs one when the screen comes back (#5246).
 * Nobody sees a home-screen widget with the screen off, but every refresh still loaded state,
 * composed, drew bitmaps and sent them to the launcher.
 *
 * Display state, not PowerManager.isInteractive: a foldable can show widgets on its cover screen
 * while the main one is off (#4608), and any display being on counts. A singleton, because
 * WidgetUpdaterImpl is not one, and the deferred flag and the receiver must exist once.
 */
@SingleIn(AppScope::class)
@Inject
class WidgetScreenGate(private val context: Context) {

    private val deferred = AtomicBoolean(false)
    private val receiverRegistered = AtomicBoolean(false)

    /** Unknown counts as on: never hide a widget because the check itself failed. */
    private fun anyDisplayOn(): Boolean =
        context.getSystemService(DisplayManager::class.java)?.displays?.any { it.state == Display.STATE_ON } ?: true

    /** True when the update should run now. Otherwise it is remembered and [onScreenOn] runs once at the next screen-on. */
    fun admit(from: String, onScreenOn: () -> Unit): Boolean {
        if (from == WIDGET_CONFIGURE || anyDisplayOn()) return true
        deferred.set(true)
        if (receiverRegistered.compareAndSet(false, true)) {
            // SCREEN_ON cannot be declared in the manifest; it reaches runtime receivers only.
            context.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (deferred.getAndSet(false)) onScreenOn()
                }
            }, IntentFilter(Intent.ACTION_SCREEN_ON), Context.RECEIVER_NOT_EXPORTED)
        }
        return false
    }

    companion object {

        const val WIDGET_CONFIGURE = "WidgetConfigure"
    }
}
