package io.github.zzzyyylllty.chotentech.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.regex.Pattern

class SecurityManagerSafetyTest {

    @Test
    fun `failed first load leaves security rules unavailable`() {
        val current = AtomicSnapshot(emptyMap<String, Int>())

        val failure = current.rebuild {
            throw IllegalArgumentException("required checks section is missing")
        }

        assertNotNull(failure)
        assertFalse(current.isInitialized())
        assertEquals(emptyMap<String, Int>(), current.snapshot())
    }

    @Test
    fun `successful reload publishes the complete candidate`() {
        val current = AtomicSnapshot(mapOf("old" to 1))

        assertNull(current.rebuild { mapOf("new" to 2) })

        assertTrue(current.isInitialized())
        assertEquals(mapOf("new" to 2), current.snapshot())

        assertNotNull(current.rebuild { throw IllegalArgumentException("invalid reload") })
        assertTrue(current.isInitialized(), "a failed reload must keep the last valid rules active")
        assertEquals(mapOf("new" to 2), current.snapshot())
    }

    @Test
    fun `missing rules fail closed for commands`() {
        val result = SecurityManager.checkCommandAgainst("unknown command", null)
            ?: error("Missing rules should fail closed")

        assertNotNull(result)
        assertTrue(result.matched)
        assertFalse(result.isRelaxed)
        assertTrue(result.safemode)
        assertTrue(result.configurationError)
        assertEquals("configuration-error", result.checkName)
        assertFalse(shouldIssueSecurityAuth(result), "unavailable rules must not create a player punishment")
    }

    @Test
    fun `negative lookahead regex is evaluated without a literal prefilter`() {
        val result = checkCommand("(?!(?:allowed)).*", "give")
            ?: error("Negative lookahead should match this command")

        assertTrue(result.matched)
    }

    @Test
    fun `optional regex alternative is evaluated without a literal prefilter`() {
        val result = checkCommand("(?:allowed)?", "give")
            ?: error("Optional alternative should match this command")

        assertTrue(result.matched)
    }

    @Test
    fun `wildcard regex alternative is evaluated without a literal prefilter`() {
        val result = checkCommand("(?:allowed|.*)", "give")
            ?: error("Wildcard alternative should match this command")

        assertTrue(result.matched)
    }

    @Test
    fun `ordinary literal regex still only matches its intended command`() {
        assertNotNull(checkCommand("op .+", "op Steve"))
        assertNull(checkCommand("op .+", "give"))
    }

    private fun checkCommand(patternText: String, command: String): SecurityManager.CheckResult? {
        val check = SecurityManager.SecurityCheck(
            name = "test",
            commandPatterns = listOf(
                SecurityManager.CheckPattern(
                    Pattern.compile("^$patternText.*", Pattern.CASE_INSENSITIVE),
                    relaxed = false
                )
            ),
            permissionLiterals = emptyList(),
            miscPatterns = emptyList()
        )
        val resolved = SecurityManager.ResolvedGroup(
            safemode = true,
            items = listOf(SecurityManager.ResolvedCheckItem(check, relaxed = false))
        )
        return SecurityManager.checkCommandAgainst(command, resolved)
    }
}
