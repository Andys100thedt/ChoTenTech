package io.github.zzzyyylllty.chotentech.command

import io.github.zzzyyylllty.chotentech.data.PlayerData
import io.github.zzzyyylllty.chotentech.util.jsonUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The normalization contract used by the three offline warehouse-management paths. */
class WhManageLegacyNormalizationTest {
    @Test
    fun `pre postal records retain warehouse cargo and starter entitlement after normalization`() {
        val data = parseLegacy(
            """{
                "playerName":"Legacy",
                "uuid":"00000000-0000-0000-0000-000000000001",
                "cid":{"id":42,"type":"NORMAL"},
                "warehouseContents":{"ALP":{"1":"legacy-cargo"}},
                "grantedStartItems":["ALP"]
            }"""
        )

        assertEquals(linkedMapOf(1 to "legacy-cargo"), data.warehouseContents.getValue("ALP"))
        assertEquals(hashSetOf("ALP"), data.grantedStartItems)
        assertTrue(data.postalShipments.isEmpty())
        assertTrue(data.postalReceivedBases.isEmpty())
        assertEquals(42L, data.cid.id)
    }

    @Test
    fun `records predating warehouse fields receive mutable empty collections`() {
        val data = parseLegacy(
            """{
                "playerName":"Legacy",
                "uuid":"00000000-0000-0000-0000-000000000001",
                "cid":{"id":42,"type":"NORMAL"}
            }"""
        )

        assertTrue(data.warehouseContents.isEmpty())
        assertTrue(data.grantedStartItems.isEmpty())
        assertTrue(data.postalShipments.isEmpty())
        assertTrue(data.postalReceivedBases.isEmpty())

        // Offline list, clear and reset operations must be safe on these old records.
        data.warehouseContents["ALP"] = linkedMapOf(1 to "cargo")
        data.warehouseContents.clear()
        data.grantedStartItems.add("ALP")
        data.grantedStartItems.remove("ALP")
        data.postalReceivedBases.add("ALP")
        data.postalReceivedBases.clear()
        assertTrue(data.warehouseContents.isEmpty())
        assertTrue(data.grantedStartItems.isEmpty())
        assertTrue(data.postalReceivedBases.isEmpty())
    }

    @Test
    fun `explicit null collections are repaired just like omitted legacy fields`() {
        val data = parseLegacy(
            """{
                "playerName":"Legacy",
                "uuid":"00000000-0000-0000-0000-000000000001",
                "cid":{"id":42,"type":"NORMAL"},
                "warehouseContents":null,
                "grantedStartItems":null,
                "postalShipments":null,
                "postalReceivedBases":null
            }"""
        )

        assertTrue(data.warehouseContents.isEmpty())
        assertTrue(data.grantedStartItems.isEmpty())
        assertTrue(data.postalShipments.isEmpty())
        assertTrue(data.postalReceivedBases.isEmpty())
    }

    @Test
    fun `normalization preserves postal cargo and collection references on repeated calls`() {
        val data = parseLegacy(
            """{
                "playerName":"Legacy",
                "uuid":"00000000-0000-0000-0000-000000000001",
                "cid":{"id":42,"type":"NORMAL"},
                "warehouseContents":{"BET":{"3":"delivered-cargo"}},
                "grantedStartItems":["ALP"],
                "postalReceivedBases":["BET"],
                "postalShipments":{
                    "shipment-1":{
                        "id":"shipment-1","sourceBase":"ALP","targetBase":"BET",
                        "items":["in-transit-cargo"],"currency":"money","fee":7,
                        "sentAt":1000,"arrivalAt":2000
                    }
                }
            }"""
        )
        val warehouse = data.warehouseContents
        val grants = data.grantedStartItems
        val received = data.postalReceivedBases
        val shipments = data.postalShipments

        assertSame(data, data.normalize())
        assertSame(warehouse, data.warehouseContents)
        assertSame(grants, data.grantedStartItems)
        assertSame(received, data.postalReceivedBases)
        assertSame(shipments, data.postalShipments)
        assertEquals(linkedMapOf(3 to "delivered-cargo"), warehouse.getValue("BET"))
        assertEquals(hashSetOf("ALP"), grants)
        assertEquals(hashSetOf("BET"), received)
        assertEquals(listOf("in-transit-cargo"), shipments.getValue("shipment-1").items)
        assertEquals(7L, shipments.getValue("shipment-1").fee)
    }

    private fun parseLegacy(raw: String): PlayerData =
        requireNotNull(jsonUtils.fromJson(raw, PlayerData::class.java)).normalize()
}
