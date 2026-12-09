package dev.charlesferreira.treino.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TimeUnitsTest {
    @Test
    fun `seconds show whole and store minutes`() {
        assertEquals("30 s", TimeUnits.text(0.5, TimeUnit.SECONDS))
        assertEquals("0,5 min", TimeUnits.text(0.5, TimeUnit.MINUTES))
        assertEquals(0.75, TimeUnits.toMinutes(45.0, TimeUnit.SECONDS))
        assertEquals("30–60", TimeUnits.range(0.5, 1.0, TimeUnit.SECONDS))
        assertEquals("45", TimeUnits.range(0.75, 0.75, TimeUnit.SECONDS))
        assertNull(TimeUnits.range(null, null, TimeUnit.MINUTES))
    }

    @Test
    fun `steps are 1 min and 5 s, never below zero`() {
        assertEquals(31.0, TimeUnits.up(30.0, TimeUnit.MINUTES))
        assertEquals(0.0, TimeUnits.down(0.5, TimeUnit.MINUTES))
        assertEquals("35", TimeUnits.number(TimeUnits.up(0.5, TimeUnit.SECONDS), TimeUnit.SECONDS))
        assertEquals("25", TimeUnits.number(TimeUnits.down(0.5, TimeUnit.SECONDS), TimeUnit.SECONDS))
        assertEquals(0.0, TimeUnits.down(TimeUnits.toMinutes(3.0, TimeUnit.SECONDS), TimeUnit.SECONDS))
        // Many taps don't drift: 0,5 min + 12 × 5 s = 90 s.
        val after = (1..12).fold(0.5) { m, _ -> TimeUnits.up(m, TimeUnit.SECONDS) }
        assertEquals("90 s", TimeUnits.text(after, TimeUnit.SECONDS))
    }
}
