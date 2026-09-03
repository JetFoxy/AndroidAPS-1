package app.aaps.pump.lumipod

import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.objects.profile.ProfileSealed
import app.aaps.pump.equil.data.RunMode
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.equil.manager.command.BaseCmd
import app.aaps.pump.lumipod.manager.LumipodCommandOwner
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.pump.lumipod.manager.LumipodReservoirFilter
import app.aaps.pump.lumipod.manager.command.CmdBasalSet
import app.aaps.pump.lumipod.manager.command.CmdSettingGet
import app.aaps.pump.lumipod.manager.command.CmdSettingSet
import app.aaps.shared.tests.TestBaseWithProfile
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * PLAN P.4: `CmdSettingSet` used to have a constructor that synthesised the whole 20-byte
 * settings blob from hardcoded constants, wired into `setNewBasalProfile()` and
 * `resendPumpSettings()`. Every profile switch and every max-bolus/max-basal change therefore
 * silently rewrote six pump settings on the pump -- including resetting the low-insulin alarm
 * threshold (PLAN P.1) to 10 U -- with no way for a failed read to stop it, because the blind
 * path never read anything in the first place.
 *
 * The fix routes `setNewBasalProfile()` through a real `CmdSettingGet` before ever constructing a
 * `CmdSettingSet` write, and refuses to write at all if that read fails. This test exercises the
 * whole [LumipodPumpPlugin] instance -- rather than the command classes in isolation, as
 * [app.aaps.pump.lumipod.manager.command.CmdSettingSetTest] does -- because "no write is
 * attempted when the read fails" is control flow that lives in the plugin, not in the command
 * payload builders.
 */
class LumipodPumpPluginSettingsReadFailureTest : TestBaseWithProfile() {

    @Mock lateinit var commandQueue: CommandQueue
    @Mock lateinit var equilManager: EquilManager
    @Mock lateinit var pumpSync: PumpSync

    private lateinit var lumipodCommandOwner: LumipodCommandOwner
    private lateinit var plugin: LumipodPumpPlugin

    @BeforeEach
    fun prepareMocks() {
        whenever(rh.gs(any<Int>())).thenReturn("")

        lumipodCommandOwner = LumipodCommandOwner(aapsLogger)
        plugin = LumipodPumpPlugin(
            aapsLogger, rh, preferences, commandQueue, rxBus, context,
            pumpSync, equilManager, lumipodCommandOwner, LumipodOperationalState(), LumipodReservoirFilter(aapsLogger),
            pumpEnactResultProvider, constraintsChecker, dateUtil, notificationManager
        )

        whenever(equilManager.equilState).thenReturn(EquilManager.EquilState().apply { runMode = RunMode.RUN })
        val maxBolusConstraint = mock<Constraint<Double>>()
        whenever(maxBolusConstraint.value()).thenReturn(5.0)
        whenever(constraintsChecker.getMaxBolusAllowed()).thenReturn(maxBolusConstraint)
    }

    @AfterEach
    fun releaseWorker() {
        lumipodCommandOwner.shutdown()
    }

    @Test
    fun `a failed settings read blocks setNewBasalProfile from ever building a write`() = runTest {
        // Simulate the pump link failing to answer CmdSettingGet -- no settings blob comes back,
        // exactly like a BLE timeout or a malformed/short response (CmdSettingGet.settings stays
        // null in both cases -- see CmdSettingGet.parseOperationalResponse).
        whenever(equilManager.executeCmd(any())).thenAnswer { invocation ->
            val cmd = invocation.getArgument<BaseCmd>(0)
            if (cmd is CmdSettingGet) pumpEnactResultProvider.get().success(false).enacted(false).comment("simulated read failure")
            else pumpEnactResultProvider.get().success(true).enacted(true)
        }

        val result = plugin.setNewBasalProfile(ProfileSealed.PP(validProfile.value, validProfile.activePlugin))

        assertFalse(result.success, "setNewBasalProfile must fail when the settings read fails")

        val captor = argumentCaptor<BaseCmd>()
        verify(equilManager, atLeastOnce()).executeCmd(captor.capture())
        assertTrue(captor.allValues.any { it is CmdSettingGet }, "the read must actually have been attempted")
        assertTrue(captor.allValues.none { it is CmdSettingSet }, "no 01 05 write may be attempted when the settings read fails")
        assertTrue(captor.allValues.none { it is CmdBasalSet }, "the basal profile must not be pushed either, since the settings step failed first")
    }

    @Test
    fun `a successful settings read lets the basal and bolus limit write proceed with the threshold preserved`() = runTest {
        // 20-byte settings blob echoing the pump's current state, with the low-insulin threshold
        // (PLAN P.0.1 / P.1) at offset [8:10] = 3200 steps = 20 U.
        val settingsBlob = ByteArray(CmdSettingSet.SETTINGS_SIZE).also {
            it[8] = 0x80.toByte(); it[9] = 0x0c
        }
        var capturedWrittenSettings: ByteArray? = null
        whenever(equilManager.executeCmd(any())).thenAnswer { invocation ->
            when (val cmd = invocation.getArgument<BaseCmd>(0)) {
                is CmdSettingGet -> {
                    cmd.parseOperationalResponse(
                        ByteArray(4) + byteArrayOf(LumipodOperationalCodec.CMD_DATA, LumipodOperationalCodec.SUBTYPE_SETTING) + settingsBlob
                    )
                    pumpEnactResultProvider.get().success(true).enacted(true)
                }

                is CmdSettingSet -> {
                    // buildPayload() is [CMD_SET, SUBTYPE_SETTING] + the 20-byte settings blob this
                    // command actually sends -- the real "01 05" wire write this test inspects.
                    capturedWrittenSettings = cmd.buildPayload().copyOfRange(2, 2 + CmdSettingSet.SETTINGS_SIZE)
                    pumpEnactResultProvider.get().success(true).enacted(true)
                }

                else             -> pumpEnactResultProvider.get().success(true).enacted(true)
            }
        }

        plugin.setNewBasalProfile(ProfileSealed.PP(validProfile.value, validProfile.activePlugin))

        val written = capturedWrittenSettings
        assertNotNull(written, "a successful read must be followed by a CmdSettingSet write")
        assertEquals(
            0x0c80, ((written!![9].toInt() and 0xff) shl 8) or (written[8].toInt() and 0xff),
            "the low-insulin threshold must survive the read-modify-write untouched"
        )
    }
}
