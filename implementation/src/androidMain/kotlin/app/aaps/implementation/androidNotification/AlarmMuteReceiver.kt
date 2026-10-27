package app.aaps.implementation.androidNotification

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.objects.workflow.MetroBroadcastReceiver
import dev.zacsweers.metro.Inject

/**
 * Handles the actions on the background alarm notification: "Mute" silences every audible alarm (the
 * looping [app.aaps.core.interfaces.notifications.AlarmSoundPlayer] plus the alarm notifications) via
 * [UiInteraction.stopAlarm], and "Mute 5 min" does the same but asks to be woken again after five
 * minutes. Without the activity in the foreground the notification is the user's only surface.
 *
 * The re-alarm is a [AlarmManager.setAlarmClock] alarm rather than an in-process delay: the process
 * may be gone long before the five minutes are up, and an alarm the user snoozed has to come back.
 * It is the permission-free exact-alarm form AAPS already uses for the screen wake (see
 * `AlarmNotificationManager.scheduleScreenWakeAndLaunch`), and it fires to this same receiver with
 * [EXTRA_REALARM] set.
 *
 * The same silencing runs when the user swipes the notification away ([EXTRA_SWIPED]): since Android 14
 * even an ongoing notification can be swiped, and the looping sound must not outlive it (#5338).
 *
 * A manifest [BroadcastReceiver] is not injected by the system, so it asks the graph itself - the
 * same way the other receivers in this module do.
 */
class AlarmMuteReceiver : MetroBroadcastReceiver() {

    @Inject lateinit var uiInteraction: UiInteraction
    @Inject lateinit var aapsLogger: AAPSLogger

    companion object {

        /** Minutes "Mute 5 min" stays quiet, matching ErrorActivity's button of the same name. */
        const val SNOOZE_MINUTES = 5

        const val EXTRA_SNOOZE_MINUTES = "snoozeMinutes"

        /** True when the user swiped the notification away instead of pressing Mute. Only changes the log. */
        const val EXTRA_SWIPED = "app.aaps.implementation.alarmMute.swiped"
        const val EXTRA_STATUS = "status"
        const val EXTRA_TITLE = "title"
        const val EXTRA_SOUND = "sound"
        private const val EXTRA_REALARM = "realarm"

        private const val REALARM_REQUEST_CODE = 4716
        private const val REALARM_SHOW_REQUEST_CODE = 4717
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        handle(context, intent)
    }

    /** The logic, separated from [onReceive] so it can be tested without the Metro graph. */
    internal fun handle(context: Context, intent: Intent) {
        if (intent.getBooleanExtra(EXTRA_REALARM, false)) {
            uiInteraction.runAlarm(
                status = intent.getStringExtra(EXTRA_STATUS).orEmpty(),
                title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
                sound = intent.getStringExtra(EXTRA_SOUND)?.let { name -> AlarmSound.entries.firstOrNull { it.name == name } }
            )
            return
        }
        val swiped = intent.getBooleanExtra(EXTRA_SWIPED, false)
        uiInteraction.stopAlarm(if (swiped) "Notification swiped away" else "Notification mute action")
        val snoozeMinutes = intent.getIntExtra(EXTRA_SNOOZE_MINUTES, 0)
        if (snoozeMinutes > 0) scheduleRealarm(context, intent, snoozeMinutes)
    }

    private fun scheduleRealarm(context: Context, intent: Intent, snoozeMinutes: Int) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        // The alarm-clock "show" intent: tapping the pending alarm in the shade opens the app.
        val show = PendingIntent.getActivity(
            context, REALARM_SHOW_REQUEST_CODE,
            Intent(context, uiInteraction.mainActivity.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val realarm = PendingIntent.getBroadcast(
            context, REALARM_REQUEST_CODE,
            Intent(context, AlarmMuteReceiver::class.java).apply {
                putExtra(EXTRA_REALARM, true)
                putExtra(EXTRA_STATUS, intent.getStringExtra(EXTRA_STATUS))
                putExtra(EXTRA_TITLE, intent.getStringExtra(EXTRA_TITLE))
                putExtra(EXTRA_SOUND, intent.getStringExtra(EXTRA_SOUND))
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val triggerAt = System.currentTimeMillis() + snoozeMinutes.toLong() * 60_000L
        am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, show), realarm)
        aapsLogger.debug(LTag.NOTIFICATION, "Alarm muted for ${snoozeMinutes}m; re-arming at $triggerAt")
    }
}
