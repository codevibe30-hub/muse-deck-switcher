package com.musedeck.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProFeaturesTest {
    @Test
    fun `preset multi ai dan url sendiri`() {
        assertEquals("https://claude.ai", AiProviders.targetUrl("claude", ""))
        assertEquals("https://chatgpt.com", AiProviders.targetUrl("chatgpt", ""))
        assertEquals(
            "https://contoh.com/chat",
            AiProviders.targetUrl("custom", "contoh.com/chat"))
        assertEquals(
            "https://muse.ai", AiProviders.targetUrl("tidak-ada", ""))
    }

    @Test
    fun `kunci api tidak pernah tampil utuh`() {
        assertEquals("••••wxyz", maskSecret("sk-rahasia-wxyz"))
        assertEquals("••••", maskSecret("abc"))
        assertFalse(maskSecret("sk-rahasia-wxyz").contains("rahasia"))
    }

    @Test
    fun `proxy manual valid dan invalid`() {
        assertEquals(
            ManualProxy("socks5", "1.2.3.4", 1080),
            parseManualProxy("socks5://1.2.3.4:1080"))
        assertEquals(
            ManualProxy("http", "proxy.contoh.com", 8080),
            parseManualProxy("proxy.contoh.com:8080"))
        assertNull(parseManualProxy(""))
        assertNull(parseManualProxy("tanpa-port"))
        assertNull(parseManualProxy("host:99999"))
    }

    @Test
    fun `auto approve per kategori dan slot`() {
        val semua = AutoApproveSettings(enabled = true)
        assertTrue(autoApproveAllowedFor(semua, "YT", "a1"))
        val perKategori = semua.copy(categories = setOf("YT"))
        assertTrue(autoApproveAllowedFor(perKategori, "yt", "a1"))
        assertFalse(autoApproveAllowedFor(perKategori, "Affiliate", "a1"))
        val perSlot = semua.copy(slots = setOf("a1"))
        assertTrue(autoApproveAllowedFor(perSlot, "YT", "a1"))
        assertFalse(autoApproveAllowedFor(perSlot, "YT", "a2"))
        assertFalse(
            autoApproveAllowedFor(AutoApproveSettings(), "YT", "a1"))
    }

    @Test
    fun `mention terdeteksi untuk bold berwarna`() {
        val ranges = mentionRanges("Halo @Kuropi dan @akun-2, cek ya")
        assertEquals(2, ranges.size)
    }

    @Test
    fun `stok konten maju sampai sudah tayang`() {
        assertEquals("Disetujui", nextStockStatus("Menunggu ACC"))
        assertEquals("Sudah tayang", nextStockStatus("Siap tayang"))
        assertEquals("Sudah tayang", nextStockStatus("Sudah tayang"))
        assertEquals("Menunggu ACC", nextStockStatus("aneh"))
    }

    @Test
    fun `gabung pesan tim tanpa dobel urut waktu`() {
        val a = TeamMessage("1", "Umum", "Saya", "text", "satu", atMs = 2)
        val b = TeamMessage("2", "Umum", "Saya", "text", "dua", atMs = 1)
        val aBaru = a.copy(votes = mapOf("Ya" to 3))
        val merged = mergeTeamMessages(listOf(a), listOf(b, aBaru))
        assertEquals(listOf("2", "1"), merged.map { it.id })
        assertEquals(3, merged[1].votes["Ya"])
    }

    @Test
    fun `paket sync project membawa ringkasan apa adanya`() {
        val packet = syncProjectPacket("Video X", "Sudah render 50%.", "Akun 1")
        assertTrue(packet.contains("SYNC PROJECT: Video X"))
        assertTrue(packet.contains("Sudah render 50%."))
    }
}
