package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeDragTest {
    private val o = listOf("a", "b", "c", "d")
    @Test fun placeAboveAndBelow() {
        assertEquals(listOf("b", "c", "a", "d"), HomeDrag.place(o, "a", "d", below = false))
        assertEquals(listOf("b", "c", "d", "a"), HomeDrag.place(o, "a", "d", below = true))
        assertEquals(listOf("d", "a", "b", "c"), HomeDrag.place(o, "d", "a", below = false))
        assertEquals(o, HomeDrag.place(o, "a", "a", below = true))
        assertEquals(o, HomeDrag.place(o, "x", "a", below = true))
    }
}
