package app.aaps.pump.apex

import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.shared.tests.TestBaseWithProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever

class ApexPluginIconTest : TestBaseWithProfile() {

    @Mock lateinit var commandQueue: CommandQueue
    @Mock lateinit var pump: ApexPump

    @Test
    fun `Apex plugin description provides an icon so quick launch does not fall back to a generic one`() {
        whenever(rh.gs(any<Int>())).thenReturn("")

        val plugin = ApexPumpPlugin(
            aapsLogger, rh, preferences, commandQueue, context, rxBus, fabricPrivacy,
            pumpEnactResultProvider, dateUtil, pump, config, constraintsChecker, profileFunction,
            CoroutineScope(SupervisorJob()), notificationManager
        )

        assertNotNull(plugin.pluginDescription.icon)
    }
}
