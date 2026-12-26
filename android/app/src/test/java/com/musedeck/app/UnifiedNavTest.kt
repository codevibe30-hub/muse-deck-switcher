package com.musedeck.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedNavTest {

    @Test
    fun `satu bar memuat semua enam tombol urut tanpa Beranda duplikat`() {
        assertEquals(
            listOf(
                "Akun", "Monitor", "Sesi", "Pengaturan",
                "Ganti akun", "Muat ulang"
            ),
            UnifiedNav.items.map { it.labelId }
        )
        assertEquals(6, UnifiedNav.items.size)
        assertEquals(
            listOf(0, 1, 2, 3, -1, -1),
            UnifiedNav.items.map { it.tabIndex }
        )
    }

    @Test
    fun `tab aktif hanya saat dashboard terbuka`() {
        assertEquals(2, UnifiedNav.activeTabIndex(true, 2))
        assertEquals(-1, UnifiedNav.activeTabIndex(false, 2))
        assertEquals(3, UnifiedNav.activeTabIndex(true, 9))
    }

    @Test
    fun `tombol terlebar muat label panjang di HP sempit`() {
        // Layar 360dp: tombol Pengaturan/Ganti akun/Muat ulang
        // dapat >= 48dp, cukup label 8,5sp dua baris/utuh.
        assertTrue(UnifiedNav.widestButtonDp(360) >= 48f)
        // Layar 320dp pun tombol tersempit masih >= 38dp.
        val inner320 = 320 - 2 * 10 - 2 * 6
        val totalWeight = UnifiedNav.items.sumOf { it.weight.toDouble() }
        assertTrue(inner320 / totalWeight >= 38.0)
    }
}
