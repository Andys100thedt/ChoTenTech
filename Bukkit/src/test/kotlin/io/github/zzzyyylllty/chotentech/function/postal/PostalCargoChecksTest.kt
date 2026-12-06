package io.github.zzzyyylllty.chotentech.function.postal

import org.bukkit.inventory.meta.CrossbowMeta
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

class PostalCargoChecksTest {
    @Test
    fun `a charged crossbow cannot smuggle its projectile through postal pricing`() {
        assertThrows(IllegalArgumentException::class.java) { requireUnchargedCrossbow(crossbow(charged = true)) }
    }

    @Test
    fun `an unloaded crossbow passes the nested projectile check`() {
        assertDoesNotThrow { requireUnchargedCrossbow(crossbow(charged = false)) }
    }

    @Test
    fun `other item metadata does not imply a charged crossbow`() {
        assertDoesNotThrow { requireUnchargedCrossbow(null) }
    }

    private fun crossbow(charged: Boolean): CrossbowMeta = Proxy.newProxyInstance(
        CrossbowMeta::class.java.classLoader, arrayOf(CrossbowMeta::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "hasChargedProjectiles" -> charged
            else -> error("Unexpected crossbow read: ${method.name}")
        }
    } as CrossbowMeta
}
