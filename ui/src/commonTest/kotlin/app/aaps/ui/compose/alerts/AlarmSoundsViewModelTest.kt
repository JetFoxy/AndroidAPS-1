package app.aaps.ui.compose.alerts

import app.aaps.core.interfaces.alerts.CustomAlarmSounds
import app.aaps.core.interfaces.alerts.UserAlarmSoundFiles
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.AlarmSoundPlayer
import app.aaps.core.interfaces.notifications.NotificationId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test

class AlarmSoundsViewModelTest {

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeSounds : CustomAlarmSounds {

        val choices = mutableMapOf<NotificationId, String>()

        override fun fileNameFor(id: NotificationId): String? = choices[id]
        override fun set(id: NotificationId, fileName: String?) {
            if (fileName == null) choices.remove(id) else choices[id] = fileName
        }

        override fun referenceCount(fileName: String): Int = choices.values.count { it == fileName }
        override fun referencedFiles(): Set<String> = choices.values.toSet()
    }

    private class FakeFiles : UserAlarmSoundFiles {

        val existing = mutableSetOf<String>()
        var cleaned: Set<String>? = null
        var nextImport: UserAlarmSoundFiles.ImportResult = UserAlarmSoundFiles.ImportResult.NotSupported
        var lastUri: String? = null

        override suspend fun import(uri: String): UserAlarmSoundFiles.ImportResult {
            lastUri = uri
            return nextImport
        }

        override fun exists(fileName: String): Boolean = fileName in existing
        override fun delete(fileName: String) {
            existing.remove(fileName)
        }

        override fun cleanup(keep: Set<String>) {
            cleaned = keep
        }

        override fun exportFiles(names: Set<String>): Map<String, String> = emptyMap()
        override fun restoreFromBackup(files: Map<String, String>) = Unit
    }

    private class FakePlayer : AlarmSoundPlayer {

        var plays = 0
        var lastCustom: String? = null
        var stops = 0
        var sounding = false

        override fun play(sound: AlarmSound, ownerTag: String, postedAtElapsedRealtime: Long, customSound: String?) {
            plays++
            lastCustom = customSound
        }

        override fun stop(ownerTag: String) {
            stops++
        }

        override fun isSounding(): Boolean = sounding
    }

    private val sounds = FakeSounds()
    private val files = FakeFiles()
    private val player = FakePlayer()

    private fun viewModel() = AlarmSoundsViewModel(sounds, files, player)

    private fun row(state: AlarmSoundsViewModel.UiState, id: NotificationId) = state.rows.single { it.id == id }

    @Test
    fun `a note clears itself after a few seconds`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        files.nextImport = UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.TOO_LONG)
        val vm = viewModel()
        vm.onOpen()

        vm.pick(NotificationId.PUMP_ERROR, "content://picked")
        assertThat(vm.uiState.value.note).isEqualTo(AlarmSoundsViewModel.Note.TOO_LONG)

        advanceTimeBy(4_100)
        runCurrent()

        assertThat(vm.uiState.value.note).isNull()
    }

    @Test
    fun `a preview does not preempt a sounding alarm`() {
        player.sounding = true
        val vm = viewModel()
        vm.onOpen()

        vm.onTest(NotificationId.PUMP_ERROR)

        assertThat(player.plays).isEqualTo(0)
        assertThat(vm.uiState.value.note).isEqualTo(AlarmSoundsViewModel.Note.ALARM_ACTIVE)
    }

    @Test
    fun `choosing a file is refused where picking is unsupported`() {
        val vm = AlarmSoundsViewModel(sounds, files, player, filesSupported = false)
        vm.onOpen()

        vm.onChoose(NotificationId.PUMP_ERROR)

        assertThat(vm.uiState.value.pickerTarget).isNull()
        assertThat(vm.uiState.value.note).isEqualTo(AlarmSoundsViewModel.Note.NOT_SUPPORTED)
    }

    @Test
    fun `rows are grouped by category and ordered by name`() {
        val vm = viewModel()
        vm.onOpen()
        val state = vm.uiState.value

        assertThat(state.rows.map { it.category }.distinct()).isEqualTo(state.rows.map { it.category }.distinct().sortedBy { it.ordinal })
        assertThat(state.rows.map { it.id }).isEqualTo(
            state.rows.sortedWith(compareBy({ it.category.ordinal }, { it.id.name })).map { it.id }
        )
        assertThat(state.rows.any { it.id == NotificationId.TOAST_ALARM }).isTrue()
    }

    @Test
    fun `a stored file that does not exist is marked missing`() {
        sounds.set(NotificationId.PUMP_ERROR, "gone.m4a")
        val vm = viewModel()

        vm.onOpen()

        with(row(vm.uiState.value, NotificationId.PUMP_ERROR)) {
            assertThat(fileName).isEqualTo("gone.m4a")
            assertThat(fileExists).isFalse()
        }
        assertThat(files.cleaned).containsExactly("gone.m4a")
    }

    @Test
    fun `reset removes the choice`() {
        sounds.set(NotificationId.PUMP_ERROR, "x.m4a")
        val vm = viewModel()
        vm.onOpen()

        vm.onReset(NotificationId.PUMP_ERROR)

        assertThat(sounds.fileNameFor(NotificationId.PUMP_ERROR)).isNull()
        assertThat(row(vm.uiState.value, NotificationId.PUMP_ERROR).fileName).isNull()
    }

    @Test
    fun `an imported file is stored for the row being picked`() = runBlocking {
        files.nextImport = UserAlarmSoundFiles.ImportResult.Stored("new.m4a")
        files.existing += "new.m4a"
        val vm = viewModel()
        vm.onOpen()

        vm.pick(NotificationId.PUMP_ERROR, "content://picked")

        assertThat(files.lastUri).isEqualTo("content://picked")
        assertThat(sounds.fileNameFor(NotificationId.PUMP_ERROR)).isEqualTo("new.m4a")
        assertThat(row(vm.uiState.value, NotificationId.PUMP_ERROR).fileExists).isTrue()
        assertThat(vm.uiState.value.note).isEqualTo(AlarmSoundsViewModel.Note.STORED)
    }

    @Test
    fun `a rejected import leaves the choice alone and sets a note`() = runBlocking {
        sounds.set(NotificationId.PUMP_ERROR, "old.m4a")
        files.nextImport = UserAlarmSoundFiles.ImportResult.Rejected(UserAlarmSoundFiles.Reason.TOO_LONG)
        val vm = viewModel()
        vm.onOpen()

        vm.pick(NotificationId.PUMP_ERROR, "content://picked")

        assertThat(sounds.fileNameFor(NotificationId.PUMP_ERROR)).isEqualTo("old.m4a")
        assertThat(vm.uiState.value.note).isEqualTo(AlarmSoundsViewModel.Note.TOO_LONG)
    }

    @Test
    fun `test plays the chosen file and stop ends the preview`() {
        sounds.set(NotificationId.PUMP_ERROR, "mine.m4a")
        files.existing += "mine.m4a"
        val vm = viewModel()
        vm.onOpen()

        vm.onTest(NotificationId.PUMP_ERROR)
        assertThat(vm.uiState.value.previewing).isEqualTo(NotificationId.PUMP_ERROR)
        assertThat(player.lastCustom).isEqualTo("mine.m4a")

        vm.onStopPreview()
        assertThat(player.stops).isEqualTo(1)
        assertThat(vm.uiState.value.previewing).isNull()
    }
}
