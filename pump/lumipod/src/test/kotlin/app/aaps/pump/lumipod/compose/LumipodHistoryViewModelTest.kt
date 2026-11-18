package app.aaps.pump.lumipod.compose

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.pump.equil.database.EquilHistoryPump
import app.aaps.pump.equil.database.EquilHistoryPumpDao
import app.aaps.pump.equil.database.EquilHistoryRecordDao
import app.aaps.pump.equil.events.EventEquilDataChanged
import app.aaps.pump.lumipod.LumipodPumpPlugin
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * Unit test for [LumipodHistoryViewModel], the same cases as [app.aaps.pump.equil.compose.EquilHistoryViewModelTest]
 * for the shared history tables. Setting Main to a [StandardTestDispatcher] DEFERS the
 * `rxBus.toFlow(...).launchIn(viewModelScope)` subscription in `init`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class LumipodHistoryViewModelTest {

    @Mock private lateinit var equilHistoryRecordDao: EquilHistoryRecordDao
    @Mock private lateinit var equilHistoryPumpDao: EquilHistoryPumpDao
    @Mock private lateinit var dateUtil: DateUtil
    @Mock private lateinit var aapsLogger: AAPSLogger
    @Mock private lateinit var rxBus: RxBus
    @Mock private lateinit var profileUtil: ProfileUtil

    private val plugin: LumipodPumpPlugin = mock()

    private lateinit var sut: LumipodHistoryViewModel

    @BeforeEach
    fun setUp() {
        MockitoAnnotations.openMocks(this)
        Dispatchers.setMain(StandardTestDispatcher())

        // init evaluates rxBus.toFlow(...) synchronously (before the deferred launchIn) -> must stub
        whenever(rxBus.toFlow(EventEquilDataChanged::class)).thenReturn(emptyFlow())

        sut = LumipodHistoryViewModel(
            equilHistoryRecordDao,
            equilHistoryPumpDao,
            plugin,
            dateUtil,
            aapsLogger,
            rxBus,
            profileUtil
        )
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** A pump history row. Port 4, type 1, level 1 is a pump event with a text, so it gives an Event item. */
    private fun pumpRow(id: Long, index: Int, time: Long, rate: Int = 100, largeRate: Int = 0, withEvent: Boolean = true) =
        EquilHistoryPump().apply {
            this.id = id
            eventIndex = index
            eventTimestamp = time
            this.rate = rate
            this.largeRate = largeRate
            if (withEvent) {
                port = 4
                type = 1
                level = 1
            }
        }

    /**
     * The insert never replaces a row (the row id is generated), so the same pump event can be stored
     * twice. The two copies gave two equal items, and the list crashed on the duplicate key.
     */
    @Test
    fun transformPumpEvents_showsAnEventStoredTwiceOnlyOnce() {
        val event = pumpRow(id = 1, index = 7, time = 1_000_007)
        val copy = pumpRow(id = 2, index = 7, time = 1_000_007)

        val items = sut.transformPumpEvents(listOf(event, copy))

        assertThat(items.filterIsInstance<PumpEventItem.Event>()).hasSize(1)
    }

    /** The list key does not depend on time or content, so two items that look the same still get different keys. */
    @Test
    fun transformPumpEvents_keysStayUniqueWhenTwoEventsLookTheSame() {
        val first = pumpRow(id = 1, index = 5, time = 1_000_000)
        val second = pumpRow(id = 2, index = 6, time = 1_000_000)

        val items = sut.transformPumpEvents(listOf(first, second))

        assertThat(items.filterIsInstance<PumpEventItem.Event>()).hasSize(2)
        assertThat(items.map { it.listKey }).containsNoDuplicates()
    }

    /** Basal changes, a bolus and events from the same rows: every item still has its own key. */
    @Test
    fun transformPumpEvents_givesEveryKindItsOwnKey() {
        val rows = listOf(
            pumpRow(id = 1, index = 1, time = 1_000_001, rate = 100),
            pumpRow(id = 2, index = 2, time = 2_000_002, rate = 100, largeRate = 50, withEvent = false),
            pumpRow(id = 3, index = 3, time = 3_000_003, rate = 200)
        )

        val items = sut.transformPumpEvents(rows)

        assertThat(items.filterIsInstance<PumpEventItem.BasalChange>()).hasSize(2)
        assertThat(items.filterIsInstance<PumpEventItem.Bolus>()).hasSize(1)
        assertThat(items.filterIsInstance<PumpEventItem.Event>()).hasSize(2)
        assertThat(items.map { it.listKey }).containsNoDuplicates()
    }

    /**
     * As a real pump logged them on 2026-11-08. The log has 16 bits for the speed: 12 U/min (115200) is 49664 there.
     * The stored times hold the log index as milliseconds, so a time is a few ms over the whole second.
     */
    @Test
    fun bolusUnits_findsTheSpeedThe16BitsStandFor() {
        // The 0.6 U SMB that went out as 95 steps in 24 s.
        assertThat(LumipodHistoryViewModel.bolusUnits(14250, 24.002)).isWithin(1e-6).of(0.59375)
        // 1 U at 12 U/min.
        assertThat(LumipodHistoryViewModel.bolusUnits(49664, 5.001)).isWithin(1e-6).of(1.0)
        // 1 U at 6 U/min: 57600 fits, but the old read dropped its top bit.
        assertThat(LumipodHistoryViewModel.bolusUnits(57600, 10.001)).isWithin(1e-6).of(1.0)
    }

    /** A bolus from the log shows the units the pump gave, not 43 % of them at 12 U/min. */
    @Test
    fun transformPumpEvents_showsABolusAt12UPerMinWithItsRealSpeed() {
        val rows = listOf(
            // 1 U at 12 U/min: the log reads the speed back as 49664 (16 bits), see bolusUnits.
            pumpRow(id = 1, index = 1, time = 1_000_001, rate = 100, largeRate = 49664, withEvent = false),
            pumpRow(id = 2, index = 2, time = 1_005_002, rate = 100, largeRate = 0, withEvent = false)
        )

        val items = sut.transformPumpEvents(rows)

        // The row formats the amount with the default locale ("1,000" in Russian).
        assertThat(items.filterIsInstance<PumpEventItem.Bolus>().single().amountU.replace(',', '.')).isEqualTo("1.000")
    }
}
