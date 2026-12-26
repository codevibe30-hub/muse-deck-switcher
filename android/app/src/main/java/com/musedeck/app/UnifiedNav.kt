package com.musedeck.app

/**
 * Navigasi Deck tanpa bar bawah: Monitor/Sesi/Pengaturan
 * tinggal di Menu Cepat dashboard, sedangkan Dashboard,
 * Switch, dan Muat ulang adalah gugus floating 3 ikon saja
 * yang bisa di-drag ke posisi mana pun di layar (posisi
 * tersimpan). Akun dan dashboard satu permukaan, namanya
 * Dashboard.
 */
object UnifiedNav {

    /** Isi Menu Cepat yang membuka tab dashboard. */
    val quickMenuTabs: List<Pair<String, Int>> = listOf(
        "Monitor" to 1,
        "Sesi" to 2,
        "Pengaturan" to 3
    )

    /** Gugus floating: ikon saja, tanpa label teks. */
    val floatingActions: List<String> = listOf(
        "Dashboard", "Switch", "Muat ulang"
    )

    /**
     * Gerakan ini drag (bukan ketuk)? Melewati ambang sentuh
     * ke arah mana pun; di bawah ambang tetap ketuk biasa
     * sehingga klik ikon berfungsi.
     */
    fun isDrag(dx: Float, dy: Float, thresholdPx: Float): Boolean =
        kotlin.math.hypot(dx, dy) > thresholdPx

    /** Posisi gugus dijepit tetap di dalam layar. */
    fun clampPosition(
        value: Float, parentSize: Int, clusterSize: Int
    ): Float = value.coerceIn(
        0f, (parentSize - clusterSize).coerceAtLeast(0).toFloat()
    )
}
