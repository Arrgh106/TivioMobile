package com.nuvio.app.features.details.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CompactPersonListTest {

    private fun names(count: Int) = (1..count).map { "Person $it" }

    @Test
    fun `empty list shows nothing and hides nothing`() {
        val compact = compactPersonList(emptyList())
        assertEquals(emptyList(), compact.allNames)
        assertEquals(emptyList(), compact.visibleNames)
        assertEquals(0, compact.hiddenCount)
        assertFalse(compact.isTruncated)
    }

    @Test
    fun `single name is shown without suffix`() {
        val compact = compactPersonList(listOf("Jane Doe"))
        assertEquals(listOf("Jane Doe"), compact.visibleNames)
        assertEquals(0, compact.hiddenCount)
        assertFalse(compact.isTruncated)
    }

    @Test
    fun `three names fit without suffix`() {
        val compact = compactPersonList(names(3))
        assertEquals(names(3), compact.visibleNames)
        assertEquals(0, compact.hiddenCount)
        assertFalse(compact.isTruncated)
    }

    @Test
    fun `four names are all shown because a single name is never hidden`() {
        val compact = compactPersonList(names(4))
        assertEquals(names(4), compact.visibleNames)
        assertEquals(0, compact.hiddenCount)
        assertFalse(compact.isTruncated)
    }

    @Test
    fun `five names show three and hide two`() {
        val compact = compactPersonList(names(5))
        assertEquals(names(3), compact.visibleNames)
        assertEquals(2, compact.hiddenCount)
        assertTrue(compact.isTruncated)
        assertEquals(names(5), compact.allNames)
    }

    @Test
    fun `long anthology list shows three and counts the rest`() {
        val compact = compactPersonList(names(150))
        assertEquals(names(3), compact.visibleNames)
        assertEquals(147, compact.hiddenCount)
        assertEquals(150, compact.allNames.size)
    }

    @Test
    fun `duplicates and blanks are dropped keeping first order`() {
        val compact = compactPersonList(
            listOf(" Anna ", "Ben", "anna", "", "  ", "Ben", "Carl", "Dora", "Emil"),
        )
        assertEquals(listOf("Anna", "Ben", "Carl", "Dora", "Emil"), compact.allNames)
        assertEquals(listOf("Anna", "Ben", "Carl"), compact.visibleNames)
        assertEquals(2, compact.hiddenCount)
    }

    @Test
    fun `duplicates do not inflate the hidden count`() {
        val compact = compactPersonList(listOf("A", "B", "C", "A", "B", "C"))
        assertEquals(0, compact.hiddenCount)
        assertFalse(compact.isTruncated)
    }
}
