package app.aaps.implementation.alerts

import app.aaps.core.interfaces.alerts.CustomAlarmSounds
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.Preferences
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class CustomAlarmSoundsImpl(
    private val aapsLogger: AAPSLogger,
    private val preferences: Preferences
) : CustomAlarmSounds {

    override fun fileNameFor(id: NotificationId): String? = read()[id.name]

    override fun referencedFiles(): Set<String> = read().values.toSet()

    override fun referenceCount(fileName: String): Int = read().values.count { it == fileName }

    override fun set(id: NotificationId, fileName: String?) {
        val current = read().toMutableMap()
        if (fileName.isNullOrBlank()) current.remove(id.name)
        else current[id.name] = fileName
        if (current.isEmpty()) preferences.put(StringKey.AlarmCustomSounds, "")
        else preferences.put(
            StringKey.AlarmCustomSounds,
            buildJsonObject { current.entries.sortedBy { it.key }.forEach { (key, value) -> put(key, value) } }.toString()
        )
    }

    private fun read(): Map<String, String> {
        val raw = preferences.get(StringKey.AlarmCustomSounds)
        if (raw.isBlank()) return emptyMap()
        return runCatching<Map<String, String>> {
            val parsed: Map<String, String> = Json.parseToJsonElement(raw).jsonObject.entries
                .associate { entry -> entry.key to entry.value.jsonPrimitive.content }
            parsed.filterValues { value -> value.isNotBlank() }
                .filterKeys { key -> NotificationId.entries.any { it.name == key } }
        }.getOrElse {
            aapsLogger.error(LTag.CORE, "Cannot read alarm_custom_sounds, using built-in sounds", it)
            emptyMap()
        }
    }
}
