package com.musedeck.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewStatusTest {
    @Test
    fun `memuat tugas browser dikenali sebagai loading`() {
        // Regresi screenshot 2026-12-26: pill ini tidak dikenali
        // probe lama, banner tidak pernah tampil.
        assertTrue(isPreviewLoadingText("Memuat tugas browser"))
        assertTrue(isPreviewLoadingText("Loading browser task"))
        assertTrue(isPreviewLoadingText("Menyiapkan pratinjau browser"))
        assertTrue(isPreviewLoadingText("Memuat pratinjau"))
        assertFalse(isPreviewLoadingText("Selesai · tiktok.com"))
    }

    @Test
    fun `loading baru mulai timer tanpa banner`() {
        assertEquals(
            PreviewAction.START_TIMER,
            previewDecision(true, false, 0L, 100_000L)
        )
    }

    @Test
    fun `loading dalam batas wajar menunggu`() {
        assertEquals(
            PreviewAction.WAIT,
            previewDecision(true, false, 100_000L, 110_000L)
        )
    }

    @Test
    fun `loading lewat 15 detik tampilkan banner`() {
        assertEquals(
            PreviewAction.SHOW_BANNER,
            previewDecision(true, false, 100_000L, 116_000L)
        )
    }

    @Test
    fun `stream tampil menyembunyikan banner walau pill sisa`() {
        assertEquals(
            PreviewAction.HIDE,
            previewDecision(true, true, 100_000L, 200_000L)
        )
    }

    @Test
    fun `tidak loading banner sembunyi`() {
        assertEquals(
            PreviewAction.HIDE,
            previewDecision(false, false, 100_000L, 200_000L)
        )
    }
}
