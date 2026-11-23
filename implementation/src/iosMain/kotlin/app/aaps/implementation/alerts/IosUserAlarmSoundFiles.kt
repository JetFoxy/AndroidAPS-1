package app.aaps.implementation.alerts

import app.aaps.core.interfaces.alerts.UserAlarmSoundFiles
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn

@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
class IosUserAlarmSoundFiles : UserAlarmSoundFiles {

    override suspend fun import(uri: String): UserAlarmSoundFiles.ImportResult = UserAlarmSoundFiles.ImportResult.NotSupported
    override fun exists(fileName: String): Boolean = false
    override fun delete(fileName: String) = Unit
    override fun cleanup(keep: Set<String>) = Unit
    override fun exportFiles(names: Set<String>): Map<String, String> = emptyMap()
    override fun restoreFromBackup(files: Map<String, String>) = Unit
}
