package com.musedeck.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BulkImagesTest {
    private fun img(name: String, mb: Long = 1, mime: String = "image/jpeg") =
        BulkImages.Picked(name, mime, mb * 1024 * 1024)

    @Test
    fun `banyak gambar dalam batas lolos`() {
        val picked = (1..10).map { img("foto$it.jpg") }
        assertEquals(BulkImages.Check.Ok, BulkImages.check(picked))
    }

    @Test
    fun `lebih dari sepuluh gambar ditolak`() {
        val picked = (1..11).map { img("foto$it.jpg") }
        assertTrue(BulkImages.check(picked) is BulkImages.Check.TooMany)
    }

    @Test
    fun `satu gambar kegedean ditolak dengan namanya`() {
        val check = BulkImages.check(listOf(img("kecil.jpg"), img("raksasa.png", 6)))
        assertTrue(check is BulkImages.Check.TooBigOne)
        assertEquals("raksasa.png", (check as BulkImages.Check.TooBigOne).name)
    }

    @Test
    fun `total kegedean ditolak`() {
        val picked = (1..4).map { img("foto$it.jpg", 4) }
        assertTrue(BulkImages.check(picked) is BulkImages.Check.TooBigTotal)
    }

    @Test
    fun `bukan gambar ditolak`() {
        val check = BulkImages.check(listOf(img("dokumen.pdf", 1, "application/pdf")))
        assertTrue(check is BulkImages.Check.NotImage)
    }

    @Test
    fun `tiap akun tujuan menerima semua gambar`() {
        val plan = BulkImages.plan(listOf("akunA", "akunB", "akunC"), 7)
        assertEquals(
            listOf("akunA" to 7, "akunB" to 7, "akunC" to 7), plan)
    }

    @Test
    fun `lampiran terverifikasi hanya bila pratinjau naik sejumlah gambar`() {
        assertTrue(BulkImages.attachmentsVerified(0, 5, 5))
        assertTrue(BulkImages.attachmentsVerified(2, 7, 5))
        assertFalse(BulkImages.attachmentsVerified(0, 4, 5))
        assertFalse(BulkImages.attachmentsVerified(3, 3, 1))
        assertTrue(BulkImages.attachmentsVerified(0, 0, 0))
    }
}
