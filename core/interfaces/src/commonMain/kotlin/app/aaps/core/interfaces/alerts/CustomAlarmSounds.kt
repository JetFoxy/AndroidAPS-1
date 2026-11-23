package app.aaps.core.interfaces.alerts

import app.aaps.core.interfaces.notifications.NotificationId

interface CustomAlarmSounds {

    fun fileNameFor(id: NotificationId): String?
    fun set(id: NotificationId, fileName: String?)
    fun referenceCount(fileName: String): Int
    fun referencedFiles(): Set<String>

    companion object {

        const val DIR = "alarm_sounds"
        const val MAX_SECONDS = 60
    }
}
