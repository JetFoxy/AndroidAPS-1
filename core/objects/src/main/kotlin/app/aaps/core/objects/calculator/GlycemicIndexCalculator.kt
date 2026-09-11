package app.aaps.core.objects.calculator

object GlycemicIndexCalculator {

    // GI → absorption minutes (линейная интерполяция)
    // GI 0   → 270 мин (очень медленно, напр. бобовые)
    // GI 55  → 180 мин (средний, стандарт)
    // GI 100 → 90 мин  (очень быстро, напр. глюкоза)
    fun toAbsorptionMinutes(gi: Int): Int =
        (270 - (gi.coerceIn(0, 100) * 1.8)).toInt()

    fun encodeToNotes(existingNotes: String?, gi: Int): String {
        val base = existingNotes?.replace(Regex("\\[gi:\\d+\\]"), "")?.trim() ?: ""
        return if (base.isEmpty()) "[gi:$gi]" else "$base [gi:$gi]"
    }

    fun parseFromNotes(notes: String?): Int? =
        notes?.let { Regex("\\[gi:(\\d+)\\]").find(it)?.groupValues?.get(1)?.toIntOrNull() }
}
