package com.musedeck.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Channel Laporan: tempat balasan laporan dari agent Muse akun
 * terpilih ditampilkan. Isinya BUKAN ringkasan bikinan aplikasi:
 * aplikasi menjadwalkan permintaan laporan ke agent akun ON
 * terpilih (sekali per akun per hari, saat aplikasi hidup), lalu
 * menangkap balasan agent itu dan menyimpannya di sini dengan
 * nama akun + tanggal. Akun OFF tidak dibangunkan/dikirimi apa
 * pun. Kegagalan dicatat sebagai catatan sistem, bukan laporan
 * agent. Riwayat persisten, maks 50 entri.
 */
object ReportChannel {
    private const val KEY_SELECTED = "reportSelectedAccountIds"
    private const val KEY_ENABLED = "reportDailyEnabled"
    private const val KEY_HISTORY = "reportHistory"
    private const val KEY_LAST_DAY = "reportLastDayByAccount"
    private const val MAX_HISTORY = 50

    private fun prefs(context: Context) =
        context.applicationContext
            .getSharedPreferences("musedeck", Context.MODE_PRIVATE)

    fun selectedIds(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_SELECTED, emptySet())
            ?.toSet() ?: emptySet()

    fun setSelectedIds(context: Context, ids: Set<String>) {
        prefs(context).edit().putStringSet(KEY_SELECTED, ids).apply()
    }

    fun dailyEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    fun setDailyEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    /** Kunci hari lokal yyyy-MM-dd untuk anti-dobel harian. */
    fun todayKey(nowMs: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))

    fun lastReportDay(context: Context, accountId: String): String? {
        val raw = prefs(context).getString(KEY_LAST_DAY, null)
            ?: return null
        return try {
            JSONObject(raw).optString(accountId).ifBlank { null }
        } catch (e: Exception) {
            null
        }
    }

    fun markReportDay(context: Context, accountId: String) {
        val raw = prefs(context).getString(KEY_LAST_DAY, null)
        val obj = try {
            if (raw != null) JSONObject(raw) else JSONObject()
        } catch (e: Exception) {
            JSONObject()
        }
        obj.put(accountId, todayKey())
        prefs(context).edit()
            .putString(KEY_LAST_DAY, obj.toString()).apply()
    }

    /** Akun terpilih + ON yang belum lapor hari ini. */
    fun dueAccounts(context: Context, accounts: List<Account>): List<Account> {
        if (!dailyEnabled(context)) return emptyList()
        val selected = selectedIds(context)
        val today = todayKey()
        return accounts.filter {
            it.id in selected && !it.sleeping &&
                lastReportDay(context, it.id) != today
        }
    }

    data class Entry(val atMs: Long, val accountName: String,
                     val fromAgent: Boolean, val text: String)

    fun history(context: Context): List<Entry> {
        val raw = prefs(context).getString(KEY_HISTORY, null)
            ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Entry(
                    o.optLong("atMs", 0L),
                    o.optString("account", ""),
                    o.optBoolean("fromAgent", false),
                    o.optString("text", ""))
            }.filter { it.text.isNotBlank() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun appendEntry(context: Context, accountName: String,
                    fromAgent: Boolean, text: String) {
        val entry = Entry(System.currentTimeMillis(), accountName,
            fromAgent, text.trim().take(8000))
        val entries = (listOf(entry) + history(context))
            .take(MAX_HISTORY)
        val arr = JSONArray()
        for (e in entries) {
            arr.put(JSONObject()
                .put("atMs", e.atMs)
                .put("account", e.accountName)
                .put("fromAgent", e.fromAgent)
                .put("text", e.text))
        }
        prefs(context).edit()
            .putString(KEY_HISTORY, arr.toString()).apply()
    }

    fun formatEntry(e: Entry): String {
        val fmt = SimpleDateFormat("d MMM yyyy HH:mm",
            Locale("id", "ID"))
        val sumber = if (e.fromAgent) "laporan agent"
            else "catatan sistem (bukan laporan agent)"
        return "${e.accountName} — ${fmt.format(Date(e.atMs))} " +
            "($sumber)\n${e.text}"
    }

    /** Jam wajar laporan otomatis: sesudah 07:00 lokal. */
    fun isReportHour(nowMs: Long = System.currentTimeMillis()): Boolean =
        Calendar.getInstance().apply { timeInMillis = nowMs }
            .get(Calendar.HOUR_OF_DAY) >= 7
}
