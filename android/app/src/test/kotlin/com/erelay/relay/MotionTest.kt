package com.erelay.relay

import com.erelay.relay.ui.Screen
import com.erelay.relay.ui.Spot
import com.erelay.relay.ui.carried
import com.erelay.relay.ui.leaves
import com.erelay.relay.ui.pagesTo
import com.erelay.relay.ui.rubber
import com.erelay.relay.ui.stiffnessOf
import com.erelay.relay.ui.unrubber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What decides where a surface goes once a finger lets go of it, and where Back leads in Settings. */
class MotionTest {
    @Test fun aSpringIsAsStiffAsItIsQuick() {
        assertEquals(273.4f, stiffnessOf(0.38f), 0.5f)
        assertTrue(stiffnessOf(0.28f) > stiffnessOf(0.38f))
    }

    @Test fun speedCarriesOn() {
        assertEquals(499f, carried(1000f), 1f)
        assertEquals(-carried(700f), carried(-700f), 0.01f)
    }

    @Test fun aSlowPullGoesByWhereItIsAndAFlickByItsSpeed() {
        assertFalse(leaves(0.3f, 0f, 0.4f))
        assertTrue(leaves(0.45f, 0f, 0.4f))
        assertTrue(leaves(0.1f, 1f, 0.4f))
        // Pulled most of the way and pushed back up: it stays.
        assertFalse(leaves(0.6f, -1f, 0.4f))
        // Never pulled at all, it does not leave, whatever the finger did.
        assertFalse(leaves(0f, 5f, 0.4f))
    }

    @Test fun theBandGivesLessAndLess() {
        val d = 1000f
        assertEquals(0f, rubber(0f, d), 0f)
        assertTrue(rubber(100f, d) < 100f)
        assertTrue(rubber(200f, d) - rubber(100f, d) < rubber(100f, d))
        assertTrue(rubber(1_000_000f, d) < d)
        assertEquals(-rubber(80f, d), rubber(-80f, d), 0.001f)
        assertEquals(0f, rubber(50f, 0f), 0f)
        for (x in listOf(-900f, -10f, 0f, 35f, 400f)) assertEquals(x, unrubber(rubber(x, d), d), 0.05f)
    }

    @Test fun backLeadsToTheMenuFromEverywhere() {
        for (s in Screen.entries) {
            val line = pagesTo(Spot(s)) { it.parent }
            assertEquals(Spot(Screen.MENU), line.first())
            assertEquals(Spot(s), line.last())
        }
        val rules = listOf(Spot(Screen.MENU), Spot(Screen.ROUTING))
        for (s in listOf(Screen.APPS, Screen.SITES, Screen.IRAN))
            assertEquals(rules + Spot(s), pagesTo(Spot(s)) { it.parent })
        assertEquals(listOf(Spot(Screen.MENU), Spot(Screen.ACCOUNTS), Spot(Screen.ACCOUNTS, "proton")),
            pagesTo(Spot(Screen.ACCOUNTS, "proton")) { it.parent })
    }
}
