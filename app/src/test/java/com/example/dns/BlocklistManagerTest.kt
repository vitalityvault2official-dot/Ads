package com.example.dns

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlocklistManagerTest {

    @Test
    fun `exact and subdomain matching works in O(1) lookup`() {
        val manager = BlocklistManager()
        val loaded = manager.loadFromLines(
            sequenceOf(
                "# Comment line",
                "",
                "doubleclick.net",
                "0.0.0.0 googleads.g.doubleclick.net",
                "||pangleglobal.com^",
                "byteoversea.com"
            )
        )

        assertEquals(4, loaded)
        assertTrue(manager.isBlocked("doubleclick.net"))
        assertTrue(manager.isBlocked("pubads.g.doubleclick.net"))
        assertTrue(manager.isBlocked("api16-access-sg.pangleglobal.com."))
        assertTrue(manager.isBlocked("MALIVA-MCS.BYTEOVERSEA.COM"))
        assertFalse(manager.isBlocked("wikipedia.org"))
        assertFalse(manager.isBlocked("notdoubleclick.net"))
    }
}
