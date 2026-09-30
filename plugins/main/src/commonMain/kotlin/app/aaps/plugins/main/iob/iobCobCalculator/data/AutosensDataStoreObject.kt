package app.aaps.plugins.main.iob.iobCobCalculator.data

import androidx.collection.LongSparseArray
import androidx.collection.size
import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.GV
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.AutosensData
import app.aaps.core.interfaces.aps.AutosensDataStore
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.objects.extensions.fromGv
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.time.Clock

/**
 * In memory store for BG readings, bucketed data and the autosens table.
 *
 * **Everything mutable here is guarded by the single [dataLock] monitor**, including the three
 * property accessors. It is exposed on [AutosensDataStore] because callers need to hold it across
 * compound work - `PrepareGraphDataWorker` sets [bgReadings] and then builds bucketed data from it in
 * one atomic step, and `IobCobCalculatorPlugin` reads several fields together.
 *
 * It did not always work that way. The accessors used `@Synchronized`, which locks `this`, while the
 * compound operations locked [dataLock] and `reset`/`newHistoryData` locked the table object itself.
 * Three monitors that never excluded each other: a reader holding [dataLock] could see a field being
 * written by a thread holding only `this`. Worse, `reset` locked the table and then REPLACED it, so
 * the next thread locked the new object and walked straight in.
 *
 * So: one lock. When adding state here, guard it with [dataLock] too, and never lock an object that
 * is also reassigned.
 */
class AutosensDataStoreObject : AutosensDataStore {

    override val dataLock = AapsLock()
    override var lastUsed5minCalculation: Boolean? = null // true if used 5min bucketed data

    companion object {

        const val IRREGULAR_DATA_SEC = 30L

        // Autosens/COB data (table or stored fallback) older than this is treated as stale and not handed out.
        val MAX_AUTOSENS_AGE_MS = T.mins(11).msecs()

        // Gaps sampled to estimate the source's current reading interval (typicalIntervalMs).
        private const val SAMPLE_SIZE = 30
    }

    // we need to make sure that bucketed_data will always have the same timestamp for correct use of cached values
    // once referenceTime != null all bucketed data should be (x * 5min) from referenceTime
    var referenceTime: Long = -1

    // All three are guarded by [dataLock], the same monitor the compound operations use - see the
    // class comment. They previously used @Synchronized, which locks `this` and therefore excluded
    // nothing that mattered.
    override var bgReadings: List<GV> = listOf() // newest at index 0
        get() = dataLock.withLock { field }
        set(value) { dataLock.withLock { field = value } }

    override var autosensDataTable = LongSparseArray<AutosensData>() // oldest at index 0
        get() = dataLock.withLock { field }
        set(value) { dataLock.withLock { field = value } }

    override var bucketedData: MutableList<InMemoryGlucoseValue>? = null
        get() = dataLock.withLock { field }
        set(value) { dataLock.withLock { field = value } }

    override var statusData: MutableList<InMemoryGlucoseValue>? = null
        get() = dataLock.withLock { field }
        set(value) { dataLock.withLock { field = value } }

    override fun clone(): AutosensDataStore =
        AutosensDataStoreObject().also {
            dataLock.withLock {
                // referenceTime must survive the clone. The calculation clones the live store, works on
                // the copy and then publishes the copy back as the live store, so a dropped anchor means
                // the 5 minute bucket grid is re-anchored to the newest reading on every load. With a
                // 1 minute source the anchor then moves every reading, all bucket timestamps shift, and
                // every cached autosensDataTable entry becomes unreachable (issue #5066).
                it.referenceTime = this.referenceTime
                it.bgReadings = this.bgReadings.toMutableList()
                it.autosensDataTable = LongSparseArray<AutosensData>(this.autosensDataTable.size).apply { putAll(this@AutosensDataStoreObject.autosensDataTable) }
                it.bucketedData = this.bucketedData?.toMutableList()
                it.statusData = this.statusData?.toMutableList()
                // Without it the published clone always starts with null, so createBucketedData never sees
                // a change between the 5 minute and the recalculated path and never clears the stale cache.
                it.lastUsed5minCalculation = this.lastUsed5minCalculation
            }
        }

    override fun getBucketedDataTableCopy(): MutableList<InMemoryGlucoseValue>? = dataLock.withLock { bucketedData?.toMutableList() }
    override fun getStatusDataCopy(): MutableList<InMemoryGlucoseValue>? = dataLock.withLock { (statusData ?: bucketedData)?.toMutableList() }
    override fun getBgReadingsDataTableCopy(): List<GV> = dataLock.withLock { bgReadings.toMutableList() }

    override fun reset() {
        dataLock.withLock { autosensDataTable = LongSparseArray() }
    }

    override fun newHistoryData(time: Long, aapsLogger: AAPSLogger, dateUtil: DateUtil) {
        dataLock.withLock {
            for (index in autosensDataTable.size() - 1 downTo 0) {
                if (autosensDataTable.keyAt(index) > time) {
                    aapsLogger.debug(LTag.AUTOSENS) { "Removing from autosensDataTable: ${dateUtil.dateAndTimeAndSecondsString(autosensDataTable.keyAt(index))}" }
                    autosensDataTable.removeAt(index)
                } else {
                    break
                }
            }
        }
    }

    override fun holdsSameData(gv: GV): Boolean {
        dataLock.withLock {
            val held = bgReadings.firstOrNull { it.id == gv.id } ?: return false
            // Compare by copying the three fields every write touches from the incoming row, then using
            // normal equality. A field list would have to be kept in step with what the calculation
            // reads; this way a field added to GV later is compared without anyone remembering to, and
            // the worst a mistake can do is one recalculation too many, never one too few.
            return held.copy(version = gv.version, dateCreated = gv.dateCreated, ids = gv.ids) == gv
        }
    }

    override fun pruneOlderThan(time: Long, aapsLogger: AAPSLogger, dateUtil: DateUtil) {
        dataLock.withLock {
            val table = autosensDataTable
            // Count first, delete afterwards, and delete downwards. removeAt() only marks the slot and
            // the next size() or keyAt() compacts the array, so removing while walking up would skip
            // every second entry and copy the tail on every step. This is the same direction
            // newHistoryData uses at the other end of the table.
            var doomed = 0
            while (doomed < table.size() && table.keyAt(doomed) < time) doomed++
            if (doomed == 0) return
            for (index in doomed - 1 downTo 0) table.removeAt(index)
            aapsLogger.debug(LTag.AUTOSENS) {
                "Pruned $doomed entries older than ${dateUtil.dateAndTimeAndSecondsString(time)} from autosensDataTable. Left: ${table.size()}"
            }
        }
    }

    // roundup to whole minute
    override fun roundUpTime(time: Long): Long {
        return if (time % 60000 == 0L) time else (time / 60000 + 1) * 60000
    }

    /**
     * Return last valid (>39) InMemoryGlucoseValue from bucketed data or null if db is empty
     *
     * @return InMemoryGlucoseValue or null
     */
    override fun lastBg(): InMemoryGlucoseValue? =
        dataLock.withLock {
            bucketedData?.let { bucketedData ->
                if (bucketedData.isNotEmpty()) bucketedData[0]
                else null
            }
        }

    /**
     * Provide last bucketed InMemoryGlucoseValue or null if none exists within the last 9 minutes
     *
     * @return InMemoryGlucoseValue or null
     */
    override fun actualBg(): InMemoryGlucoseValue? {
        val lastBg = lastBg() ?: return null
        return if (lastBg.timestamp > Clock.System.now().toEpochMilliseconds() - T.mins(9).msecs()) lastBg else null
    }

    override fun actualStatusBg(): InMemoryGlucoseValue? {
        val newest = dataLock.withLock { (statusData ?: bucketedData)?.firstOrNull() } ?: return null
        return if (newest.timestamp > Clock.System.now().toEpochMilliseconds() - T.mins(9).msecs()) newest else null
    }

    override fun lastDataTime(dateUtil: DateUtil): String =
        dataLock.withLock {
            if (autosensDataTable.size() > 0) dateUtil.dateAndTimeAndSecondsString(autosensDataTable.valueAt(autosensDataTable.size() - 1).time)
            else "autosensDataTable empty"
        }

    fun findPreviousTimeFromBucketedData(time: Long): Long? {
        val bData = bucketedData ?: return null
        for (index in bData.indices) {
            if (bData[index].timestamp <= time) return bData[index].timestamp
        }
        return null
    }

    override fun getAutosensDataAtTime(fromTime: Long): AutosensData? {
        dataLock.withLock {
            val now = Clock.System.now().toEpochMilliseconds()
            if (fromTime > now) return null
            val previous = findPreviousTimeFromBucketedData(fromTime) ?: return null
            return autosensDataTable[roundUpTime(previous)]
        }
    }

    // during recalculation autosensDataTable is cleared and not available
    // for providing COB, which is an serious issue in BolusWizard
    // So let save last value after every calculation and use it
    // if autosensDataTable is not available
    var storedLastAutosensResult: AutosensData? = null

    // The stored fallback is only trustworthy while it is recent; hand out null once it ages past the window.
    // Uses the injected clock (not System.currentTimeMillis) so it stays consistent with the table freshness
    // check below and is actually testable.
    private fun freshStoredResult(dateUtil: DateUtil): AutosensData? =
        storedLastAutosensResult?.takeIf { it.time >= dateUtil.now() - MAX_AUTOSENS_AGE_MS }

    override fun getLastAutosensData(reason: String, aapsLogger: AAPSLogger, dateUtil: DateUtil): AutosensData? {
        dataLock.withLock {
            if (autosensDataTable.size() < 1) {
                aapsLogger.debug(LTag.AUTOSENS, "AUTOSENSDATA null: autosensDataTable empty ($reason)")
                return freshStoredResult(dateUtil)
            }
            val data: AutosensData = try {
                autosensDataTable.valueAt(autosensDataTable.size() - 1)
            } catch (_: Exception) {
                // data can be processed on the background
                // in this rare case better return null and do not block UI
                // APS plugin should use getLastAutosensDataSynchronized where the blocking is not an issue
                aapsLogger.error("AUTOSENSDATA null: Exception caught ($reason)")
                return freshStoredResult(dateUtil)
            }
            return if (data.time < dateUtil.now() - MAX_AUTOSENS_AGE_MS) {
                aapsLogger.debug(LTag.AUTOSENS) { "AUTOSENSDATA null: data is old ($reason) size()=${autosensDataTable.size()} lastData=${dateUtil.dateAndTimeAndSecondsString(data.time)}" }
                freshStoredResult(dateUtil)
            } else {
                aapsLogger.debug(LTag.AUTOSENS) { "AUTOSENSDATA ($reason) $data" }
                storedLastAutosensResult = data
                data
            }
        }
    }

    private fun adjustToReferenceTime(someTime: Long): Long {
        if (referenceTime == -1L) {
            referenceTime = someTime
            return someTime
        }
        var diff = abs(someTime - referenceTime)
        diff %= T.mins(5).msecs()
        return if (diff > T.mins(2).plus(T.secs(30)).msecs()) someTime + abs(diff - T.mins(5).msecs()) // Adjust to the future
        else someTime - diff // adjust to the past
    }

    fun isAbout5minData(aapsLogger: AAPSLogger): Boolean {
        dataLock.withLock {
            // One read of the property. Each bgReadings[i] below would otherwise take the lock again.
            val bgReadings = bgReadings
            if (bgReadings.size < 3) return true

            // Only the newest SAMPLE_SIZE gaps: a source's cadence is what it is doing now, not what it
            // did many hours ago. Without this cap, a single 31 second transmitter hiccup anywhere in the
            // whole loaded window (up to 34h) would classify an otherwise steady 5 minute source as "not
            // 5 minute data" for as long as that one reading stays loaded - and, since the recalculated
            // path builds statusData, would keep attaching the SMB-interval loop cadence to a source that
            // never asked for it.
            val sampleCount = minOf(SAMPLE_SIZE, bgReadings.size - 1)
            var totalDiff: Long = 0
            for (i in 1..sampleCount) {
                val bgTime = bgReadings[i].timestamp
                val lastBgTime = bgReadings[i - 1].timestamp
                var diff = lastBgTime - bgTime
                diff %= T.mins(5).msecs()
                if (diff > T.mins(2).plus(T.secs(30)).msecs()) diff -= T.mins(5).msecs()
                totalDiff += diff
                diff = abs(diff)
                if (diff > T.secs(IRREGULAR_DATA_SEC).msecs()) {
                    aapsLogger.debug(LTag.AUTOSENS, "Interval detection: values: ${bgReadings.size} diff: ${diff / 1000}[s] is5minData: false")
                    return false
                }
            }
            val averageDiff = totalDiff / sampleCount / 1000
            val is5minData = averageDiff < 1
            aapsLogger.debug(LTag.AUTOSENS, "Interval detection: values: ${bgReadings.size} averageDiff: $averageDiff[s] is5minData: $is5minData")
            return is5minData
        }
    }

    override fun createBucketedData(aapsLogger: AAPSLogger, dateUtil: DateUtil) {
        val fiveMinData = isAbout5minData(aapsLogger)
        if (lastUsed5minCalculation != null && lastUsed5minCalculation != fiveMinData) {
            // changing mode => clear cache
            aapsLogger.debug("Invalidating cached data because of changed mode.")
            reset()
        }
        lastUsed5minCalculation = fiveMinData
        // Only the recalculated path can put the newest reading between two grid points.
        statusData = null
        if (fiveMinData) createBucketedData5min(aapsLogger, dateUtil) else createBucketedDataRecalculated(aapsLogger, dateUtil)
    }

    fun findNewer(time: Long): GV? {
        val bgReadings = bgReadings
        var lastFound = bgReadings[0]
        if (lastFound.timestamp < time) return null
        for (i in 1 until bgReadings.size) {
            if (bgReadings[i].timestamp == time) return bgReadings[i]
            if (bgReadings[i].timestamp > time) continue
            lastFound = bgReadings[i - 1]
            if (bgReadings[i].timestamp < time) break
        }
        return lastFound
    }

    fun findOlder(time: Long): GV? {
        val bgReadings = bgReadings
        var lastFound = bgReadings[bgReadings.size - 1]
        if (lastFound.timestamp > time) return null
        for (i in bgReadings.size - 2 downTo 0) {
            if (bgReadings[i].timestamp == time) return bgReadings[i]
            if (bgReadings[i].timestamp < time) continue
            lastFound = bgReadings[i + 1]
            if (bgReadings[i].timestamp > time) break
        }
        return lastFound
    }

    private fun createBucketedDataRecalculated(aapsLogger: AAPSLogger, dateUtil: DateUtil) {
        val readings = bgReadings
        if (readings.size < 3) {
            bucketedData = null
            return
        }
        val lastBg = readings[0]
        val adjustedTime = adjustToReferenceTime(lastBg.timestamp)
        // adjustToReferenceTime snaps to the NEAREST grid point, so the newest grid point can land after
        // the newest reading. Dropping to T-5min for that leaves the newest reading out of the bucketed
        // data, and everything reading bucketedData[0] - overview, loop, wear - then runs 5 minutes late
        // for as long as the process lives, because referenceTime survives clone().
        //
        // So keep the grid point and fill it from the newest reading below, the way createBucketedData5min
        // keeps bgReadings[0]. The limit is IRREGULAR_DATA_SEC, the same "still the same 5 minute slot"
        // distance isAbout5minData and filledGap use. Up to that much, bucketedData[0] carries a timestamp
        // ahead of the reading it holds, so actualBg() and isActualBg() read it as up to 30 seconds
        // fresher than it is. That is the price of not being a full 5 minutes stale.
        //
        // A bigger overshoot is a real phase mismatch, not jitter, and still steps back. createBucketedData5min
        // drops the anchor instead when it is that far out; this path has no such re-anchor.
        var currentTime =
            if (adjustedTime - lastBg.timestamp > T.secs(IRREGULAR_DATA_SEC).msecs()) adjustedTime - T.mins(5).msecs()
            else adjustedTime
        aapsLogger.debug("Adjusted time " + dateUtil.dateAndTimeAndSecondsString(currentTime))
        // findNewer() and findOlder() cannot bracket a time that is after every reading, so this bucket is
        // taken from the newest reading and the loop starts one grid point below it.
        val firstBucket = if (currentTime > lastBg.timestamp) {
            val bucket = InMemoryGlucoseValue.fromGv(lastBg).copy(timestamp = currentTime)
            currentTime -= T.mins(5).msecs()
            bucket
        } else null
        val newBucketedData = bucketsDownFrom(readings, currentTime)
        // Only when the loop found something to bucket. On its own this bucket would turn a result that
        // used to be empty into a single point, and GlucoseStatus answers a lone point with delta 0
        // instead of null, so the APS would run on a made up flat trend instead of declining to run.
        if (firstBucket != null && newBucketedData.isNotEmpty()) newBucketedData.add(0, firstBucket)
        bucketedData = newBucketedData

        // The grid above keeps its phase for the autosens cache, so the newest reading is often not in
        // it. The same buckets started at the newest reading are what the grid looked like before the
        // anchor was kept (issue #5066), and what the glucose status needs.
        statusData =
            if (newBucketedData.isEmpty() || newBucketedData[0].timestamp == lastBg.timestamp) null
            else bucketsDownFrom(readings, lastBg.timestamp)
    }

    /**
     * 5 minute buckets from [startTime] down to the oldest reading, newest first.
     *
     * Gives the same readings as [findNewer] and [findOlder] for every bucket, but in one pass. Those
     * two start from an end of the list for every bucket and read the locked [bgReadings] property on
     * every step: about 830,000 steps and 1.3 million lock round trips for a 34 hour window of 1 minute
     * data. Measured on a phone that was 60 ms per pass; this loop takes well under 1 ms.
     */
    private fun bucketsDownFrom(readings: List<GV>, startTime: Long): MutableList<InMemoryGlucoseValue> {
        val newBucketedData = ArrayList<InMemoryGlucoseValue>()
        val lastBg = readings[0]
        val oldest = readings[readings.size - 1]
        val gapThreshold = typicalIntervalMs(readings) + T.secs(IRREGULAR_DATA_SEC).msecs()
        var currentTime = startTime
        // First reading at or before currentTime. The list is newest first and currentTime only goes
        // down, so this index only moves forward.
        var index = 0
        while (true) {
            if (lastBg.timestamp < currentTime || oldest.timestamp > currentTime) break
            while (readings[index].timestamp > currentTime) index++
            val newer: GV
            val older: GV
            if (readings[index].timestamp == currentTime) {
                // Same choice as findNewer and findOlder when several readings share this timestamp.
                newer = if (index == 0 && readings.size > 1 && readings[1].timestamp == currentTime) readings[1] else readings[index]
                var last = index
                while (last + 1 < readings.size && readings[last + 1].timestamp == currentTime) last++
                older = readings[last]
            } else {
                newer = readings[index - 1]
                older = readings[index]
            }
            if (older.timestamp == newer.timestamp) { // direct hit
                newBucketedData.add(InMemoryGlucoseValue.fromGv(newer))
            } else {
                val bgDelta = newer.value - older.value
                val timeDiffToNew = newer.timestamp - currentTime
                // A gap is a value made up across a missing reading, so it depends on how far apart the two
                // readings are, not on how far the grid point is from them. "Nearest reading more than 30 s
                // away" marked two of three buckets on a 3 minute source, and every bucket on a 5 minute
                // source 60 s out of phase with the grid, although no reading was missing. AutoISF skips
                // gap points, so its parabola and duraISF never ran for those sources (issues #3688, #5148).
                //
                // The threshold scales with the source's own interval (gapThreshold, above), not a flat
                // 5 minutes: on a 1 minute source a single missing reading only widens the bracket to 2
                // minutes, well under 5:30, and used to slip through unflagged into a fit that assumes its
                // inputs are real measurements.
                val filledGap = newer.timestamp - older.timestamp > gapThreshold
                val currentBg = newer.value - timeDiffToNew.toDouble() / (newer.timestamp - older.timestamp) * bgDelta
                val newBgReading = InMemoryGlucoseValue(currentTime, currentBg.roundToLong().toDouble(), filledGap = filledGap, sourceSensor = lastBg.sourceSensor)
                newBucketedData.add(newBgReading)
            }
            currentTime -= T.mins(5).msecs()
        }
        return newBucketedData
    }

    /**
     * The source's normal spacing between consecutive readings, estimated once per bucketing pass
     * from up to the newest [SAMPLE_SIZE] gaps rather than from the whole loaded window: cadence can
     * change (a user switching CGM, or a source that becomes irregular), and only the recent behaviour
     * should decide what counts as a gap right now.
     *
     * The median, not the mean: a couple of genuinely missing readings inside the sample would pull a
     * mean upward and make [bucketsDownFrom] blind to exactly the kind of gap it exists to catch.
     */
    internal fun typicalIntervalMs(readings: List<GV>): Long {
        val sampleSize = minOf(SAMPLE_SIZE, readings.size - 1)
        if (sampleSize < 1) return T.mins(5).msecs()
        val gaps = LongArray(sampleSize) { i -> readings[i].timestamp - readings[i + 1].timestamp }
        gaps.sort()
        val mid = sampleSize / 2
        return if (sampleSize % 2 == 1) gaps[mid] else (gaps[mid - 1] + gaps[mid]) / 2
    }

    private fun createBucketedData5min(aapsLogger: AAPSLogger, dateUtil: DateUtil) {
        // One read of the property. Each bgReadings[i] below would otherwise take the lock again.
        val bgReadings = bgReadings
        if (bgReadings.size < 3) {
            bucketedData = null
            return
        }
        val lastBg = bgReadings[0]
        val bData: MutableList<InMemoryGlucoseValue> = ArrayList()
        bData.add(InMemoryGlucoseValue.fromGv(bgReadings[0]))
        aapsLogger.debug(LTag.AUTOSENS) { "Adding. bgTime: ${dateUtil.toISOString(bgReadings[0].timestamp)} lastBgTime: none-first-value ${bgReadings[0]}" }
        var j = 0
        for (i in 1 until bgReadings.size) {
            val bgTime = bgReadings[i].timestamp
            var lastBgTime = bgReadings[i - 1].timestamp
            var elapsedMinutes = (bgTime - lastBgTime) / (60 * 1000)
            when {
                abs(elapsedMinutes) > 8 -> {
                    // interpolate missing data points
                    var lastBgValue = bgReadings[i - 1].value
                    elapsedMinutes = abs(elapsedMinutes)
                    var nextBgTime: Long
                    while (elapsedMinutes > 5) {
                        nextBgTime = lastBgTime - 5 * 60 * 1000
                        j++
                        val gapDelta = bgReadings[i].value - lastBgValue
                        val nextBg = lastBgValue + 5.0 / elapsedMinutes * gapDelta
                        val newBgReading = InMemoryGlucoseValue(nextBgTime, nextBg.roundToLong().toDouble(), filledGap = true, sourceSensor = lastBg.sourceSensor)
                        bData.add(newBgReading)
                        aapsLogger.debug(LTag.AUTOSENS) { "Adding. bgTime: ${dateUtil.toISOString(bgTime)} lastBgTime: ${dateUtil.toISOString(lastBgTime)} $newBgReading" }
                        elapsedMinutes -= 5
                        lastBgValue = nextBg
                        lastBgTime = nextBgTime
                    }
                    j++
                    val newBgReading = InMemoryGlucoseValue(bgTime, bgReadings[i].value, sourceSensor = lastBg.sourceSensor)
                    bData.add(newBgReading)
                    aapsLogger.debug(LTag.AUTOSENS) { "Adding. bgTime: ${dateUtil.toISOString(bgTime)} lastBgTime: ${dateUtil.toISOString(lastBgTime)} $newBgReading" }
                }

                abs(elapsedMinutes) > 2 -> {
                    j++
                    val newBgReading = InMemoryGlucoseValue(bgTime, bgReadings[i].value, sourceSensor = lastBg.sourceSensor)
                    bData.add(newBgReading)
                    aapsLogger.debug(LTag.AUTOSENS) { "Adding. bgTime: ${dateUtil.toISOString(bgTime)} lastBgTime: ${dateUtil.toISOString(lastBgTime)} $newBgReading" }
                }

                else                    -> {
                    bData[j].value = (bData[j].value + bgReadings[i].value) / 2
                }
            }
        }

        // Normalize bucketed data
        val oldest = bData[bData.size - 1]
        // referenceTime now survives clone() and so lives as long as the process. A new sensor can
        // start on a different 5 minute phase. Keeping an anchor that far off would move every reading
        // away from the time it was really taken, so drop it and take the phase of the current data.
        if (referenceTime != -1L && abs(adjustToReferenceTime(oldest.timestamp) - oldest.timestamp) > T.secs(90).msecs()) {
            aapsLogger.debug(LTag.AUTOSENS, "Reference time out of phase with current data. Re-anchoring.")
            referenceTime = -1
        }
        val rawOldest = oldest.timestamp
        oldest.timestamp = adjustToReferenceTime(oldest.timestamp)
        // How far the anchor moved the oldest reading. Each `adjusted` below is measured against the
        // already normalized entry before it, so it carries this shift as a constant offset. Add it back
        // so the 90 second test still measures only the jitter in the data, the way it did while
        // referenceTime was thrown away on every run.
        val anchorShift = (oldest.timestamp - rawOldest) / 1000
        aapsLogger.debug("Adjusted time " + dateUtil.dateAndTimeAndSecondsString(oldest.timestamp))
        for (i in bData.size - 2 downTo 0) {
            val current = bData[i]
            val previous = bData[i + 1]
            val mSecDiff = current.timestamp - previous.timestamp
            val adjusted = (mSecDiff - T.mins(5).msecs()) / 1000
            aapsLogger.debug(LTag.AUTOSENS) {
                "Adjusting bucketed data time. Current: ${dateUtil.dateAndTimeAndSecondsString(current.timestamp)} to: ${
                    dateUtil.dateAndTimeAndSecondsString(previous.timestamp + T.mins(5).msecs())
                } by $adjusted sec"
            }
            if (abs(adjusted + anchorShift) > 90) {
                // too big adjustment, fallback to non 5 min data
                aapsLogger.debug(LTag.AUTOSENS, "Fallback to non 5 min data")
                createBucketedDataRecalculated(aapsLogger, dateUtil)
                return
            }
            current.timestamp = previous.timestamp + T.mins(5).msecs()
        }
        aapsLogger.debug(LTag.AUTOSENS, "Bucketed data created. Size: " + bData.size)
        bucketedData = bData
    }

    override fun slowAbsorptionPercentage(timeInMinutes: Int): Double {
        var sum = 0.0
        var count = 0
        val valuesToProcess = timeInMinutes / 5
        dataLock.withLock {
            var i = autosensDataTable.size() - 1
            while (i >= 0 && count < valuesToProcess) {
                if (autosensDataTable.valueAt(i).failOverToMinAbsorptionRate) sum++
                count++
                i--
            }
        }
        return if (count != 0) sum / count else 0.0
    }
}