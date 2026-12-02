// Derived from JugglucoNG libre2_imp/processing/factory_activation.hpp
// (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.FactoryCoefficients
import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.FactoryMetadata
import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.NATIVE_FACTORY_PARAMETERS
import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.calculateFactoryCoefficients

internal object Libre2FactoryActivation {
    class FactoryActivation(
        val activationDay: Int,
        val storageDays: Int,
        val coefficients: FactoryCoefficients,
    )

    /** Native 0x221ecc. [unixSeconds] is Unix seconds, not the algorithm's 2010-epoch timestamp. */
    fun deriveFactoryActivation(
        metadata: FactoryMetadata,
        unixSeconds: Long,
        profile: IntArray = NATIVE_FACTORY_PARAMETERS,
    ): FactoryActivation {
        val day = (unixSeconds / 86400L).toInt() - 15706
        val activationDay = (day and 0xffff).toShort().toInt()
        val storageDays = if (activationDay > metadata.factoryDay) activationDay - metadata.factoryDay else 0
        return FactoryActivation(
            activationDay = activationDay,
            storageDays = storageDays,
            coefficients = calculateFactoryCoefficients(metadata.index, storageDays, metadata.correctionCode, profile),
        )
    }
}
