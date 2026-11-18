package app.aaps.plugins.source.sibionics

import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationManager

/**
 * Plugin-side driver listener. Owns the notification lifecycle: a recovered link clears the
 * signal-lost warning instead of leaving it up until the next app start.
 */
internal class SibionicsPluginListener(
    private val notifications: NotificationManager,
    private val signalLostText: String,
    private val log: (String) -> Unit,
    private val onValues: (List<SibionicsBleManager.EmittedReading>) -> Unit,
    private val onBatteryLevel: (Int) -> Unit,
) : SibionicsBleManager.Listener {

    @Volatile
    var sensorError = false
        private set

    override fun onReadings(readings: List<SibionicsBleManager.EmittedReading>) {
        notifications.dismiss(NotificationId.SIBIONICS_SENSOR_ERROR)
        notifications.dismiss(NotificationId.SIBIONICS_SIGNAL_LOST)
        sensorError = false
        onValues(readings)
    }

    override fun onStatus(status: String) = log(status)

    override fun onBattery(percent: Int?) = onBatteryLevel(percent ?: 0)

    override fun onError(message: String) {
        sensorError = true
        notifications.post(NotificationId.SIBIONICS_SENSOR_ERROR, message)
    }

    override fun onDisconnected() {
        sensorError = true
        notifications.post(NotificationId.SIBIONICS_SIGNAL_LOST, signalLostText)
    }
}
