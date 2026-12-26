package com.musedeck.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Akun Muse di aplikasi ini. [email] hanya untuk autofill field email
 * login muse.ai (boleh kosong, bisa dimatikan/dihapus pengguna).
 * Password tidak pernah disimpan di mana pun.
 */
data class Account(
    val id: String,
    var name: String,
    var email: String = "",
    var emailAutofill: Boolean = true,
    var lastActiveMs: Long = 0L,
    var sessionStatus: SessionStatus = SessionStatus.NOT_OPENED,
    /** OFF (switch dashboard): WebView dimatikan hemat RAM,
     *  hanya tampil di kategori Off; sesi profil + kategori
     *  asal tetap tersimpan. Default false = ON. */
    var sleeping: Boolean = false,
    /** Dipin: tampil paling atas, tidak pindah akun. */
    var pinned: Boolean = false,
    /** Kategori dashboard (YT/Affiliate/Microstock/bebas). Kosong = tanpa kategori. */
    var category: String = "",
    /** Gmail/email akun terdeteksi dari halaman Muse akun ON.
     *  Terpisah dari email autofill manual; kosong = belum kebaca. */
    var detectedEmail: String = "",
    /** Slot Multi AI: muse/claude/chatgpt/gemini/custom. */
    var provider: String = "muse",
    /** URL target slot bila diisi sendiri; kosong = preset provider. */
    var targetUrl: String = ""
)

/** Profil VPN: metadata aman untuk UI. Isi .conf tidak ada di sini. */
data class VpnProfile(val id: String, var name: String, val endpoint: String)

/**
 * Penyimpanan lokal Muse Deck Android.
 *
 * - Daftar akun/profil + keadaan terakhir: SharedPreferences (tanpa rahasia).
 * - Isi `.conf`: file terenkripsi AES-GCM di filesDir/profiles/, kunci di
 *   Android Keystore (tidak bisa diekspor dari perangkat).
 * - PrivateKey tidak pernah masuk SharedPreferences, log, atau UI.
 */
class Store(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("musedeck", Context.MODE_PRIVATE)
    private val profilesDir = File(appContext.filesDir, "profiles").apply { mkdirs() }
    private val cookiesDir = File(appContext.filesDir, "cookies").apply { mkdirs() }
    private val profileCacheDir =
        File(appContext.filesDir, "profile-cache").apply { mkdirs() }

    // ---------- akun ----------
    fun loadAccounts(): MutableList<Account> {
        val raw = prefs.getString(KEY_ACCOUNTS, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Account(
                    o.getString("id"),
                    sanitizeName(o.optString("name"), "Akun"),
                    // Email rusak/tidak dikenal dibuang, bukan ditebak.
                    normalizeEmail(o.optString("email", "")) ?: "",
                    o.optBoolean("emailAutofill", true),
                    o.optLong("lastActiveMs", 0L),
                    SessionStatus.entries.firstOrNull {
                        it.name == o.optString("sessionStatus", "")
                    } ?: SessionStatus.NOT_OPENED,
                    o.optBoolean("sleeping", false),
                    o.optBoolean("pinned", false),
                    o.optString("category", "").trim().take(40),
                    normalizeEmail(o.optString("detectedEmail", "")) ?: "",
                    o.optString("provider", "muse").ifBlank { "muse" },
                    o.optString("targetUrl", "")
                )
            }
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun saveAccounts(accounts: List<Account>) {
        val arr = JSONArray()
        for (a in accounts) {
            arr.put(
                JSONObject()
                    .put("id", a.id)
                    .put("name", a.name)
                    .put("email", a.email)
                    .put("emailAutofill", a.emailAutofill)
                    .put("lastActiveMs", a.lastActiveMs)
                    .put("sessionStatus", a.sessionStatus.name)
                    .put("sleeping", a.sleeping)
                    .put("pinned", a.pinned)
                    .put("category", a.category)
                    .put("detectedEmail", a.detectedEmail)
                    .put("provider", a.provider)
                    .put("targetUrl", a.targetUrl)
            )
        }
        prefs.edit().putString(KEY_ACCOUNTS, arr.toString()).apply()
    }

    /** Badge belum-dicek per akun (kejadian terdeteksi watcher). */
    fun unreadCount(accountId: String): Int {
        val raw = prefs.getString(KEY_UNREAD, null) ?: return 0
        return try {
            JSONObject(raw).optInt(accountId, 0).coerceAtLeast(0)
        } catch (e: Exception) { 0 }
    }

    fun setUnreadCount(accountId: String, count: Int) {
        val raw = prefs.getString(KEY_UNREAD, null)
        val obj = try {
            if (raw != null) JSONObject(raw) else JSONObject()
        } catch (e: Exception) { JSONObject() }
        if (count <= 0) obj.remove(accountId)
        else obj.put(accountId, count)
        prefs.edit().putString(KEY_UNREAD, obj.toString()).apply()
    }

    var activeAccountId: String?
        get() = prefs.getString(KEY_ACTIVE_ACCOUNT, null)
        set(value) = prefs.edit().putString(KEY_ACTIVE_ACCOUNT, value).apply()

    /** Label bebas di heading dashboard (pengganti angka clone). */
    var headingLabel: String?
        get() = prefs.getString(KEY_HEADING_LABEL, null)
        set(value) = prefs.edit().putString(KEY_HEADING_LABEL, value).apply()

    /**
     * Daftar kategori dashboard yang dikelola pengguna (v1.1.5).
     * Disimpan terpisah dari akun supaya kategori kosong tetap ada
     * sebagai chip + target drag, dan kategori bawaan pun bisa
     * diedit/dihapus. Null = belum pernah disimpan (instalasi lama
     * sebelum v1.1.5): pemanggil menginisialisasi dari bawaan +
     * kategori yang sudah nempel di akun, lalu menyimpan.
     */
    fun loadCategories(): MutableList<String>? {
        val raw = prefs.getString(KEY_CATEGORIES, null) ?: return null
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { i ->
                arr.optString(i, "").trim().take(40)
            }.filter { it.isNotBlank() }
                .distinctBy { it.lowercase() }
                .toMutableList()
        } catch (e: Exception) {
            null
        }
    }

    fun saveCategories(categories: List<String>) {
        val arr = JSONArray()
        for (c in categories) arr.put(c)
        prefs.edit().putString(KEY_CATEGORIES, arr.toString()).apply()
    }

    /**
     * Auto approve izin alat (paritas Indo, bawaan mati). Persisten
     * di SharedPreferences: selamat restart + install-over update,
     * tidak ikut akun, jadi ganti akun tidak mematikannya.
     */
    var autoApprove: AutoApproveSettings
        get() = AutoApproveSettings.fromPrefs(
            mapOf(
                AutoApproveSettings.KEY_ENABLED to
                    if (prefs.contains(AutoApproveSettings.KEY_ENABLED)) {
                        prefs.getBoolean(AutoApproveSettings.KEY_ENABLED, false)
                    } else null,
                AutoApproveSettings.KEY_PREFER_ALWAYS to
                    if (prefs.contains(AutoApproveSettings.KEY_PREFER_ALWAYS)) {
                        prefs.getBoolean(AutoApproveSettings.KEY_PREFER_ALWAYS, true)
                    } else null,
                AutoApproveSettings.KEY_ALL_TOOLS to
                    if (prefs.contains(AutoApproveSettings.KEY_ALL_TOOLS)) {
                        prefs.getBoolean(AutoApproveSettings.KEY_ALL_TOOLS, false)
                    } else null
            )
        ).copy(
            categories = prefs.getStringSet(KEY_AA_CATEGORIES, emptySet())
                ?: emptySet(),
            slots = prefs.getStringSet(KEY_AA_SLOTS, emptySet())
                ?: emptySet()
        )
        set(value) {
            val editor = prefs.edit()
            for ((key, flag) in value.toPrefs()) editor.putBoolean(key, flag)
            editor.putStringSet(KEY_AA_CATEGORIES, value.categories)
            editor.putStringSet(KEY_AA_SLOTS, value.slots)
            editor.apply()
        }

    // ---------- cookie sesi impor (terenkripsi per akun) ----------
    // Nilai cookie tidak pernah ke SharedPreferences/log/UI. File
    // terenkripsi AES-GCM kunci Keystore, sama seperti .conf.

    private fun cookieFile(accountId: String): File {
        val safe = accountId.replace(Regex("[^A-Za-z0-9-]"), "")
        return File(cookiesDir, "$safe.enc")
    }

    fun saveAccountCookies(accountId: String, cookies: List<ImportedCookie>) {
        val blob = Crypto.encrypt(keystoreKey(), serializeCookies(cookies))
        val file = cookieFile(accountId)
        file.writeText(blob)
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
    }

    /** Cookie tersimpan akun ini; kosong bila tidak ada/rusak. */
    fun loadAccountCookies(accountId: String): List<ImportedCookie> {
        val file = cookieFile(accountId)
        if (!file.exists()) return emptyList()
        return try {
            deserializeCookies(Crypto.decrypt(keystoreKey(), file.readText()))
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun hasAccountCookies(accountId: String): Boolean =
        cookieFile(accountId).exists()

    fun deleteAccountCookies(accountId: String) {
        cookieFile(accountId).delete()
    }

    // ---------- cache profil dashboard (avatar + usage per akun) ----------
    // Akar bug v1.0.6: avatar/Weekly/Bonus hanya hidup di memori
    // MainActivity, jadi restart app / akun belum dibuka = "belum
    // kebaca" lagi padahal sudah login. Cache ini file per akun di
    // filesDir: selamat dari restart, ganti akun, dan install-over
    // update (data aplikasi tidak dihapus installer). Isinya hanya
    // avatar data-URL kecil + angka usage, tanpa cookie/sesi.

    data class ProfileCache(
        val avatar: String,
        val usageJson: String?,
        val updatedAtMs: Long,
        // v1.0.8: avatar hanya dipercaya bila ditulis bridge
        // dengan filter avatar ketat. Cache lama (tanpa penanda)
        // bisa berisi ikon spreadsheet/adegan acak (bukti HP
        // 2026-12-21) dan tidak ditampilkan lagi; huruf awal
        // tampil sampai avatar benar kebaca ulang.
        val avatarTrusted: Boolean = false
    )

    private fun profileCacheFile(accountId: String): File {
        val safe = accountId.replace(Regex("[^A-Za-z0-9-]"), "")
        return File(profileCacheDir, "$safe.json")
    }

    fun loadProfileCache(accountId: String): ProfileCache? {
        val file = profileCacheFile(accountId)
        if (!file.exists()) return null
        return try {
            val o = JSONObject(file.readText())
            ProfileCache(
                avatar = o.optString("avatar", ""),
                usageJson = o.optJSONObject("usage")?.toString(),
                updatedAtMs = o.optLong("updatedAtMs", 0L),
                avatarTrusted = o.optBoolean("avatarV108", false)
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Simpan cache dengan MERGE: laporan parsial (mis. quota tanpa
     * bonus, atau avatar kosong) tidak pernah menghapus nilai lama
     * yang sudah kebaca. Tulis atomik tmp+rename supaya file tidak
     * rusak bila proses mati di tengah tulis.
     */
    fun saveProfileCache(
        accountId: String,
        avatar: String?,
        usage: JSONObject?,
        avatarTrusted: Boolean = false
    ) {
        try {
            val prev = loadProfileCache(accountId)
            val mergedUsage = try {
                val base = prev?.usageJson?.let { JSONObject(it) } ?: JSONObject()
                if (usage != null) {
                    val keys = usage.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        base.put(k, usage.get(k))
                    }
                }
                base
            } catch (e: Exception) {
                usage ?: JSONObject()
            }
            // Avatar baru dari bridge ketat menimpa cache lama apa
            // pun isinya. Avatar kosong hanya mempertahankan cache
            // lama yang sudah dipercaya; cache lama tak terpercaya
            // dibersihkan, tidak dihidupkan lagi oleh merge.
            val nextAvatar = when {
                !avatar.isNullOrBlank() && avatar.length <= MAX_AVATAR_CHARS &&
                    avatarTrusted -> avatar
                prev?.avatarTrusted == true -> prev.avatar
                else -> ""
            }
            val nextTrusted = nextAvatar.isNotBlank() &&
                (avatarTrusted || prev?.avatarTrusted == true)
            val out = JSONObject()
                .put("avatar", nextAvatar)
                .put("avatarV108", nextTrusted)
                .put("usage", mergedUsage)
                .put("updatedAtMs", System.currentTimeMillis())
            val file = profileCacheFile(accountId)
            val tmp = File(profileCacheDir, file.name + ".tmp")
            tmp.writeText(out.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(out.toString())
                tmp.delete()
            }
        } catch (e: Exception) {
            // Cache gagal tulis bukan alasan crash; nilai di memori
            // tetap tampil untuk sesi ini.
        }
    }

    fun deleteProfileCache(accountId: String) {
        profileCacheFile(accountId).delete()
    }

    // ---------- profil VPN ----------
    fun loadProfiles(): MutableList<VpnProfile> {
        val raw = prefs.getString(KEY_PROFILES, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                VpnProfile(
                    o.getString("id"),
                    sanitizeName(o.optString("name"), "Profil VPN"),
                    o.optString("endpoint", "")
                )
            }
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    private fun saveProfiles(profiles: List<VpnProfile>) {
        val arr = JSONArray()
        for (p in profiles) {
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("endpoint", p.endpoint)
            )
        }
        prefs.edit().putString(KEY_PROFILES, arr.toString()).apply()
    }

    /**
     * Simpan profil baru dari teks .conf yang SUDAH lolos parser.
     * Teks dienkripsi sebelum menyentuh disk.
     */
    fun addProfile(name: String, confText: String, endpointSummary: String): VpnProfile {
        val profile = VpnProfile(
            id = UUID.randomUUID().toString(),
            name = sanitizeName(name, "Profil VPN"),
            endpoint = endpointSummary
        )
        val blob = Crypto.encrypt(keystoreKey(), confText)
        val file = profileFile(profile.id)
        file.writeText(blob)
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
        val profiles = loadProfiles()
        profiles.add(profile)
        saveProfiles(profiles)
        return profile
    }

    fun renameProfile(id: String, newName: String) {
        val profiles = loadProfiles()
        profiles.firstOrNull { it.id == id }?.name = sanitizeName(newName, "Profil VPN")
        saveProfiles(profiles)
    }

    fun deleteProfile(id: String) {
        profileFile(id).delete()
        saveProfiles(loadProfiles().filter { it.id != id })
        if (selectedProfileId == id) selectedProfileId = null
    }

    /** Baca + dekripsi .conf. Hanya untuk membangun tunnel; jangan tampilkan. */
    fun readConfText(id: String): String {
        val file = profileFile(id)
        if (!file.exists()) {
            throw WgConfException("File config profil ini hilang. Import ulang file .conf.")
        }
        return Crypto.decrypt(keystoreKey(), file.readText())
    }

    var selectedProfileId: String?
        get() = prefs.getString(KEY_SELECTED_PROFILE, null)
        set(value) = prefs.edit().putString(KEY_SELECTED_PROFILE, value).apply()

    // ---------- privacy isolation ----------
    var isolation: IsolationSettings
        get() = IsolationSettings(
            tzMode = parseMode(prefs.getString(KEY_TZ_MODE, null)),
            tzCustom = prefs.getString(KEY_TZ_CUSTOM, null) ?: "Asia/Singapore",
            langMode = parseMode(prefs.getString(KEY_LANG_MODE, null)),
            langCustom = prefs.getString(KEY_LANG_CUSTOM, null) ?: "en-SG"
        )
        set(value) = prefs.edit()
            .putString(KEY_TZ_MODE, value.tzMode.name)
            .putString(KEY_TZ_CUSTOM, value.tzCustom)
            .putString(KEY_LANG_MODE, value.langMode.name)
            .putString(KEY_LANG_CUSTOM, value.langCustom)
            .apply()

    private fun parseMode(raw: String?): IsolationMode =
        IsolationMode.entries.firstOrNull { it.name == raw } ?: IsolationMode.AUTO

    // ---------- izin mikrofon/kamera (per akun + host + jenis) ----------
    fun mediaDecision(
        accountId: String,
        host: String,
        kind: MediaKind
    ): StoredMediaDecision? =
        parseMediaPermissionEntry(
            mediaPermissionKey(accountId, host, kind),
            prefs.getString(mediaPermissionKey(accountId, host, kind), null)
        )?.decision

    fun saveMediaDecision(
        accountId: String,
        host: String,
        kind: MediaKind,
        decision: StoredMediaDecision
    ) {
        prefs.edit()
            .putString(mediaPermissionKey(accountId, host, kind), decision.name)
            .apply()
    }

    /** Cabut keputusan tersimpan: request berikutnya ditanya lagi. */
    fun clearMediaDecision(accountId: String, host: String, kind: MediaKind) {
        prefs.edit().remove(mediaPermissionKey(accountId, host, kind)).apply()
    }

    fun listMediaDecisions(): List<MediaPermissionEntry> =
        prefs.all.entries
            .mapNotNull { (key, value) ->
                parseMediaPermissionEntry(key, value as? String)
            }
            .sortedWith(compareBy({ it.accountId }, { it.host }, { it.kind.name }))

    fun clearMediaDecisionsForAccount(accountId: String) {
        val editor = prefs.edit()
        for (entry in listMediaDecisions()) {
            if (entry.accountId == accountId) {
                editor.remove(mediaPermissionKey(entry.accountId, entry.host, entry.kind))
            }
        }
        editor.apply()
    }

    // ---------- bahasa UI + onboarding ----------
    // Bahasa tampilan aplikasi saja; TERPISAH dari bahasa halaman
    // privacy isolation di atas. Null = belum memilih (default sistem).
    var uiLanguageRaw: String?
        get() = prefs.getString(KEY_UI_LANGUAGE, null)
        set(value) = prefs.edit().putString(KEY_UI_LANGUAGE, value).apply()

    /** Tour selesai atau dilewati; tidak ditampilkan paksa lagi. */
    var onboardingTourDone: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDING_DONE, value).apply()

    /**
     * True bila sudah ada data dari pemakaian sebelumnya (pengguna lama
     * hasil update). Harus dicek SEBELUM akun bawaan pertama dibuat,
     * supaya pengguna baru tidak terdeteksi sebagai pengguna lama.
     */
    fun hasExistingData(): Boolean =
        prefs.contains(KEY_ACCOUNTS) || prefs.contains(KEY_PROFILES) ||
            prefs.contains(KEY_VPN_DESIRED) || prefs.contains(KEY_TZ_MODE) ||
            prefs.contains(KEY_LANG_MODE) ||
            prefs.all.keys.any { isMediaPermissionKey(it) }

    // ---------- pembaruan ----------
    /** Cek pembaruan saat aplikasi dibuka (dibatasi 24 jam). Bawaan nyala. */
    var updateAutoCheck: Boolean
        get() = prefs.getBoolean(KEY_UPDATE_AUTO, true)
        set(value) = prefs.edit().putBoolean(KEY_UPDATE_AUTO, value).apply()

    /**
     * Notifikasi pembaruan berkala (WorkManager). Bawaan MATI: hanya
     * nyala atas pilihan pengguna + izin notifikasi Android.
     */
    var updateNotifyEnabled: Boolean
        get() = prefs.getBoolean(KEY_UPDATE_NOTIFY, false)
        set(value) = prefs.edit().putBoolean(KEY_UPDATE_NOTIFY, value).apply()

    /** Versi yang dipilih pengguna untuk dilewati ("Lewati versi ini"). */
    var skippedUpdateVersion: String?
        get() = prefs.getString(KEY_UPDATE_SKIPPED, null)
        set(value) = prefs.edit().putString(KEY_UPDATE_SKIPPED, value).apply()

    var lastKnownUpdateVersion: String?
        get() = prefs.getString(KEY_UPDATE_KNOWN, null)
        set(value) = prefs.edit().putString(KEY_UPDATE_KNOWN, value).apply()

    var lastUpdateCheckMs: Long
        get() = prefs.getLong(KEY_UPDATE_LAST_CHECK, 0L)
        set(value) = prefs.edit().putLong(KEY_UPDATE_LAST_CHECK, value).apply()

    // ---------- folder download + notifikasi peristiwa ----------
    /** URI tree SAF folder download pilihan pengguna; null = Downloads. */
    var downloadTreeUri: String?
        get() = prefs.getString(KEY_DOWNLOAD_TREE, null)
        set(value) = prefs.edit().putString(KEY_DOWNLOAD_TREE, value).apply()

    /** Notifikasi VPN putus/terhubung kembali. Bawaan nyala (tetap
     *  butuh izin notifikasi Android dari pengguna). */
    var notifyVpnEvents: Boolean
        get() = prefs.getBoolean(KEY_NOTIFY_VPN, true)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFY_VPN, value).apply()

    data class RecentDownload(
        val fileName: String, val location: String,
        val uri: String?, val mime: String?, val atMs: Long
    )

    /** Unduhan terakhir (maks 50) supaya bisa dibuka/dibagikan lagi
     *  dari menu Unduhan tanpa berburu folder. */
    fun recentDownloads(): List<RecentDownload> {
        val raw = prefs.getString(KEY_RECENT_DOWNLOADS, null)
            ?: return emptyList()
        return try {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                RecentDownload(
                    o.optString("name"), o.optString("loc"),
                    o.optString("uri").ifEmpty { null },
                    o.optString("mime").ifEmpty { null },
                    o.optLong("at")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun recordRecentDownload(
        fileName: String, location: String,
        uri: String?, mime: String?
    ) {
        val next = (listOf(
            RecentDownload(fileName, location, uri, mime,
                System.currentTimeMillis())
        ) + recentDownloads()).take(50)
        val arr = org.json.JSONArray()
        for (item in next) {
            arr.put(org.json.JSONObject().apply {
                put("name", item.fileName)
                put("loc", item.location)
                put("uri", item.uri ?: "")
                put("mime", item.mime ?: "")
                put("at", item.atMs)
            })
        }
        prefs.edit().putString(KEY_RECENT_DOWNLOADS, arr.toString())
            .apply()
    }

    /** Notifikasi pesan selesai / kartu approval menunggu saat
     *  aplikasi di belakang layar. Bawaan nyala (tetap butuh izin
     *  notifikasi Android dari pengguna). */
    var notifyMessages: Boolean
        get() = prefs.getBoolean(KEY_NOTIFY_MESSAGES, true)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFY_MESSAGES, value).apply()

    /** Izin notifikasi sudah pernah diminta sekali di awal. */
    var notifyPermissionAsked: Boolean
        get() = prefs.getBoolean(KEY_NOTIFY_PERMISSION_ASKED, false)
        set(value) = prefs.edit()
            .putBoolean(KEY_NOTIFY_PERMISSION_ASKED, value).apply()

    var notifyDownloads: Boolean
        get() = prefs.getBoolean(KEY_NOTIFY_DOWNLOAD, true)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFY_DOWNLOAD, value).apply()

    /** Suara notifikasi peristiwa. Bawaan mati (senyap). */
    var notifySound: Boolean
        get() = prefs.getBoolean(KEY_NOTIFY_SOUND, false)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFY_SOUND, value).apply()

    // ---------- keadaan VPN terakhir (untuk startup fail-closed) ----------
    var vpnDesiredOn: Boolean
        get() = prefs.getBoolean(KEY_VPN_DESIRED, false)
        set(value) = prefs.edit().putBoolean(KEY_VPN_DESIRED, value).apply()

    private fun profileFile(id: String): File {
        // id selalu UUID dari kita; tetap saring supaya tidak ada path traversal.
        val safe = id.replace(Regex("[^A-Za-z0-9-]"), "")
        return File(profilesDir, "$safe.enc")
    }

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    // ---------- Bank API Key + rahasia umum (terenkripsi) ----------
    // Nilai hanya di file terenkripsi AES-GCM kunci Android
    // Keystore; SharedPreferences hanya menyimpan NAMA-nya.
    // Nilai utuh tidak pernah ke UI/log (UI pakai maskSecret).
    private val secretsDir =
        File(appContext.filesDir, "secrets").apply { mkdirs() }

    private fun secretFile(name: String): File {
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        return File(secretsDir, "$safe.enc")
    }

    fun secretNames(): List<String> =
        (prefs.getStringSet(KEY_SECRET_NAMES, emptySet()) ?: emptySet())
            .sorted()

    fun saveSecret(name: String, value: String) {
        val clean = name.trim().take(80)
        if (clean.isBlank() || value.isBlank()) return
        secretFile(clean).writeText(Crypto.encrypt(keystoreKey(), value))
        val names = secretNames().toMutableSet(); names.add(clean)
        prefs.edit().putStringSet(KEY_SECRET_NAMES, names).apply()
    }

    fun loadSecret(name: String): String? = try {
        val f = secretFile(name)
        if (f.exists()) Crypto.decrypt(keystoreKey(), f.readText()) else null
    } catch (e: Exception) { null }

    fun deleteSecret(name: String) {
        secretFile(name).delete()
        val names = secretNames().toMutableSet(); names.remove(name)
        prefs.edit().putStringSet(KEY_SECRET_NAMES, names).apply()
    }

    // ---------- Muse Talk tim / Stok / Skill (data lokal) ----------
    var teamDataJson: String
        get() = prefs.getString(KEY_TEAM_DATA, "[]") ?: "[]"
        set(value) = prefs.edit().putString(KEY_TEAM_DATA, value).apply()

    var teamDivisionsJson: String
        get() = prefs.getString(KEY_TEAM_DIVISIONS, "[\"Umum\"]")
            ?: "[\"Umum\"]"
        set(value) =
            prefs.edit().putString(KEY_TEAM_DIVISIONS, value).apply()

    /** Supabase milik pengguna sendiri; anon key terenkripsi. */
    var supabaseUrl: String
        get() = prefs.getString(KEY_SUPABASE_URL, "") ?: ""
        set(value) =
            prefs.edit().putString(KEY_SUPABASE_URL, value.trim()).apply()

    // ---------- Proxy manual (global + per akun) ----------
    var manualProxyGlobal: String
        get() = prefs.getString(KEY_PROXY_GLOBAL, "") ?: ""
        set(value) =
            prefs.edit().putString(KEY_PROXY_GLOBAL, value.trim()).apply()

    fun manualProxyFor(accountId: String): String {
        val raw = prefs.getString(KEY_PROXY_PER_ACCOUNT, null) ?: return ""
        return try {
            JSONObject(raw).optString(accountId, "")
        } catch (e: Exception) { "" }
    }

    fun setManualProxyFor(accountId: String, value: String) {
        val raw = prefs.getString(KEY_PROXY_PER_ACCOUNT, null)
        val obj = try {
            if (raw != null) JSONObject(raw) else JSONObject()
        } catch (e: Exception) { JSONObject() }
        if (value.isBlank()) obj.remove(accountId)
        else obj.put(accountId, value.trim())
        prefs.edit().putString(KEY_PROXY_PER_ACCOUNT, obj.toString()).apply()
    }

    companion object {
        // Avatar bridge 128px; batas longgar anti file bengkak.
        private const val MAX_AVATAR_CHARS = 512 * 1024
        private const val KEY_ALIAS = "musedeck-conf-key"
        private const val KEY_ACCOUNTS = "accounts"
        private const val KEY_ACTIVE_ACCOUNT = "activeAccountId"
        private const val KEY_HEADING_LABEL = "heading_label"
        private const val KEY_CATEGORIES = "categories"
        private const val KEY_PROFILES = "profiles"
        private const val KEY_SELECTED_PROFILE = "selectedProfileId"
        private const val KEY_VPN_DESIRED = "vpnDesiredOn"
        private const val KEY_TZ_MODE = "isolationTzMode"
        private const val KEY_TZ_CUSTOM = "isolationTzCustom"
        private const val KEY_LANG_MODE = "isolationLangMode"
        private const val KEY_LANG_CUSTOM = "isolationLangCustom"
        private const val KEY_UI_LANGUAGE = "uiLanguage"
        private const val KEY_ONBOARDING_DONE = "onboardingTourDone"
        private const val KEY_UPDATE_AUTO = "updateAutoCheck"
        private const val KEY_UPDATE_NOTIFY = "updateNotifyEnabled"
        private const val KEY_UPDATE_SKIPPED = "skippedUpdateVersion"
        private const val KEY_UPDATE_KNOWN = "lastKnownUpdateVersion"
        private const val KEY_UPDATE_LAST_CHECK = "lastUpdateCheckMs"
        private const val KEY_DOWNLOAD_TREE = "downloadTreeUri"
        private const val KEY_NOTIFY_VPN = "notifyVpnEvents"
        private const val KEY_NOTIFY_DOWNLOAD = "notifyDownloads"
        private const val KEY_NOTIFY_MESSAGES = "notifyMessages"
        private const val KEY_NOTIFY_PERMISSION_ASKED = "notifyPermissionAsked"
        private const val KEY_NOTIFY_SOUND = "notifySound"
        private const val KEY_RECENT_DOWNLOADS = "recentDownloads"
        private const val KEY_UNREAD = "unreadCounts"
        private const val KEY_AA_CATEGORIES = "autoApproveCategories"
        private const val KEY_AA_SLOTS = "autoApproveSlots"
        private const val KEY_SECRET_NAMES = "secretNames"
        private const val KEY_TEAM_DATA = "teamData"
        private const val KEY_TEAM_DIVISIONS = "teamDivisions"
        private const val KEY_SUPABASE_URL = "supabaseUrl"
        private const val KEY_PROXY_GLOBAL = "manualProxyGlobal"
        private const val KEY_PROXY_PER_ACCOUNT = "manualProxyPerAccount"
    }
}
