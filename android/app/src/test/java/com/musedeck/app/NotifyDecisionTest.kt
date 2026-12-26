package com.musedeck.app

import org.junit.Assert.assertEquals
import org.junit.Test

class NotifyDecisionTest {
    @Test
    fun `baseline cold start diam`() {
        assertEquals(
            NotifyEvent.NONE,
            notifyDecision(null, "idle", null, "pesan lama", false)
        )
    }

    @Test
    fun `pesan masuk saat idle terdeteksi dari cuplikan`() {
        // Regresi v1.1.13: pesan jadwal/perangkat lain datang
        // saat idle, tidak ada transisi working -> idle.
        assertEquals(
            NotifyEvent.MESSAGE,
            notifyDecision(
                "idle", "idle", "pesan lama yang panjang",
                "pesan baru yang panjang", false
            )
        )
    }

    @Test
    fun `cuplikan sama tidak spam`() {
        assertEquals(
            NotifyEvent.NONE,
            notifyDecision(
                "idle", "idle", "pesan yang sama persis",
                "pesan yang sama persis", false
            )
        )
    }

    @Test
    fun `selesai menjawab tetap notif`() {
        assertEquals(
            NotifyEvent.MESSAGE,
            notifyDecision("working", "idle", "a", "b", false)
        )
    }

    @Test
    fun `approval menunggu notif`() {
        assertEquals(
            NotifyEvent.APPROVAL,
            notifyDecision("working", "needs_auth", "a", "a", false)
        )
    }

    @Test
    fun `akun yang sedang dibuka tidak dinotif`() {
        assertEquals(
            NotifyEvent.NONE,
            notifyDecision(
                "idle", "idle", "pesan lama yang panjang",
                "pesan baru yang panjang", true
            )
        )
        assertEquals(
            NotifyEvent.NONE,
            notifyDecision("working", "idle", "a", "b", true)
        )
    }
}
