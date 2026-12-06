package io.github.zzzyyylllty.chotentech.function.postal

/** Decode only supported legacy magazine shapes; malformed payloads must never count as empty cargo. */
internal object LegacyMagazinePayload {
    fun isEmpty(value: Any?): Boolean = when (value) {
        null -> true
        is String -> value.split(',').all { it.isBlank() }
        is List<*> -> value.all { it is String && it.isBlank() }
        is Map<*, *> -> when (val filled = value["filled"]) {
            null -> true
            is String -> isEmpty(filled)
            is List<*> -> isEmpty(filled)
            else -> false
        }
        else -> false
    }
}
