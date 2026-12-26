package com.musedeck.app

/**
 * Persetujuan otomatis izin alat (auto approve), paritas Muse
 * Switcher Indo: bawaan MATI, "Selalu izinkan" diutamakan, dan
 * loloskan semua izin alat/jaringan bawaan mati. Pengguna harus
 * menyalakannya sendiri di Beranda, lalu Pengaturan.
 */
data class AutoApproveSettings(
    val enabled: Boolean = false,
    val preferAlways: Boolean = true,
    val allTools: Boolean = false,
    /** Kosong = semua kategori; terisi = hanya kategori ini. */
    val categories: Set<String> = emptySet(),
    /** Kosong = semua slot akun; terisi = hanya slot ini. */
    val slots: Set<String> = emptySet()
) {
    /** Bentuk simpan SharedPreferences; kunci sama seperti Indo. */
    fun toPrefs(): Map<String, Boolean> = mapOf(
        KEY_ENABLED to enabled,
        KEY_PREFER_ALWAYS to preferAlways,
        KEY_ALL_TOOLS to allTools
    )

    companion object {
        const val KEY_ENABLED = "autoApproveEnabled"
        const val KEY_PREFER_ALWAYS = "autoApprovePreferAlways"
        const val KEY_ALL_TOOLS = "autoApproveAllTools"

        /** Baca dari nilai tersimpan; kunci hilang = bawaan Indo. */
        fun fromPrefs(values: Map<String, Boolean?>): AutoApproveSettings =
            AutoApproveSettings(
                enabled = values[KEY_ENABLED] ?: false,
                preferAlways = values[KEY_PREFER_ALWAYS] ?: true,
                allTools = values[KEY_ALL_TOOLS] ?: false
            )
    }
}

/**
 * Flag yang dibaca muse_bridge.js di halaman Muse. Di-push sebelum
 * bridge di-inject dan setiap toggle diubah, ke semua WebView hidup
 * (akun aktif, akun lain, refresh latar, popup), jadi ganti akun
 * tidak mematikan setting dan posisi OFF benar-benar mematikan.
 */
fun autoApproveFlagsJs(settings: AutoApproveSettings): String =
    "window.__museAutoApproveEnabled = ${settings.enabled};" +
        "window.__museAutoApprovePreferAlways = ${settings.preferAlways};" +
        "window.__museAutoApproveAllTools = ${settings.allTools};"
