package io.github.zzzyyylllty.chotentech.function.postal

/** Persisted shipment; [items] contains serialized item payloads, not Bukkit objects. */
data class PostalShipment(
    val id: String,
    val sourceBase: String,
    val targetBase: String,
    val items: List<String>,
    val currency: String,
    val fee: Long,
    val sentAt: Long,
    val arrivalAt: Long
)
