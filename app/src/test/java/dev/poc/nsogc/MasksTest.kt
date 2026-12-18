package dev.poc.nsogc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MasksTest {
    @Test fun floodFindsTheButtonFillsItsLetterAndStopsAtDifferentColors() {
        val w = 10; val h = 8
        val px = IntArray(w * h) // transparent background
        fun set(x: Int, y: Int, c: Int) { px[y * w + x] = c }
        for (y in 1..5) for (x in 1..6) set(x, y, 0xFF10B0B0.toInt())   // button
        set(2, 2, 0xFF11B5B4.toInt())                                   // shading within tolerance
        set(3, 3, 0xFF086060.toInt()); set(4, 3, 0xFF086060.toInt())    // dark "letter": a hole
        for (y in 1..5) set(7, y, 0xFF5050A0.toInt())                   // body next to it: outside tolerance

        val r = Masks.flood(px, w, h, 1, 1, 40)
        assertEquals(listOf(1, 1, 6, 5), listOf(r.left, r.top, r.width, r.height))
        assertTrue(r.inside.all { it })                                 // letter filled, whole box is button
        val edge = Masks.flood(px, w, h, 7, 1, 40)
        assertEquals(7, edge.left); assertEquals(1, edge.width)         // body did not leak into the button
        assertFalse(Masks.flood(px, w, h, 3, 3, 10).width > 2)          // the letter alone is 2 pixels wide
    }
}
