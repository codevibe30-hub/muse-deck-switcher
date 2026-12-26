package com.musedeck.app

/**
 * Keputusan watchdog pratinjau browser (v1.2.2).
 *
 * Regresi screenshot 2026-12-26 22:43 WIB: tugas browser sudah
 * "Selesai", tab ada, tapi pill "Memuat tugas browser" muter
 * selamanya dan banner jalan-keluar tidak pernah tampil. Sebabnya
 * probe lama hanya mengenali teks "menyiapkan pratinjau browser /
 * memuat pratinjau", bukan "memuat tugas browser", dan tidak
 * pernah memeriksa apakah stream video/canvas benar-benar tampil.
 */

enum class PreviewAction {
    /** Stream tampil / tidak ada loading: sembunyikan banner. */
    HIDE,

    /** Loading baru terlihat: mulai timer, banner belum tampil. */
    START_TIMER,

    /** Loading masih dalam batas wajar: tunggu. */
    WAIT,

    /** Loading melewati batas: tampilkan banner + tombol muat ulang. */
    SHOW_BANNER
}

const val PREVIEW_STUCK_AFTER_MS = 15_000L

/** Teks loading pratinjau/tugas browser, Indonesia + Inggris. */
val PREVIEW_LOADING_REGEX = Regex(
    "memuat tugas browser|loading browser task|" +
        "menyiapkan pratinjau browser|preparing browser preview|" +
        "memuat pratinjau|loading preview|" +
        "menghubungkan\\.\\.\\.|connecting\\.\\.\\.",
    RegexOption.IGNORE_CASE
)

fun isPreviewLoadingText(text: String): Boolean =
    PREVIEW_LOADING_REGEX.containsMatchIn(text)

/**
 * @param loading pill/teks loading pratinjau terlihat di halaman
 * @param streamVisible video/canvas stream benar-benar tampil
 *   (video punya frame / canvas besar terlihat)
 * @param loadingSinceMs kapan loading pertama terlihat, 0 = belum
 * @param nowMs waktu sekarang
 */
fun previewDecision(
    loading: Boolean,
    streamVisible: Boolean,
    loadingSinceMs: Long,
    nowMs: Long
): PreviewAction {
    // Stream tampil menang atas pill: pill sisa tidak boleh
    // memicu banner di atas pratinjau yang sehat.
    if (streamVisible || !loading) return PreviewAction.HIDE
    if (loadingSinceMs == 0L) return PreviewAction.START_TIMER
    return if (nowMs - loadingSinceMs > PREVIEW_STUCK_AFTER_MS) {
        PreviewAction.SHOW_BANNER
    } else {
        PreviewAction.WAIT
    }
}
