package com.musedeck.app

/**
 * Logika murni kirim gambar bulk Broadcast (v1.2.0).
 *
 * Akar keluhan "kirim gambar malah 1/1": Broadcast lama hanya
 * mengirim teks, tidak ada jalur lampiran sama sekali, jadi gambar
 * hanya bisa dilampirkan manual satu-satu di composer tiap akun.
 * Sekarang banyak gambar dipilih sekaligus dan SEMUA gambar yang
 * sama dilampirkan ke tiap akun tujuan dalam satu broadcast.
 *
 * Batas wajar ditampilkan di dialog: maks [MAX_IMAGES] gambar,
 * maks [MAX_IMAGE_BYTES] per gambar, maks [MAX_TOTAL_BYTES] total
 * (base64 memperbesar payload ke bridge sekitar sepertiga).
 */
object BulkImages {
    const val MAX_IMAGES = 10
    const val MAX_IMAGE_BYTES = 5L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 15L * 1024 * 1024

    data class Picked(val name: String, val mime: String, val sizeBytes: Long)

    sealed class Check {
        object Ok : Check()
        data class TooMany(val count: Int) : Check()
        data class TooBigOne(val name: String, val sizeBytes: Long) : Check()
        data class TooBigTotal(val totalBytes: Long) : Check()
        data class NotImage(val name: String, val mime: String) : Check()
    }

    fun check(picked: List<Picked>): Check {
        if (picked.size > MAX_IMAGES) return Check.TooMany(picked.size)
        for (p in picked) {
            if (!p.mime.startsWith("image/")) return Check.NotImage(p.name, p.mime)
            if (p.sizeBytes > MAX_IMAGE_BYTES) {
                return Check.TooBigOne(p.name, p.sizeBytes)
            }
        }
        val total = picked.sumOf { it.sizeBytes }
        if (total > MAX_TOTAL_BYTES) return Check.TooBigTotal(total)
        return Check.Ok
    }

    /**
     * Rencana antrean: tiap akun tujuan menerima SEMUA gambar
     * terpilih, urutan gambar dipertahankan. Akun OFF disaring
     * pemanggil sebelum rencana dibuat.
     */
    fun <A> plan(targets: List<A>, imageCount: Int): List<Pair<A, Int>> =
        targets.map { it to imageCount }

    /**
     * Verifikasi lampiran di composer: jumlah pratinjau lampiran
     * sesudah melampirkan harus naik minimal sejumlah gambar yang
     * dikirim dibanding baseline sebelum melampirkan. Kurang dari
     * itu = belum terbukti terlampir, jangan kirim/klaim berhasil.
     */
    fun attachmentsVerified(
        baseline: Int, after: Int, sent: Int
    ): Boolean = sent == 0 || after - baseline >= sent
}
