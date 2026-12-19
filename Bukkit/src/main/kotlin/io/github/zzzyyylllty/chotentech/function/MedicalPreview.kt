package io.github.zzzyyylllty.chotentech.function

internal object MedicalPreview {
    fun matches(flags: List<Boolean>, values: List<Float>): Boolean {
        if (flags.size != 2 || flags[1] || (values.size != 1 && values.size != 3)) return false
        if (values.any { !it.isFinite() || it < 0 || it != it.toInt().toFloat() } || values[0] >= 60f) return false
        if (values.size == 1) return true
        val n = values[2].toInt()
        return n <= 42 && values[1].toInt() == (if (n == 0) 0 else (n - 1) % 14 + 1)
    }
}
