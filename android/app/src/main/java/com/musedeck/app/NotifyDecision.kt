package com.musedeck.app

/**
 * Keputusan murni notifikasi pesan/approval per akun.
 *
 * Akar bug v1.1.13: notifikasi hanya lahir dari transisi
 * working -> idle (tombol Stop hilang) atau -> needs_auth, dan
 * dimatikan total selama aplikasi di depan layar. Pesan yang
 * datang saat akun idle (jadwal, perangkat lain, Muse Talk)
 * tidak pernah memicu transisi itu, dan tes sambil membuka
 * Deck/dashboard selalu tertelan gerbang foreground — jadi
 * notifikasi tidak pernah muncul meski semua ceklis menyala.
 *
 * Aturan baru: pesan baru juga dikenali dari cuplikan pesan
 * terakhir yang berubah saat idle, dan penekanannya hanya
 * bila akun itu persis sedang dibuka di depan mata.
 */
enum class NotifyEvent { NONE, MESSAGE, APPROVAL }

fun notifyDecision(
    prevState: String?,
    state: String,
    prevSnippet: String?,
    snippet: String,
    viewingThisAccount: Boolean
): NotifyEvent {
    if (viewingThisAccount) return NotifyEvent.NONE
    // Baseline cold-start: status/cuplikan pertama tidak pernah
    // memicu notifikasi, supaya pesan lama tidak spam.
    if (prevState == null) return NotifyEvent.NONE
    if (state == "needs_auth" && prevState != "needs_auth") {
        return NotifyEvent.APPROVAL
    }
    if (prevState == "working" && state == "idle") {
        return NotifyEvent.MESSAGE
    }
    // Pesan masuk saat idle: cuplikan berubah jadi teks baru.
    val clean = snippet.trim()
    if (state == "idle" && clean.isNotEmpty() &&
        prevSnippet != null && clean != prevSnippet.trim()
    ) {
        return NotifyEvent.MESSAGE
    }
    return NotifyEvent.NONE
}
