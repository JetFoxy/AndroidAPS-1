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

        verify(workManager, times(1)).enqueueUniqueWork(any(), any(), any<OneTimeWorkRequest>())
    }

    @Test
    fun `drain clears pending flag so next put enqueues a new worker`() {
        dataInbox.putAndEnqueue(testInbox, "value1")
        dataInbox.drain(testInbox)
        dataInbox.putAndEnqueue(testInbox, "value2")

        verify(workManager, times(2)).enqueueUniqueWork(any(), any(), any<OneTimeWorkRequest>())
    }

    @Test
    fun `drain returns all accumulated values in order`() {
        dataInbox.putAndEnqueue(testInbox, "a")
        dataInbox.putAndEnqueue(testInbox, "b")
        dataInbox.putAndEnqueue(testInbox, "c")

        val drained = dataInbox.drain(testInbox)

        assert(drained == listOf("a", "b", "c")) { "Expected [a, b, c] but got $drained" }
    }

    @Test
    fun `requeue inserts values at front ahead of newly-arrived values`() {
        // new value arrived while worker was processing
        dataInbox.putAndEnqueue(testInbox, "new")
        // worker re-queues items it couldn't commit
        dataInbox.requeue(testInbox, listOf("cancelled1", "cancelled2"))

        val drained = dataInbox.drain(testInbox)
        assert(drained == listOf("cancelled1", "cancelled2", "new")) {
            "Requeued values must come before newly-arrived values, got $drained"
        }
    }

    @Test
    fun `requeue enqueues a worker`() {
        dataInbox.drain(testInbox)             // clear pending flag first
        dataInbox.requeue(testInbox, listOf("x"))

        verify(workManager, times(1)).enqueueUniqueWork(any(), any(), any<OneTimeWorkRequest>())
    }
}
