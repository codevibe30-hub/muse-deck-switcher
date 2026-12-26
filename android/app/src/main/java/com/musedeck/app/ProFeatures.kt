package com.musedeck.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * Logika murni fitur Pro MUSENATIX versi gratis Deck v1.2.0:
 * slot Multi AI, ruang tim Muse Talk (divisi/mention/polling/
 * approval), Stok Konten, Transfer/Daftar Skill, Sync Project,
 * proxy manual, Bank API Key (masking). UI + penyimpanan di
 * MainActivity/Store; di sini hanya keputusan yang bisa diuji.
 */

/** Preset slot Multi AI: sesi WebView terpisah per slot. */
data class AiProvider(val id: String, val label: String, val defaultUrl: String)

object AiProviders {
    val ALL = listOf(
        AiProvider("muse", "Muse", "https://muse.ai"),
        AiProvider("claude", "Claude", "https://claude.ai"),
        AiProvider("chatgpt", "ChatGPT", "https://chatgpt.com"),
        AiProvider("gemini", "Gemini", "https://gemini.google.com"),
        AiProvider("custom", "Lainnya (URL sendiri)", "")
    )

    fun byId(id: String): AiProvider =
        ALL.firstOrNull { it.id == id } ?: ALL[0]

    /** URL target slot: isian pengguna menang, kosong = preset. */
    fun targetUrl(providerId: String, customUrl: String): String {
        val clean = customUrl.trim()
        if (clean.isNotBlank()) {
            return if (clean.startsWith("http://") ||
                clean.startsWith("https://")) clean else "https://$clean"
        }
        return byId(providerId).defaultUrl.ifBlank { "https://muse.ai" }
    }

    /** Batas slot per provider (paritas Pro: 20 slot). */
    const val MAX_SLOTS_PER_PROVIDER = 20
}

/** Masking kunci API: tidak pernah tampil utuh di UI/log. */
fun maskSecret(value: String): String {
    val v = value.trim()
    if (v.length <= 4) return "••••"
    return "••••" + v.takeLast(4)
}

/** Proxy manual "host:port" (http/socks5 skema opsional). */
data class ManualProxy(val scheme: String, val host: String, val port: Int) {
    fun rule(): String = "$scheme://$host:$port"
}

fun parseManualProxy(raw: String): ManualProxy? {
    var text = raw.trim()
    if (text.isBlank()) return null
    var scheme = "http"
    val schemeMatch = Regex("^(https?|socks5)://", RegexOption.IGNORE_CASE)
        .find(text)
    if (schemeMatch != null) {
        scheme = schemeMatch.groupValues[1].lowercase()
        text = text.substring(schemeMatch.value.length)
    }
    text = text.substringBefore("/").trim()
    val host = text.substringBeforeLast(":", "").trim()
    val port = text.substringAfterLast(":", "").trim().toIntOrNull()
        ?: return null
    if (host.isBlank() || host.contains(" ") || port !in 1..65535) return null
    return ManualProxy(scheme, host, port)
}

/**
 * Auto approve per kategori + per slot: kosong = semua kategori/
 * slot boleh; terisi = hanya yang terdaftar. Pagar keras
 * pembayaran/hapus data/password/OTP ada di bridge dan tidak
 * pernah diloloskan setting apa pun.
 */
fun autoApproveAllowedFor(
    settings: AutoApproveSettings, category: String, accountId: String
): Boolean {
    if (!settings.enabled) return false
    if (settings.categories.isNotEmpty() &&
        settings.categories.none { it.equals(category.trim(), true) }) {
        return false
    }
    if (settings.slots.isNotEmpty() && accountId !in settings.slots) {
        return false
    }
    return true
}

/** Satu pesan/kartu di ruang tim Muse Talk. */
data class TeamMessage(
    val id: String,
    val division: String,
    val author: String,
    val kind: String, // text | poll | approval | skill | stock
    val text: String,
    val options: List<String> = emptyList(),
    val votes: Map<String, Int> = emptyMap(),
    val status: String = "",
    val atMs: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("division", division).put("author", author)
        .put("kind", kind).put("text", text)
        .put("options", JSONArray(options))
        .put("votes", JSONObject(votes))
        .put("status", status).put("atMs", atMs)

    companion object {
        fun fromJson(o: JSONObject): TeamMessage {
            val opts = o.optJSONArray("options") ?: JSONArray()
            val votesObj = o.optJSONObject("votes") ?: JSONObject()
            val votes = mutableMapOf<String, Int>()
            val keys = votesObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                votes[k] = votesObj.optInt(k, 0)
            }
            return TeamMessage(
                o.optString("id"), o.optString("division", "Umum"),
                o.optString("author", "Saya"), o.optString("kind", "text"),
                o.optString("text"),
                List(opts.length()) { opts.optString(it) },
                votes, o.optString("status"), o.optLong("atMs", 0L)
            )
        }
    }
}

/** Status papan Stok Konten, urut menunggu ACC sampai tayang. */
val STOCK_STATUSES = listOf(
    "Menunggu ACC", "Disetujui", "Produksi", "Siap tayang", "Sudah tayang"
)

fun nextStockStatus(current: String): String {
    val idx = STOCK_STATUSES.indexOf(current)
    return if (idx < 0) STOCK_STATUSES[0]
    else STOCK_STATUSES[minOf(idx + 1, STOCK_STATUSES.lastIndex)]
}

/** Mention @nama di teks ruang tim (untuk bold berwarna). */
fun mentionRanges(text: String): List<IntRange> =
    Regex("@[A-Za-z0-9_.-]+").findAll(text).map { it.range }.toList()

/** Gabung pesan lokal + server (Supabase) tanpa dobel, urut waktu. */
fun mergeTeamMessages(
    local: List<TeamMessage>, remote: List<TeamMessage>
): List<TeamMessage> {
    val byId = LinkedHashMap<String, TeamMessage>()
    for (m in local + remote) {
        if (m.id.isBlank()) continue
        val old = byId[m.id]
        // Versi dengan suara/status lebih baru menang.
        byId[m.id] = if (old == null ||
            m.votes.values.sum() >= old.votes.values.sum()) m else old
    }
    return byId.values.sortedBy { it.atMs }
}

/**
 * Paket Sync Project: ringkasan konteks yang ditempel ke akun
 * lain. Jujur batasnya: yang pindah teks ringkasan/file yang
 * dipilih pengguna, bukan sesi/cookie/memori internal provider.
 */
fun syncProjectPacket(title: String, body: String, fromAccount: String): String =
    "SYNC PROJECT: ${title.ifBlank { "Proyek" }}\n" +
        "Dari akun: $fromAccount\n" +
        "Lanjutkan proyek ini dari ringkasan berikut. " +
        "Anggap ini konteks terbaru dan jangan mengarang bagian " +
        "yang tidak tertulis.\n\n" + body.trim()
