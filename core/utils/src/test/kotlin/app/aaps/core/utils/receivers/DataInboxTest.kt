package app.aaps.core.utils.receivers

import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.times
import org.mockito.kotlin.verify

class DataInboxTest {

    @Mock lateinit var workManager: WorkManager
    private lateinit var dataInbox: DataInbox

    private val testInbox = object : Inbox<String>("test-inbox", ListenableWorker::class.java) {}

    @BeforeEach
    fun setup() {
        MockitoAnnotations.openMocks(this)
        dataInbox = DataInbox(workManager)
    }

    @Test
    fun `putAndEnqueue enqueues worker on first put`() {
        dataInbox.putAndEnqueue(testInbox, "value1")

        verify(workManager, times(1)).enqueueUniqueWork(
            eq("test-inbox"),
            eq(ExistingWorkPolicy.APPEND_OR_REPLACE),
            any<OneTimeWorkRequest>()
        )
    }

    @Test
    fun `putAndEnqueue does not enqueue additional workers while first is still pending`() {
        dataInbox.putAndEnqueue(testInbox, "value1")
        dataInbox.putAndEnqueue(testInbox, "value2")
        dataInbox.putAndEnqueue(testInbox, "value3")

        // Bug: enqueues one worker per put call → times(3)
        // Fix: pending flag prevents re-enqueue → times(1)
        verify(workManager, times(1)).enqueueUniqueWork(any(), any(), any<OneTimeWorkRequest>())
    }

    @Test
    fun `drain clears pending flag so next put enqueues a new worker`() {
        dataInbox.putAndEnqueue(testInbox, "value1")   // enqueues worker #1
        dataInbox.drain(testInbox)                     // worker drains queue, flag cleared
        dataInbox.putAndEnqueue(testInbox, "value2")   // should enqueue worker #2

        verify(workManager, times(2)).enqueueUniqueWork(any(), any(), any<OneTimeWorkRequest>())
    }

    @Test
    fun `drain returns all accumulated values`() {
        dataInbox.putAndEnqueue(testInbox, "a")
        dataInbox.putAndEnqueue(testInbox, "b")
        dataInbox.putAndEnqueue(testInbox, "c")

        val drained = dataInbox.drain(testInbox)

        assert(drained == listOf("a", "b", "c"))
    }
}
