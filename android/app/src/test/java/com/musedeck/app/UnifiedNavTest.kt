package com.musedeck.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedNavTest {

    @Test
    fun `monitor sesi pengaturan ada di menu cepat`() {
        assertEquals(
            listOf("Monitor" to 1, "Sesi" to 2, "Pengaturan" to 3),
            UnifiedNav.quickMenuTabs
        )
    }

    @Test
    fun `gugus floating tiga ikon dashboard switch muat ulang`() {
        assertEquals(
            listOf("Dashboard", "Switch", "Muat ulang"),
            UnifiedNav.floatingActions
        )
    }

    @Test
    fun `ketuk kecil bukan drag gerakan besar drag`() {
        val threshold = 27.5f // 10dp pada density 2,75
        assertFalse(UnifiedNav.isDrag(3f, 4f, threshold))
        assertFalse(UnifiedNav.isDrag(0f, 0f, threshold))
        assertTrue(UnifiedNav.isDrag(40f, 0f, threshold))
        assertTrue(UnifiedNav.isDrag(0f, -60f, threshold))
        assertTrue(UnifiedNav.isDrag(25f, 25f, threshold))
    }

    @Test
    fun `posisi gugus dijepit di dalam layar`() {
        assertEquals(0f, UnifiedNav.clampPosition(-50f, 1080, 420))
        assertEquals(660f, UnifiedNav.clampPosition(900f, 1080, 420))
        assertEquals(300f, UnifiedNav.clampPosition(300f, 1080, 420))
        assertEquals(0f, UnifiedNav.clampPosition(100f, 300, 420))
    }
}
