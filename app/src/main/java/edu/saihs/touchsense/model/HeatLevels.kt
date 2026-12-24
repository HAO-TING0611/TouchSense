package edu.saihs.touchsense.model

/** The glove's temperature levels in °C: dangerous from [cautionC] up and from [coldC] down. */
data class HeatLevels(val cautionC: Float, val warningC: Float, val criticalC: Float, val coldC: Float) {
    fun of(c: Float): Severity? = when {
        c >= criticalC -> Severity.CRITICAL
        c >= warningC -> Severity.WARNING
        c >= cautionC -> Severity.CAUTION
        c <= coldC -> Severity.COLD
        else -> null
    }

    // The three heat levels stay at least one degree apart: the one that is changed pushes the others along.

    fun withCaution(c: Float): HeatLevels {
        val caution = c.coerceIn(HOT_MIN_C, HOT_MAX_C - 1)
        val warning = maxOf(warningC, caution + 1)
        return copy(cautionC = caution, warningC = warning, criticalC = maxOf(criticalC, warning + 1))
    }

    fun withWarning(c: Float): HeatLevels {
        val warning = c.coerceIn(HOT_MIN_C + 1, HOT_MAX_C)
        return copy(cautionC = minOf(cautionC, warning - 1), warningC = warning, criticalC = maxOf(criticalC, warning + 1))
    }

    fun withCritical(c: Float): HeatLevels {
        val critical = c.coerceIn(HOT_MIN_C + 2, HOT_MAX_C + 1)
        val warning = minOf(warningC, critical - 1)
        return copy(cautionC = minOf(cautionC, warning - 1), warningC = warning, criticalC = critical)
    }

    fun withCold(c: Float) = copy(coldC = c.coerceIn(COLD_MIN_C, COLD_MAX_C))

    companion object {
        /** The same as the firmware's; critical is only used in the app. */
        val DEFAULT = HeatLevels(cautionC = 50f, warningC = 60f, criticalC = 90f, coldC = 5f)

        // What the glove takes for caution and warning, and for cold.
        private const val HOT_MIN_C = 25f
        private const val HOT_MAX_C = 150f
        private const val COLD_MIN_C = -20f
        private const val COLD_MAX_C = 20f
    }
}
