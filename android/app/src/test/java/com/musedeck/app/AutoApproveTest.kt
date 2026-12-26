package com.musedeck.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AutoApproveTest {
    @Test
    fun `bawaan mati seperti Indo`() {
        val s = AutoApproveSettings()
        assertFalse(s.enabled)
        assertTrue(s.preferAlways)
        assertFalse(s.allTools)
        assertEquals(s, AutoApproveSettings.fromPrefs(emptyMap()))
    }

    @Test
    fun `toggle on menginject flag true`() {
        val js = autoApproveFlagsJs(
            AutoApproveSettings(enabled = true, preferAlways = true, allTools = true)
        )
        assertTrue(js.contains("window.__museAutoApproveEnabled = true;"))
        assertTrue(js.contains("window.__museAutoApprovePreferAlways = true;"))
        assertTrue(js.contains("window.__museAutoApproveAllTools = true;"))
    }

    @Test
    fun `toggle off menginject flag false`() {
        val js = autoApproveFlagsJs(
            AutoApproveSettings(enabled = false, preferAlways = false, allTools = false)
        )
        assertTrue(js.contains("window.__museAutoApproveEnabled = false;"))
        assertTrue(js.contains("window.__museAutoApprovePreferAlways = false;"))
        assertTrue(js.contains("window.__museAutoApproveAllTools = false;"))
    }

    @Test
    fun `bridge mengenali kartu persetujuan Bahasa Indonesia`() {
        // Regresi v1.1.12: kartu unggah file Bahasa Indonesia
        // ("Izinkan sekali" / "Selalu izinkan unggahan ke situs
        // ini" / "Tolak") menggantung karena regex bridge hanya
        // kenal Mandarin/Inggris.
        val bridge = listOf(
            File("src/main/assets/muse_bridge.js"),
            File("android/app/src/main/assets/muse_bridge.js")
        ).first { it.isFile }.readText()
        assertTrue(bridge.contains("izinkan\\s*sekali"))
        assertTrue(bridge.contains("selalu\\s*izinkan"))
        assertTrue(bridge.contains("butuh\\s*persetujuan"))
        assertTrue(bridge.contains("DENY_BTN_RE"))
        assertTrue(bridge.contains("tolak|batal"))
        // Kartu file: pilihan sekali diutamakan dari "selalu".
        assertTrue(bridge.contains("isFileCard"))
        // Tombol di shadow DOM ikut ditelusuri.
        assertTrue(bridge.contains("collectButtons"))
        assertTrue(bridge.contains("shadowRoot"))
    }

    @Test
    fun `setting dan sub-toggle selamat restart`() {
        // Simpan lalu baca ulang persis seperti SharedPreferences
        // sesudah restart / install-over update.
        val saved = AutoApproveSettings(
            enabled = true, preferAlways = false, allTools = true
        ).toPrefs()
        val restored = AutoApproveSettings.fromPrefs(saved)
        assertTrue(restored.enabled)
        assertFalse(restored.preferAlways)
        assertTrue(restored.allTools)
    }
}
