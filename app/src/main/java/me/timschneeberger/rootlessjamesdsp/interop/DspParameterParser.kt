package me.timschneeberger.rootlessjamesdsp.interop

internal object DspParameterParser {
    fun parseFiniteDoubleArray(value: String, expectedSize: Int): DoubleArray? {
        val values = value.split(";")
        if (values.size != expectedSize) {
            return null
        }

        val parsed = DoubleArray(expectedSize)
        values.forEachIndexed { index, token ->
            val number = token.toDoubleOrNull()
            if (number == null || !number.isFinite()) {
                return null
            }
            parsed[index] = number
        }
        return parsed
    }

    fun parseIntOrDefault(value: String, defaultValue: Int): Int {
        return value.toIntOrNull() ?: defaultValue
    }
}
