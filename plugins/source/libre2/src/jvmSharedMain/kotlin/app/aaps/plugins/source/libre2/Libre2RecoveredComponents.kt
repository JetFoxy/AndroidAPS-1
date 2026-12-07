// Derived from JugglucoNG libre2_imp/processing/recovered_components.hpp
// (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
// The C++ reference must be built without fast-math and with -ffp-contract=off; the widths and
// operation order below mirror it so the two agree bit for bit.
package app.aaps.plugins.source.libre2

internal object Libre2RecoveredComponents {
    class FactoryCoefficients(val divisor: Float, val offset: Float) {
        val isZero: Boolean get() = divisor == 0f && offset == 0f
    }

    class RawTemperature(val temperature: Float, val status: Int)

    class CalibratedSignal(val signal: Float, val status: Int)

    class FactoryFooter(val upper: Int, val lower: Int, val temperatureReference: Int)

    class FactoryMetadata(
        val references: FactoryFooter,
        val index: Int,
        val factoryDay: Int,
        val correctionCode: Int,
        val averageDelta: Int,
        val peakDelta: Int,
    )

    class CalibrationParameters(
        val adcUpper: Int,
        val adcLower: Int,
        val temperatureCoefficientMilli: Int,
        val glucose: FactoryCoefficients,
        val signalAverageDelta: Int = 13,
        val signalPeakDelta: Int = 38,
    )

    val NATIVE_FACTORY_PARAMETERS = intArrayOf(-965071, 10500544, -1469174, 13193833)

    fun ageCorrection(age: Int, enabled: Boolean): Float {
        if (!enabled || age < 60 || age > 5760) return 0f
        val exponent = (-age).toDouble()
        val value = (80.0 * (Math.pow(1.0013889074325562, exponent) - Math.pow(1.0025640726089478, exponent))).toFloat()
        return minOf(value, 8f)
    }

    fun earlySignalCorrection(historyIndex: Int, current: Float, history: Float, enabled: Boolean): Float {
        if (!enabled || !(current > 0f) || !(current > history)) return 0f
        var factor = 0f
        if (historyIndex in 4..96) {
            factor = historyIndex.toFloat() / -96f
            factor = (factor + 1f) * 0.3f
        }
        val correction = (current - history) * factor
        return if (correction < 36f) correction else 36f
    }

    fun lateAgeCorrection(age: Int, enabled: Boolean): Float {
        if (!enabled || age < 11520) return 0f
        val capped = minOf(age, 24480)
        val scaled = (capped - 11520).toFloat() * 15f
        return 0f + scaled / 12960f
    }

    fun compensateTemperature(signal: Float, temperature: Float, coefficientMilli: Int, valid: Boolean): Float {
        if (!valid) return 0f
        return (signal.toDouble() * Math.pow(coefficientMilli.toDouble() / 1000.0, 32.5 - temperature.toDouble())).toFloat()
    }

    fun scanCurve(input: Float): Float {
        val x = input / 37.5f
        val sixth = Math.pow(x.toDouble(), 6.0).toFloat()
        val fraction = (1f - sixth) / (sixth + 1f)
        val shifted = fraction + 1f
        val scaled = shifted * 0.49f
        val slope = scaled + 1.02f
        val product = slope * input
        return product + -4f
    }

    fun decodeFactoryFooter(bytes: ByteArray): FactoryFooter {
        require(bytes.size == 8)
        // The upstream span is uint8_t, so 0x80.. must stay 128..255, not become negative.
        var lower = bytes[0].toInt() and 0xff
        if (bytes[4].toInt() and 2 != 0) lower = -lower
        return FactoryFooter(
            upper = (bytes[1].toInt() and 0xff) or ((bytes[2].toInt() and 0x3f) shl 8),
            lower = lower,
            temperatureReference = ((bytes[6].toInt() and 0xff) ushr 4) or ((bytes[7].toInt() and 0xff) shl 4),
        )
    }

    fun decodeFactoryMetadata(fram: ByteArray): FactoryMetadata {
        require(fram.size == 344)
        fun word(offset: Int): Int = (fram[offset].toInt() and 0xff) or ((fram[offset + 1].toInt() and 0xff) shl 8)
        return FactoryMetadata(
            references = decodeFactoryFooter(fram.copyOfRange(0x150, 0x158)),
            index = (word(2) ushr 3) and 1023,
            factoryDay = word(0x144),
            correctionCode = fram[2].toInt() and 7,
            averageDelta = fram[0x14e].toInt() and 31,
            peakDelta = fram[0x14f].toInt() and 63,
        )
    }

    fun calculateFactoryCoefficients(
        index: Int,
        adjustmentWord: Int,
        correctionCode: Int,
        parameters: IntArray = NATIVE_FACTORY_PARAMETERS,
    ): FactoryCoefficients {
        if (index == 0 || index > 1023) return FactoryCoefficients(0f, 0f)
        val table = Libre2FactoryLookup.table[index - 1]
        val p3 = parameters[3].toFloat() / 10000000f
        val p2 = parameters[2].toFloat() / 1000f
        val p1 = parameters[1].toFloat() / 10000000f
        val p0 = parameters[0].toFloat() / 1000000f
        var base = 1000f * table.sensitivity
        base = base * p1 + p0
        var intercept = table.bias.toFloat() * 250f
        intercept = intercept * p3 + p2
        var adjustment = 0f
        if (adjustmentWord > 180) {
            adjustment = (correctionCode.toFloat() * 2f * (adjustmentWord - 180).toFloat()) / 30000f
            adjustment = minOf(adjustment, 0.1f)
        }
        return FactoryCoefficients((1f - adjustment) * base, -intercept / base)
    }

    /** The two configuration words are signed ADC reference values. */
    fun normalizeRawSignal(sample: Float, upper: Int, lower: Int, status: Int): CalibratedSignal {
        var statusOut = status
        if (statusOut != 0) return CalibratedSignal(0f, statusOut)
        if (upper == lower) return CalibratedSignal(0f, 0x8000)
        val baseline = lower.toFloat()
        if (!(sample > baseline)) statusOut = 0x8000
        var value = (sample - baseline) * 65f
        value *= 1000f
        if (!(sample > baseline)) value = 0f
        return CalibratedSignal(value / (upper - lower).toFloat(), statusOut)
    }

    /** A zero divisor invalidates the record, including -0f. */
    fun applyFactoryCalibration(signal: Float, offset: Float, divisor: Float, status: Int): CalibratedSignal {
        var statusOut = status
        if (divisor == 0f) statusOut = statusOut or 0x8000
        if (statusOut != 0) return CalibratedSignal(0f, statusOut)
        val scaled = signal / divisor
        return CalibratedSignal(scaled + offset, statusOut)
    }

    /** JugglucoNG: skin temperatures outside 20-40 °C no longer drop the reading. */
    fun classifyTemperature(temperature: Float, status: Int): RawTemperature {
        if (status != 0) return RawTemperature(0f, status)
        return RawTemperature(temperature, status)
    }

    /**
     * Five floats and five words per record. The native fixed buffers require count + 2*radius <= 34;
     * real calls use (16, 3) and (32, 1).
     */
    fun smoothTemperatureRecords(count: Int, radius: Int, output: FloatArray, input: IntArray) {
        require(count + 2 * radius <= 34)
        val temperatures = FloatArray(34)
        val flags = IntArray(34) { 0x8000 }
        for (i in 0 until count) {
            temperatures[radius + i] = output[i * 5 + 3]
            flags[radius + i] = input[i * 5 + 4]
        }
        for (i in 0 until count) {
            var sum = 0f
            var valid = 0
            for (j in i..i + 2 * radius) {
                if (flags[j] == 0) {
                    sum += temperatures[j]
                    valid++
                }
            }
            output[i * 5 + 3] = if (valid != 0) sum / valid.toFloat() else 0f
        }
        // JugglucoNG: no valid temperature in the window uses the neutral 32.5 °C and keeps the glucose.
        for (i in 0 until count) {
            if (!(output[i * 5 + 3] > 0f)) output[i * 5 + 3] = 32.5f
            input[i * 5 + 4] = input[i * 5 + 4] and 0x87ff
        }
    }

    /** Record words 1 and 3 are signed ADC operands; word 4 is status. */
    fun convertRawTemperature(numeratorBits: Int, denominatorBits: Int, status: Int): RawTemperature {
        var statusOut = status
        if (statusOut != 0) return RawTemperature(0f, statusOut)
        val numerator = numeratorBits.toShort().toInt()
        val denominator = denominatorBits.toShort().toInt()
        if (numerator <= 0) return RawTemperature(0f, statusOut or 0x1000)
        if (denominator == 0) return RawTemperature(0f, statusOut or 0x0800)
        val scaled = 72500f * numerator.toFloat()
        val ratio = scaled / denominator.toFloat()
        val resistance = ratio.toDouble() - 1000.0
        if (!(resistance > 0)) return RawTemperature(0f, statusOut or 0x0800)
        val x = Math.log(resistance)
        val linear = 0.0001964561 * x + 0.0009180023
        val quadratic = 7.061775e-7 * x * x + linear
        val cubic = 5.283566e-8 * x * x * x + quadratic
        val temperature = (1.0 / cubic - 273.15).toFloat()
        if (temperature < 0f || temperature > 50f) statusOut = statusOut or 0x0800
        return RawTemperature(temperature, statusOut)
    }

    /** The trend preprocessor at 0x23428c; spike filters are ignored on purpose (see PORT-NOTES). */
    fun prepareTrendSignals(output: FloatArray, raw: IntArray) {
        val samples = IntArray(20)
        val flags = IntArray(20) { 0x8000 }
        for (i in 0 until 16) {
            samples[i + 2] = raw[i * 5].toShort().toInt()
            flags[i + 2] = raw[i * 5 + 4]
        }
        for (i in 0 until 16) {
            var count = 0
            var sum = 0f
            var status = 0
            for (j in i..i + 4) {
                status = status or flags[j]
                if (flags[j] != 0) continue
                sum += samples[j].toFloat()
                count++
            }
            val mean = if (count != 0) sum / count.toFloat() else 0f
            if (mean != 0f) status = 0
            output[i * 5] = if (status != 0) 0f else mean
            raw[i * 5 + 4] = status
        }
    }

    fun prepareHistorySignals(count: Int, output: FloatArray, raw: IntArray) {
        for (i in 0 until count) output[i * 5] = raw[i * 5].toShort().toFloat()
    }

    fun calibratePreparedRecords(
        count: Int,
        radius: Int,
        output: FloatArray,
        raw: IntArray,
        glucose: FloatArray,
        parameters: CalibrationParameters,
    ) {
        for (i in 0 until count) {
            val out = i * 5
            var signal = normalizeRawSignal(output[out], parameters.adcUpper, parameters.adcLower, raw[out + 4])
            output[out] = signal.signal
            raw[out + 4] = signal.status
            var temperature = convertRawTemperature(raw[out + 1], raw[out + 3], raw[out + 4])
            output[out + 1] = temperature.temperature
            raw[out + 4] = temperature.status
            temperature = classifyTemperature(output[out + 1], raw[out + 4])
            output[out + 3] = temperature.temperature
            output[out + 4] = temperature.temperature
            raw[out + 4] = temperature.status
        }
        smoothTemperatureRecords(count, radius, output, raw)
        for (i in 0 until count) {
            val out = i * 5
            output[out] = compensateTemperature(
                output[out], output[out + 3], parameters.temperatureCoefficientMilli, raw[out + 4] == 0,
            )
            val result = applyFactoryCalibration(
                output[out], parameters.glucose.offset, parameters.glucose.divisor, raw[out + 4],
            )
            glucose[i] = result.signal
            raw[out + 4] = result.status
        }
    }

    fun calibrateRawRecords(
        count: Int,
        radius: Int,
        output: FloatArray,
        raw: IntArray,
        glucose: FloatArray,
        parameters: CalibrationParameters,
    ) {
        if (count == 16) prepareTrendSignals(output, raw) else prepareHistorySignals(count, output, raw)
        calibratePreparedRecords(count, radius, output, raw, glucose, parameters)
    }
}
