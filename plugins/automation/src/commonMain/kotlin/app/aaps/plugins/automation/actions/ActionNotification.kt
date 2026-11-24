package app.aaps.plugins.automation.actions

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import app.aaps.core.data.model.TE
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.alerts.UserAlarmSoundFiles
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.AlarmSoundPlayer
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventRefreshOverview
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.objects.extensions.asAnnouncement
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.utils.lenientString
import app.aaps.plugins.automation.AutomationStrings
import app.aaps.plugins.automation.elements.InputString
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class ActionNotification(
    aapsLogger: AAPSLogger,
    rh: TextResolver,
    pumpEnactResultProvider: () -> PumpEnactResult,
    private val rxBus: RxBus,
    private val notificationManager: NotificationManager,
    private val persistenceLayer: PersistenceLayer,
    private val dateUtil: DateUtil,
    private val userAlarmSoundFiles: UserAlarmSoundFiles,
    private val alarmSoundPlayer: AlarmSoundPlayer
) : Action(aapsLogger, rh, pumpEnactResultProvider) {

    companion object {

        /** No sound, the behaviour this action had before sounds were selectable. */
        const val SOUND_NONE = ""

        /** The built-in AAPS alarm sound. Any other non-empty value is a stored file name. */
        const val SOUND_ALARM = "alarm"
    }

    var text = InputString()

    /** [SOUND_NONE], [SOUND_ALARM], or a file name inside `alarm_sounds`. */
    var sound: String = SOUND_NONE

    /** Original file name of [sound] for the editor; empty for the built-in choice. */
    var soundLabel: String = ""

    fun soundExists(): Boolean = sound == SOUND_ALARM || (sound != SOUND_NONE && userAlarmSoundFiles.exists(sound))

    suspend fun importSound(uri: String): UserAlarmSoundFiles.ImportResult {
        val result = userAlarmSoundFiles.import(uri)
        if (result is UserAlarmSoundFiles.ImportResult.Stored) {
            sound = result.fileName
            soundLabel = userAlarmSoundFiles.displayName(uri) ?: ""
        }
        return result
    }

    fun canPreview(): Boolean = !alarmSoundPlayer.isSounding()

    fun playSound() {
        if (alarmSoundPlayer.isSounding()) return
        alarmSoundPlayer.play(
            sound = AlarmSound.ALARM,
            ownerTag = AlarmSoundPlayer.OWNER_PREVIEW,
            customSound = sound.takeIf { it != SOUND_NONE && it != SOUND_ALARM }
        )
    }

    fun stopSound() = alarmSoundPlayer.stop(AlarmSoundPlayer.OWNER_PREVIEW)

    override fun friendlyName(): TextRef = CoreUiStrings.notification
    override fun shortDescription(): String = rh.gs(AutomationStrings.notification_message, text.value)
    override fun composeIcon() = Icons.Filled.Notifications
    override fun elementType() = ElementType.ANNOUNCEMENT

    override suspend fun doAction(): PumpEnactResult {
        if (sound == SOUND_NONE) notificationManager.post(NotificationId.AUTOMATION_MESSAGE, text.value)
        else notificationManager.postWithCustomSound(
            id = NotificationId.AUTOMATION_MESSAGE,
            text = text.value,
            level = NotificationLevel.URGENT,
            validMinutes = 0,
            sound = AlarmSound.ALARM,
            customSound = sound.takeIf { it != SOUND_ALARM }
        )
        persistenceLayer.insertPumpTherapyEventIfNewByTimestamp(
            therapyEvent = TE.asAnnouncement(text.value),
            timestamp = dateUtil.now(),
            action = app.aaps.core.data.ue.Action.TREATMENT,
            source = Sources.Automation,
            note = text.value,
            listValues = listOf()
        )
        rxBus.send(EventRefreshOverview("ActionNotification"))
        return pumpEnactResultProvider().success(true).comment(CoreUiStrings.ok)
    }

    override fun toJSON(): String =
        buildJsonObject {
            put("type", this@ActionNotification::class.simpleName)
            put("data", buildJsonObject { put("text", text.value); put("sound", sound); put("soundLabel", soundLabel) })
        }.toString()

    override fun fromJSON(data: String): Action {
        val o = jsonOf(data)
        text.value = o.lenientString("text", "")
        sound = o.lenientString("sound", SOUND_NONE)
        soundLabel = o.lenientString("soundLabel", "")
        return this
    }

    override fun hasDialog(): Boolean = true

    override fun isValid(): Boolean = text.value.isNotEmpty()
}