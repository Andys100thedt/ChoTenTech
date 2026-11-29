package io.github.zzzyyylllty.chotentech.punish

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WipeArgumentParsingTest {

    @Test
    fun `scope without reason remains a scope`() {
        val parsed = parseWipeArgs("inventory")
        assertEquals("inventory", parsed.scope)
        assertEquals("", parsed.reason)
    }

    @Test
    fun `reason after scope is preserved as a whole`() {
        val parsed = parseWipeArgs("inventory repeated griefing")
        assertEquals("inventory", parsed.scope)
        assertEquals("repeated griefing", parsed.reason)
    }

    @Test
    fun `comma separated currencies remain one scope token`() {
        val parsed = parseWipeArgs("MEG,BNTG fraudulent transfers")
        assertEquals("MEG,BNTG", parsed.scope)
        assertEquals("fraudulent transfers", parsed.reason)
    }
}