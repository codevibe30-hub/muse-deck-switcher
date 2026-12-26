package com.musedeck.app

/**
 * Satu-satunya navigation bar bawah (floating pill): memuat SEMUA
 * tombol navigasi dalam satu bar — 4 tab dashboard
 * (Akun|Monitor|Sesi|Pengaturan) + 2 aksi halaman akun
 * (Ganti akun|Muat ulang). Akun dan dashboard itu permukaan
 * yang sama, jadi cukup satu tombol Akun untuk itu — tidak
 * ada tombol/halaman Beranda terpisah yang isinya sama.
 *
 * Label tampil utuh (boleh 2 baris untuk yang dua kata), bobot
 * lebar tombol berlabel panjang sedikit lebih besar supaya semua
 * 7 tombol muat rapi di lebar HP sempit tanpa kepotong.
 */
object UnifiedNav {

    data class Item(
        val id: String,
        val labelId: String,
        val labelEn: String,
        val weight: Float,
        /** Indeks tab dashboard, atau -1 untuk tombol aksi. */
        val tabIndex: Int
    )

    val items: List<Item> = listOf(
        Item("akun", "Akun", "Account", 1.0f, 0),
        Item("monitor", "Monitor", "Monitor", 1.0f, 1),
        Item("sesi", "Sesi", "Session", 1.0f, 2),
        Item("pengaturan", "Pengaturan", "Settings", 1.18f, 3),
        Item("ganti", "Ganti akun", "Switch", 1.18f, -1),
        Item("muat", "Muat ulang", "Reload", 1.18f, -1)
    )

    /**
     * Tab yang tampil aktif (pill putih): hanya saat dashboard
     * terbuka. Di halaman akun (WebView) tidak ada tab aktif —
     * jujur, bukan tab terakhir yang menyala terus.
     */
    fun activeTabIndex(dashboardOpen: Boolean, dashTab: Int): Int =
        if (dashboardOpen) dashTab.coerceIn(0, 3) else -1

    /** Lebar tombol terlebar (dp) pada lebar layar tertentu. */
    fun widestButtonDp(screenWidthDp: Int, barMarginDp: Int = 10, barPaddingDp: Int = 6): Float {
        val inner = screenWidthDp - 2 * barMarginDp - 2 * barPaddingDp
        val totalWeight = items.sumOf { it.weight.toDouble() }.toFloat()
        return inner * items.maxOf { it.weight } / totalWeight
    }
}
