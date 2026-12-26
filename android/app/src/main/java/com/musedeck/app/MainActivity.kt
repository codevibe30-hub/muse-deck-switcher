package com.musedeck.app

import android.Manifest
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.provider.MediaStore
import android.util.Base64
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupWindow
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.net.toUri
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import org.json.JSONObject

/**
 * Muse Deck Android: banyak akun Muse (WebView profil terisolasi) + VPN
 * WireGuard tanam satu klik, GLOBAL untuk seluruh aplikasi.
 *
 * Fail-closed: selama VPN menyambung/gagal, overlay menutup WebView,
 * shouldInterceptRequest menolak semua muatan, dan muse.ai tidak dimuat
 * sebelum IP terbukti berganti lewat tunnel.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var store: Store
    private lateinit var tunnelManager: TunnelManager

    // Bahasa tampilan aplikasi (English/Bahasa Indonesia). Terpisah
    // dari bahasa halaman privacy isolation; mengganti ini tidak
    // mengubah yang dilihat website.
    private var uiLang: UiLanguage = UiLanguage.ENGLISH
    private var mainUiStarted = false

    /** Teks UI dalam bahasa terpilih: s(Bahasa Indonesia, English). */
    private fun s(id: String, en: String): String =
        if (uiLang == UiLanguage.INDONESIAN) id else en

    private fun mediaKindLabel(kind: MediaKind): String = when (kind) {
        MediaKind.AUDIO -> s("Mikrofon", "Microphone")
        MediaKind.VIDEO -> s("Kamera", "Camera")
    }
    private val io = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var accounts = mutableListOf<Account>()
    /** Kategori dashboard terkelola (v1.1.5), persisten di Store. */
    private var categories = mutableListOf<String>()
    private var profiles = mutableListOf<VpnProfile>()
    private var activeAccountId: String? = null
    private val webViews = mutableMapOf<String, WebView>()
    private var multiProfileSupported = false

    @Volatile
    private var vpnState = VpnState()
    @Volatile
    private var intentionalStop = false
    private var lastDirectIp: String? = null
    private var vpnWasFailed = false
    private var pendingConnectProfile: VpnProfile? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var popupDialog: AlertDialog? = null
    private var popupWebView: WebView? = null
    private val pendingBlobDownloads =
        java.util.concurrent.ConcurrentHashMap<String, PendingBlobDownload>()
    // Download-attribute filenames captured from page clicks: the
    // WebView download listener never sees the `download` name for
    // blob:/data: URLs, so without this every photo would get a
    // generic dated name instead of its real one.
    private val pendingDownloadNames =
        java.util.concurrent.ConcurrentHashMap<String, String>()
    // "Simpan & bagikan" (long-press): download berikutnya langsung
    // membuka share sheet sesudah tersimpan.
    @Volatile private var shareNextDownload = false
    @Volatile private var lastProgressNotifyMs = 0L
    private val downloadNameHandlers =
        mutableMapOf<WebView, ScriptHandler>()
    private var testNoHome = false
    // Hanya build debug (emulator CI): halaman uji getUserMedia lokal
    // dengan origin https://muse.ai, supaya dialog izin native bisa
    // dibuktikan tanpa login. Release tidak pernah membaca extra ini.
    private var testMediaKind: MediaKind? = null
    // Hanya build debug (emulator CI): halaman uji autofill email lokal
    // dengan origin https://muse.ai. Release tidak membaca extra ini.
    private var testAutofill = false
    // Hanya build debug (emulator CI): halaman artifact-like lokal
    // (HTML/JS/tombol/download/link/permission/storage per akun).
    private var testArtifact = false
    private val isolationHandlers = mutableMapOf<WebView, ScriptHandler>()
    private var lastIsolationScript: String? = null

    // Views
    private lateinit var dashboardScroll: ScrollView
    private lateinit var dashboardRoot: LinearLayout
    private var dashTab = 0
    private val dashTabSections = mutableListOf<LinearLayout>()
    private val dashTabButtons = mutableListOf<Button>()
    private var summaryContainer: LinearLayout? = null
    private var monitorSection: LinearLayout? = null
    private var sesiSection: LinearLayout? = null
    private var statusFilter = 1 // 0 semua, 1 aktif, 2 nonaktif
    private var broadcastImageUris: List<Uri> = emptyList()
    private var broadcastImageLabel: TextView? = null
    private var skillFileUri: Uri? = null
    private var skillFileLabel: TextView? = null
    private var dashboardOpen = false
    private var homeButton: Button? = null
    private var unifiedNavView: LinearLayout? = null
    private var navHandleView: Button? = null
    private var mainContentView: LinearLayout? = null
    private var navHidden = false
    private lateinit var activeAccountLabel: TextView
    private lateinit var topVpnText: TextView
    private lateinit var accountSection: LinearLayout
    private lateinit var vpnSection: LinearLayout
    private lateinit var settingsSection: LinearLayout
    private lateinit var manageProfilesButton: Button
    private var addAccountBtn: Button? = null
    private var bottomSwitcherButton: Button? = null
    private var dashboardSubtitle: TextView? = null
    // Usage per akun dari bridge Muse Switcher kita (muse_bridge.js):
    // remainingPercent weekly, extraRemainingPercent bonus, resetText.
    // v1.0.7: dimuat dari cache persisten Store saat start dan ditulis
    // balik tiap laporan bridge, jadi dashboard langsung menampilkan
    // avatar/Weekly/Bonus terakhir tanpa harus membuka akunnya dulu.
    private val usageByAccount = mutableMapOf<String, JSONObject>()
    private val avatarByAccount = mutableMapOf<String, String>()
    private val profileUpdatedAtMs = mutableMapOf<String, Long>()
    // Refresh latar dashboard: satu WebView tersembunyi bergiliran
    // untuk akun login yang cache-nya basi/belum ada. Akun aktif dan
    // dashboard tidak pernah diganggu; sesi/cookie tidak disentuh.
    private val bgRefreshQueue = ArrayDeque<String>()
    private var bgRefreshWebView: WebView? = null
    private var bgRefreshAccountId: String? = null
    private var bgRefreshQuotaSeen = false
    private var lastBgSweepMs = 0L
    // Sinkron manual tombol \u21bb dashboard: semua akun berurutan,
    // satu jalan, ketukan selama proses tidak menumpuk request.
    private var syncButton: Button? = null
    private var syncInProgress = false
    private val syncQueue = ArrayDeque<String>()
    private var syncCurrentId: String? = null
    private var syncQuotaSeen = false
    private var syncHiddenWebView: WebView? = null
    private var syncSuccessCount = 0
    private var syncFailCount = 0
    // Filter kategori dashboard: null = Semua, "" = Tanpa kategori,
    // OFF_FILTER = kategori tetap Off, selain itu nama kategori.
    // Bawaan YT/Affiliate/Microstock + kategori bebas buatan
    // pengguna dari kartu akun. Akun OFF (sleeping, switch mati di
    // kartu dashboard, hemat RAM) hanya tampil di Off; akun ON
    // tampil normal di kategorinya dan tidak tampil di Off.
    // Kategori asal akun OFF tetap disimpan di account.category.
    private var categoryFilter: String? = null
    // Notif latar: status bot per akun dari bridge + anti-spam.
    private var appInForeground = true
    private val lastBotStateByAccount = mutableMapOf<String, String>()
    private val lastNotifyAtByAccount = mutableMapOf<String, Long>()
    private val lastSnippetByAccount = mutableMapOf<String, String>()
    private var notifyPermissionInitialAsk = false
    private val cloneLabel: String
        get() = when {
            packageName.endsWith("2") -> "2"
            packageName.endsWith("3") -> "3"
            else -> "1"
        }
    private var rootFrame: FrameLayout? = null
    private var tourOverlay: FrameLayout? = null
    private var tourStepIndex = 0
    private var tourOnDone: (() -> Unit)? = null
    private var tourHighlighted: Pair<View, Drawable?>? = null
    private lateinit var statusText: TextView
    private lateinit var ipText: TextView
    private lateinit var vpnSwitch: SwitchCompat
    private var autoApproveSubSection: LinearLayout? = null
    private var autoApproveStatusText: TextView? = null
    private lateinit var retryButton: Button
    private lateinit var accountArea: FrameLayout
    private lateinit var webContainer: FrameLayout
    private lateinit var blockedOverlay: LinearLayout
    private var sleepingPlaceholder: LinearLayout? = null
    private lateinit var blockedTitle: TextView
    private lateinit var blockedMessage: TextView
    private lateinit var progressBar: ProgressBar
    // Banner jalan-keluar pratinjau browser macet loading.
    private var previewStuckBanner: LinearLayout? = null
    private var previewLoadingSinceMs = 0L
    private var previewWatchdogStarted = false
    private lateinit var multiProfileNote: TextView
    private var testResultText: TextView? = null

    // Antrean request mic/kamera WebView yang sedang diputuskan.
    private class PendingMediaRequest(
        val request: PermissionRequest,
        val accountId: String,
        val host: String,
        val kinds: List<MediaKind>
    ) {
        var index = 0
        val approved = mutableSetOf<MediaKind>()
    }

    private var pendingMedia: PendingMediaRequest? = null
    private val mediaQueue = ArrayDeque<PendingMediaRequest>()
    private var mediaDialog: AlertDialog? = null

    private val night: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    // v1.2.0: layout desain 4 (kartu ringkasan, chip, kartu akun,
    // menu cepat) di-combine struktur + palet MUSENATIX pilihan
    // Baginda Raja: hitam pekat, kartu abu gelap lembut, aksen
    // putih, teks abu lembut, sudut membulat besar, tanpa
    // glassmorphism, tidak kontras menyakitkan. Light pasangan
    // ivory lembut tema yang sama.
    private val canvas get() = if (night) Color.parseColor("#000000") else Color.parseColor("#f7f3ec")
    private val card get() = if (night) Color.parseColor("#141416") else Color.parseColor("#fffdf8")
    private val ink get() = if (night) Color.parseColor("#f5f5f7") else Color.parseColor("#201d18")
    private val inkSecondary
        get() = if (night) Color.argb(170, 235, 235, 240) else Color.argb(160, 40, 36, 30)
    private val accent
        get() = if (night) Color.parseColor("#f5f5f7") else Color.parseColor("#201d18")
    private val onAccent
        get() = if (night) Color.parseColor("#111111") else Color.parseColor("#fffdf8")
    private val hairline
        get() = if (night) Color.parseColor("#26262a") else Color.parseColor("#e6ded0")
    private val fillControl get() = Color.argb(31, 120, 120, 128)
    private val success get() = Color.parseColor("#34c759")
    private val danger get() = Color.parseColor("#ff3b30")
    private val warning get() = Color.parseColor("#ff9500")

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun roundedBg(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    /**
     * Permukaan solid minimalis: kartu abu gelap solid di Dark,
     * putih solid di Light, garis tepi tipis. Tanpa blur kaca,
     * tanpa transparansi, tanpa gradien (Baginda Raja menolak
     * glassmorphism 2026-12-22, memilih Dark Solid Minimalis).
     * Nama fungsi dipertahankan supaya semua pemanggil tidak berubah.
     */
    private fun glassBg(
        radiusDp: Int,
        selected: Boolean = false,
        pekat: Boolean = false
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(minOf(radiusDp, 28)).toFloat()
        setColor(
            when {
                selected && night -> Color.parseColor("#26262a")
                selected -> Color.parseColor("#efe7d8")
                pekat && night -> Color.parseColor("#1b1b1d")
                pekat -> Color.parseColor("#fffdf8")
                night -> Color.parseColor("#141416")
                else -> Color.parseColor("#fffdf8")
            }
        )
        setStroke(dp(1), hairline)
    }

    /** Aksen biru solid untuk aksi utama (Tambah akun, Beranda aktif). */
    private fun glassAccentBg(radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(minOf(radiusDp, 28)).toFloat()
            setColor(accent)
        }

    /** Latar dashboard solid, tanpa gradien. */
    private fun dashboardBg(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(canvas)
    }

    // ---------------- Activity result launchers ----------------

    private val vpnConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val profile = pendingConnectProfile
            pendingConnectProfile = null
            if (allAccountsOff()) return@registerForActivityResult
            if (result.resultCode == RESULT_OK && profile != null) {
                connectVpn(profile)
            } else {
                store.vpnDesiredOn = false
                dispatch(VpnEvent.GoDirect(lastDirectIp))
                toast(s("Izin VPN tidak diberikan. VPN tetap mati.",
                    "VPN permission was not granted. The VPN stays off."))
                renderState()
            }
        }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importConf(uri)
        }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = filePathCallback
            filePathCallback = null
            val uris = if (result.resultCode == RESULT_OK) {
                WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            } else {
                null
            }
            callback?.onReceiveValue(uris)
        }

    // Pilih BANYAK gambar sekaligus untuk Broadcast bulk.
    private val broadcastImagesLauncher =
        registerForActivityResult(
            ActivityResultContracts.OpenMultipleDocuments()
        ) { uris ->
            broadcastImageUris = uris
            updateBroadcastImageLabel()
        }

    // Pilih paket skill (zip/file) untuk Transfer Skill.
    private val skillFileLauncher =
        registerForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            skillFileUri = uri
            skillFileLabel?.text = if (uri == null) {
                s("Belum ada file skill dipilih.",
                    "No skill file chosen yet.")
            } else {
                s("File skill: ", "Skill file: ") + displayName(uri)
            }
        }

    // Izin notifikasi pembaruan: diminta HANYA saat pengguna
    // menyalakan notifikasi berkala di Pengaturan, lalu Pembaruan.
    private val notificationPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) {
                store.updateNotifyEnabled = true
                if (anyAccountOn()) UpdateWorker.schedule(this)
                toast(
                    s(
                        "Notifikasi pembaruan berkala nyala.",
                        "Periodic update notifications are on."
                    )
                )
            } else {
                store.updateNotifyEnabled = false
                toast(
                    s(
                        "Izin notifikasi tidak diberikan. Notifikasi " +
                            "berkala tetap mati; cek manual tetap bisa.",
                        "Notification permission was not granted. " +
                            "Periodic notifications stay off; manual " +
                            "checks still work."
                    )
                )
            }
            updatesDialog()
        }

    // Simpan laporan diagnostik ke file pilihan pengguna (SAF).
    private val saveDiagnosticsLauncher =
        registerForActivityResult(
            ActivityResultContracts.CreateDocument("text/plain")
        ) { uri ->
            if (uri == null) return@registerForActivityResult
            io.execute {
                try {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(diagnosticsReport().toByteArray(Charsets.UTF_8))
                    } ?: throw IllegalStateException("openOutputStream null")
                    runOnUiThread {
                        toast(
                            s(
                                "Laporan diagnostik tersimpan.",
                                "Diagnostics report saved."
                            )
                        )
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        toast(
                            s(
                                "Gagal menyimpan laporan diagnostik.",
                                "Could not save the diagnostics report."
                            )
                        )
                    }
                }
            }
        }

    // Folder download custom via SAF (Storage Access Framework).
    private val downloadTreeLauncher =
        registerForActivityResult(
            ActivityResultContracts.OpenDocumentTree()
        ) { uri ->
            if (uri == null) return@registerForActivityResult
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                store.downloadTreeUri = uri.toString()
                toast(
                    s(
                        "Folder download custom tersimpan.",
                        "Custom download folder saved."
                    )
                )
            } catch (e: Exception) {
                toast(
                    s(
                        "Folder itu tidak bisa dipakai untuk download.",
                        "That folder cannot be used for downloads."
                    )
                )
            }
            downloadsDialog()
        }

    // Izin notifikasi peristiwa (VPN/download/suara).
    private val eventNotificationPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            toast(
                if (granted) {
                    s(
                        "Izin notifikasi diberikan.",
                        "Notification permission granted."
                    )
                } else {
                    s(
                        "Izin notifikasi tidak diberikan; notifikasi " +
                            "peristiwa tidak akan tampil.",
                        "Notification permission was not granted; " +
                            "event notifications will not appear."
                    )
                }
            )
            if (notifyPermissionInitialAsk) {
                notifyPermissionInitialAsk = false
            } else {
                notificationsDialog()
            }
        }

    // Runtime permission Android (RECORD_AUDIO/CAMERA), diminta HANYA
    // setelah pengguna menyetujui dialog izin di dalam aplikasi.
    private val mediaRuntimeLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { grants ->
            val pending = pendingMedia ?: return@registerForActivityResult
            finishMediaRequest(pending, grants)
        }

    // ---------------- Lifecycle ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Hanya build debug (emulator CI): jangan muat muse.ai yang berat
        // supaya SystemUI emulator tidak ANR; alur native tetap diuji penuh.
        testNoHome = BuildConfig.DEBUG &&
            intent?.getBooleanExtra("musedeck_test_no_home", false) == true
        testAutofill = BuildConfig.DEBUG &&
            intent?.getBooleanExtra("musedeck_test_autofill", false) == true
        testArtifact = BuildConfig.DEBUG &&
            intent?.getBooleanExtra("musedeck_test_artifact", false) == true
        AppLog.init(this)
        AppLog.log("app_start version=${BuildConfig.VERSION_NAME}")
        testMediaKind = if (BuildConfig.DEBUG) {
            when (intent?.getStringExtra("musedeck_test_media")) {
                "audio" -> MediaKind.AUDIO
                "video" -> MediaKind.VIDEO
                else -> null
            }
        } else {
            null
        }
        store = Store(this)
        tunnelManager = TunnelManager(this)
        // Cek data lama SEBELUM akun bawaan dibuat: pengguna baru harus
        // ketemu layar pilih bahasa + tour, pengguna lama hasil update
        // tidak boleh dipaksa onboarding.
        val hasExistingData = store.hasExistingData()
        uiLang = UiLanguage.INDONESIAN // full Indonesia (perintah Baginda Raja)
        multiProfileSupported =
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

        accounts = store.loadAccounts()
        categories = loadCategories()
        // Akun bawaan pertama dibuat di startMainUi(), sesudah bahasa
        // dipilih: namanya mengikuti bahasa pilihan, dan kalau aplikasi
        // ditutup di layar pilih bahasa/tour, launch berikutnya tetap
        // dianggap pengguna baru (belum ada data tersimpan).
        if (!multiProfileSupported && accounts.size > 1) {
            // WebView HP ini tidak bisa mengisolasi profil: jujur satu akun.
            accounts = mutableListOf(accounts.first())
            store.saveAccounts(accounts)
        }
        activeAccountId = store.activeAccountId?.takeIf { id -> accounts.any { it.id == id } }
            ?: accounts.firstOrNull()?.id
        profiles = store.loadProfiles()
        loadProfileCaches()

        if (!store.onboardingTourDone) store.onboardingTourDone = true
        startMainUi()
    }

    private fun systemLanguage(): String? =
        resources.configuration.locales.get(0)?.language

    /** UI utama + startup VPN fail-closed. Sekali saja per proses. */
    private fun startMainUi() {
        if (mainUiStarted) return
        mainUiStarted = true
        lastNightMode = night
        if (accounts.isEmpty()) {
            accounts.add(
                Account(UUID.randomUUID().toString(), s("Akun 1", "Account 1"))
            )
            activeAccountId = accounts.first().id
        }
        store.saveAccounts(accounts)
        buildUi()
        renderAccounts()

        tunnelManager.onTunnelStateChanged = { state ->
            if (state == com.wireguard.android.backend.Tunnel.State.DOWN &&
                !intentionalStop &&
                (vpnState.status == VpnStatus.CONNECTED ||
                    vpnState.status == VpnStatus.CONNECTING)
            ) {
                runOnUiThread {
                    vpnWasFailed = true
                    EventNotifications.notifyVpnDropped(this, store)
                    dispatch(
                        VpnEvent.ConnectFail(
                            s(
                                "Tunnel VPN putus. Trafik diblokir supaya IP asli tidak bocor. " +
                                    "Klik Coba lagi, atau matikan VPN.",
                                "The VPN tunnel dropped. Traffic is blocked so your real IP " +
                                    "does not leak. Tap Try again, or turn the VPN off."
                            )
                        )
                    )
                    stopAllLoading()
                    renderState()
                    scheduleVpnReconnect(s(
                        "tunnel putus", "tunnel dropped"))
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (tourOverlay != null) {
                    if (tourStepIndex > 0) showTourStep(tourStepIndex - 1)
                    else finishTour()
                    return
                }
                if (dashboardOpen) {
                    closeDashboard()
                    return
                }
                val popup = popupWebView
                if (popup != null) {
                    if (popup.canGoBack()) popup.goBack() else closePopup()
                    return
                }
                val web = activeWebView()
                if (web != null && web.canGoBack() && !vpnState.blocked) {
                    web.goBack()
                } else {
                    // Jangan bunuh proses: tunnel + sesi akun tetap hidup.
                    moveTaskToBack(true)
                }
            }
        })

        // Startup menghormati keadaan terakhir (fail-closed).
        val selected = profiles.firstOrNull { it.id == store.selectedProfileId }
        val activeSleeping =
            accounts.firstOrNull { it.id == activeAccountId }?.sleeping == true
        if (allAccountsOff()) {
            // Semua akun OFF: nol jaringan sejak startup. Tunnel
            // hanya melayani package ini (akun-akunnya), jadi ikut
            // dimatikan; keinginan VPN tersimpan dan disambung lagi
            // saat akun pertama di-ON-kan. Tanpa probe IP, tanpa
            // WebView akun mana pun dibangun.
            showAccount(activeAccountId!!, loadHome = false)
            stopMonitor()
            io.execute {
                intentionalStop = true
                tunnelManager.stop()
                intentionalStop = false
            }
        } else if (activeSleeping) {
            store.vpnDesiredOn = store.vpnDesiredOn && selected != null
            showAccount(activeAccountId!!, loadHome = false)
            if (store.vpnDesiredOn && selected != null) {
                requestConnect(selected)
            } else {
                store.vpnDesiredOn = false
                refreshDirectIp()
            }
        } else if (store.vpnDesiredOn && selected != null) {
            showAccount(activeAccountId!!, loadHome = false)
            requestConnect(selected)
        } else {
            store.vpnDesiredOn = false
            showAccount(activeAccountId!!, loadHome = true)
            refreshDirectIp()
        }
        // Perintah Baginda Raja: pertama kali aplikasi dibuka
        // (cold start) harus langsung di dashboard Beranda, bukan
        // WebView akun terakhir. Akun aktif terakhir tetap diingat
        // (activeAccountId + sesi utuh di belakang dashboard);
        // ketuk akun di dashboard untuk masuk seperti biasa.
        openDashboard()
        // Dibuka dari ketukan notifikasi: langsung ke akun itu,
        // mengalahkan aturan dashboard-pertama.
        openAccountFromIntent(intent)
        renderState()
        // Halaman uji emulator (debug saja): origin muse.ai supaya
        // getUserMedia memicu dialog izin native yang sama seperti
        // voice input asli. Fail-closed tetap berlaku: saat VPN
        // memblokir, halaman uji tidak dimuat.
        val testKind = testMediaKind
        if (testKind != null && !vpnState.blocked) {
            activeWebView()?.loadDataWithBaseURL(
                HOME_URL, debugMediaTestPage(testKind), "text/html", "utf-8",
                HOME_URL
            )
        }
        if (testAutofill && !vpnState.blocked) {
            activeWebView()?.loadDataWithBaseURL(
                HOME_URL, debugAutofillTestPage(), "text/html", "utf-8",
                HOME_URL
            )
        }
        if (testArtifact && !vpnState.blocked) {
            activeWebView()?.loadDataWithBaseURL(
                HOME_URL, debugArtifactTestPage(), "text/html", "utf-8",
                HOME_URL
            )
        }
        // Startup: laporkan crash sebelumnya (sekali), jadwalkan ulang
        // notifikasi berkala bila opt-in, cek pembaruan otomatis
        // terbatas 24 jam. Semua tidak menghalangi pemakaian.
        if (AppLog.hasUnseenCrash() && tourOnDone == null) {
            mainHandler.postDelayed({ previousCrashDialog() }, 800)
        }
        if (store.updateNotifyEnabled && anyAccountOn()) {
            UpdateWorker.schedule(this)
        }
        if (tourOnDone == null) maybeAutoUpdateCheck()
    }

    /**
     * Shortcut keyboard fisik: Ctrl+1..9 pindah akun, Ctrl+Tab /
     * Ctrl+Shift+Tab akun berikut/sebelum, Ctrl+T tambah akun.
     * Tanpa keyboard fisik tidak berpengaruh apa-apa.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && mainUiStarted) {
            val action = shortcutAction(
                event.keyCode, event.isCtrlPressed, event.isShiftPressed
            )
            if (action != null) {
                when (action) {
                    is ShortcutAction.SwitchTo ->
                        accounts.getOrNull(action.index)?.let {
                            switchAccount(it.id)
                        }
                    ShortcutAction.NextAccount -> cycleAccount(+1)
                    ShortcutAction.PreviousAccount -> cycleAccount(-1)
                    ShortcutAction.AddAccount -> addAccountDialog()
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** Ada minimal satu akun ON: gerbang semua aktivitas jaringan. */
    private fun anyAccountOn(): Boolean = accounts.any { !it.sleeping }

    /** Semua akun OFF: nol jaringan, nol deteksi internet/IP. */
    private fun allAccountsOff(): Boolean =
        accounts.isNotEmpty() && accounts.none { !it.sleeping }

    private fun cycleAccount(delta: Int) {
        // Shortcut pindah akun hanya mengitari akun ON.
        val on = accounts.filter { !it.sleeping }
        if (on.size < 2) return
        val current = on.indexOfFirst { it.id == activeAccountId }
        val next = if (current < 0) 0 else
            ((current + delta) % on.size + on.size) % on.size
        switchAccount(on[next].id)
    }

    override fun onResume() {
        super.onResume()
        appInForeground = true
        // Aplikasi di depan: pemantau latar tidak perlu jalan.
        WatchService.stop(this)
        // Izin notifikasi Android 13+: minta sekali di awal bila
        // notif pesan/approval nyala, supaya notif latar bisa
        // keluar. Ditolak = tidak diminta berulang-ulang.
        if (::store.isInitialized && store.notifyMessages &&
            !store.notifyPermissionAsked &&
            Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            store.notifyPermissionAsked = true
            notifyPermissionInitialAsk = true
            eventNotificationPermissionLauncher.launch(
                android.Manifest.permission.POST_NOTIFICATIONS
            )
        }
    }

    override fun onPause() {
        super.onPause()
        appInForeground = false
        // Ke belakang layar: nyalakan pemantau latar supaya
        // proses + WebView akun tetap hidup dan bridge tetap
        // bisa melaporkan approval/pesan selesai. WebView TIDAK
        // di-pause di sini, timer JS-nya harus tetap jalan.
        // Watcher hanya untuk akun ON: bila semua OFF tidak ada
        // WebView yang dipantau, layanan latar tidak dinyalakan.
        if (::store.isInitialized && store.notifyMessages &&
            accounts.any { !it.sleeping }) {
            WatchService.start(this)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openAccountFromIntent(intent)
    }

    /** Ketuk notifikasi pesan/approval: buka akun terkait. */
    private fun openAccountFromIntent(intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_OPEN_ACCOUNT_ID) ?: return
        intent.removeExtra(EXTRA_OPEN_ACCOUNT_ID)
        if (!mainUiStarted) return
        if (accounts.any { it.id == id }) switchAccount(id)
    }

    override fun onDestroy() {
        mediaDialog?.dismiss()
        mediaDialog = null
        pendingMedia?.request?.deny()
        pendingMedia = null
        for (queued in mediaQueue) queued.request.deny()
        mediaQueue.clear()
        mainHandler.removeCallbacksAndMessages(null)
        io.shutdownNow()
        super.onDestroy()
    }

    // ---------------- UI ----------------

    private fun label(text: String, sizeSp: Float, bold: Boolean = false, color: Int = ink): TextView =
        TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    /**
     * Tombol standar: teks SELALU utuh (boleh wrap 2-3 baris, tidak
     * pernah dipotong "..."), target sentuh minimal 48dp. Ini akar
     * perbaikan keluhan tombol kepotong di HP fisik: deretan tombol
     * horizontal lama melebihi lebar layar sehingga teks ter-ellipsize
     * dan sebagian tombol keluar layar / tidak bisa diketuk.
     */
    private fun smallButton(text: String, onClick: () -> Unit = {}): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 15f
            setTextColor(ink)
            background = glassBg(20)
            elevation = dp(2).toFloat()
            setPadding(dp(14), dp(8), dp(14), dp(8))
            minHeight = dp(48)
            minWidth = 0
            minimumWidth = 0
            isSingleLine = false
            maxLines = 3
            ellipsize = null
            setOnClickListener { onClick() }
        }

    /** Ikon vektor outline satu gaya (DeckIcons), bukan glyph/emoji. */
    private fun Button.withDeckIcon(
        icon: DeckIcon, color: Int, sizeDp: Int = 20, top: Boolean = false
    ): Button {
        val d = DeckIconDrawable(icon, color, dp(sizeDp))
        if (top) setCompoundDrawables(null, d, null, null)
        else setCompoundDrawables(d, null, null, null)
        compoundDrawablePadding = dp(if (top) 3 else 8)
        return this
    }

    /**
     * Layar utama bersih: bar atas tipis (nama akun aktif, status
     * VPN ringkas), WebView/dashboard memenuhi sisa layar, dan
     * SATU navigation bar floating di bawah (pill membulat penuh,
     * margin kiri-kanan-bawah, bayangan halus) yang memuat SEMUA
     * tombol: Akun|Monitor|Sesi|Pengaturan|Ganti akun|Muat
     * ulang. Akun = dashboard itu sendiri (satu permukaan,
     * tanpa tombol Beranda duplikat). Tidak ada bar kedua.
     * Padding bawah konten
     * menjaga composer/isi dashboard tidak tertutup pill.
     */
    private fun buildUi() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(canvas)
            setPadding(0, 0, 0, dp(88))
        }
        mainContentView = content

        // Bar atas tipis: akun aktif + status VPN ringkas (tanpa hamburger).
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(2), dp(12), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        activeAccountLabel = label("", 17f, bold = true).apply {
            isSingleLine = false
            maxLines = 2
            ellipsize = null
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        topBar.addView(activeAccountLabel)
        topVpnText = label(s("VPN mati", "VPN off"), 13f, bold = true).apply {
            isSingleLine = false
            maxLines = 2
            ellipsize = null
            gravity = Gravity.END
            setPadding(dp(8), 0, 0, 0)
        }
        topBar.addView(topVpnText)
        content.addView(topBar)

        // Coba lagi hanya tampil saat VPN gagal: satu baris penuh.
        retryButton = smallButton(s("Coba lagi sambungkan VPN", "Try connecting the VPN again")) {
            val selected = profiles.firstOrNull { it.id == store.selectedProfileId }
            if (selected != null) requestConnect(selected) else toast(
                s(
                    "Belum ada profil VPN. Ketuk Akun, lalu Proxy/VPN, lalu Impor file .conf.",
                    "No VPN profile yet. Tap Accounts, then Proxy/VPN, then Import .conf file."
                )
            )
        }.apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(12), 0, dp(12), dp(6)) }
        }
        content.addView(retryButton)

        if (testMediaKind != null || testAutofill || testArtifact) {
            // Hanya emulator CI (debug): hasil halaman uji ditampilkan
            // native supaya bisa diasersi dari UI dump.
            testResultText = label("HASIL TES: menunggu…", 14f, bold = true).apply {
                setPadding(dp(16), dp(4), dp(16), dp(6))
            }
            content.addView(testResultText)
        }

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.INVISIBLE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)
            )
        }
        content.addView(progressBar)

        // Banner pratinjau macet: hanya muncul bila teks loading
        // pratinjau browser Muse terlihat >15 detik (watchdog di
        // bawah), tidak menutupi halaman normal/preview yang sehat.
        previewStuckBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(card, 14, hairline)
            setPadding(dp(14), dp(8), dp(10), dp(8))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(12), dp(6), dp(12), dp(6)) }
            addView(label(
                s(
                    "Pratinjau browser lama loading. Muat ulang " +
                        "pratinjaunya, atau cek VPN lalu coba lagi.",
                    "Browser preview is taking long to load. Reload " +
                        "the preview, or check the VPN and try again."
                ), 13f, color = inkSecondary
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            })
            addView(smallButton(s("Muat ulang preview", "Reload preview")) {
                reloadStuckPreview()
            })
        }
        content.addView(previewStuckBanner)
        startPreviewWatchdog()

        // Area WebView + overlay fail-closed (sebesar mungkin).
        webContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            setBackgroundColor(card)
        }
        blockedOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(canvas)
            setPadding(dp(28), dp(28), dp(28), dp(28))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        blockedTitle = label(s("Menyambung VPN…", "Connecting VPN…"), 22f, bold = true).apply {
            gravity = Gravity.CENTER
        }
        blockedMessage = label("", 15f, color = inkSecondary).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(18))
        }
        blockedOverlay.addView(blockedTitle)
        blockedOverlay.addView(blockedMessage)
        val overlayButtons = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        overlayButtons.addView(smallButton(s("Coba lagi", "Try again")) {
            val selected = profiles.firstOrNull { it.id == store.selectedProfileId }
            if (selected != null) requestConnect(selected)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })
        overlayButtons.addView(smallButton(s("Matikan VPN", "Turn VPN off")).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            setOnClickListener { onToggleOff() }
        })
        blockedOverlay.addView(overlayButtons)
        webContainer.addView(blockedOverlay)
        content.addView(webContainer)

        // ---- Dashboard Beranda (isi sidebar lama) ----
        val dashboardContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(24))
            background = dashboardBg()
        }
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        heading.addView(ImageView(this).apply {
            setImageResource(R.drawable.logo_deck_kucing)
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Logo Muse Switcher"
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        })
        val headingText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(10) }
        }
        val headingTitle = label(
            "Muse Switcher \u00b7 ${store.headingLabel?.takeIf { it.isNotBlank() } ?: cloneLabel} \u270e",
            19f, bold = true
        ).apply {
            isClickable = true; isFocusable = true
            contentDescription = s(
                "Judul dashboard, ketuk untuk ganti label",
                "Dashboard title, tap to change the label"
            )
            setOnClickListener {
                val input = EditText(this@MainActivity).apply {
                    setText(store.headingLabel?.takeIf { it.isNotBlank() } ?: cloneLabel)
                    setSelection(text.length)
                    hint = s("Label bebas, mis. 1 / YT / Affiliate", "Free label, e.g. 1 / YT / Affiliate")
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(s("Ganti label heading", "Change heading label"))
                    .setView(input)
                    .setPositiveButton(s("Simpan", "Save")) { _, _ ->
                        val v = input.text.toString().trim()
                        store.headingLabel = v.ifBlank { null }
                        text = "Muse Switcher \u00b7 ${v.ifBlank { cloneLabel }} \u270e"
                    }
                    .setNegativeButton(s("Batal", "Cancel"), null)
                    .show()
            }
        }
        headingText.addView(headingTitle)
        dashboardSubtitle = label("", 13f, color = inkSecondary)
        headingText.addView(dashboardSubtitle)
        heading.addView(headingText)
        // Ikon sync di kanan judul: sinkron kuota Weekly/Bonus +
        // foto avatar semua akun sekali ketuk, tetap di dashboard.
        val syncBtn = smallButton("") { startSyncAll() }.apply {
            withDeckIcon(DeckIcon.REFRESH, ink, 22)
            contentDescription = s(
                "Sinkronkan kuota dan foto avatar semua akun",
                "Sync quota and avatar photo for all accounts"
            )
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
                .apply { marginStart = dp(10) }
            setPadding(0, 0, 0, 0)
        }
        syncButton = syncBtn
        heading.addView(syncBtn)
        updateSyncButton()
        dashboardContent.addView(heading)

        accountSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        multiProfileNote = label(
            "WebView di HP ini tidak mendukung profil terpisah, jadi hanya satu akun yang bisa dipakai dengan aman di sini.",
            13f, color = warning
        ).apply {
            setPadding(0, dp(8), 0, dp(6))
            visibility = if (multiProfileSupported) View.GONE else View.VISIBLE
        }
        accountSection.addView(multiProfileNote)
        accountArea = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        accountSection.addView(accountArea)
        dashboardContent.addView(accountSection)

        // VPN/WireGuard asli Muse Deck, dibuka dari menu Proxy/VPN.
        vpnSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        vpnSection.addView(dashboardSectionTitle("Proxy/VPN \u00b7 WireGuard"))
        statusText = label("VPN mati", 16f, bold = true).apply {
            isSingleLine = false; maxLines = 3; ellipsize = null
        }
        vpnSection.addView(statusText)
        ipText = label("IP: \u2014", 12f, color = inkSecondary).apply {
            typeface = Typeface.MONOSPACE
            isSingleLine = false; maxLines = 3; ellipsize = null
            setPadding(0, dp(2), 0, dp(6))
        }
        vpnSection.addView(ipText)
        vpnSwitch = SwitchCompat(this).apply {
            setText(R.string.vpn_label)
            textSize = 16f
            setTextColor(ink)
            setTypeface(typeface, Typeface.BOLD)
            minHeight = dp(52)
            setPadding(dp(12), 0, dp(12), 0)
            contentDescription = "Saklar VPN WireGuard"
            setOnCheckedChangeListener { _, checked ->
                if (checked == vpnState.vpnDesired) return@setOnCheckedChangeListener
                if (checked) onToggleOn() else onToggleOff()
            }
        }
        vpnSection.addView(vpnSwitch)
        vpnSection.addView(dashboardRow("Impor file .conf") {
            importLauncher.launch(arrayOf("*/*"))
        })
        manageProfilesButton = dashboardRow("") { manageProfilesDialog() }
        vpnSection.addView(manageProfilesButton)
        vpnSection.addView(label(
            "Android hanya mengizinkan satu VPN aktif; VPN ini menggantikan VPN aplikasi lain selama menyala, dan hanya trafik aplikasi ini yang masuk tunnel.",
            12f, color = inkSecondary
        ).apply { setPadding(dp(4), dp(10), dp(4), 0) })

        settingsSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        settingsSection.addView(dashboardSectionTitle("Pengaturan"))
        val settingsRows: List<Pair<String, () -> Unit>> = listOf(
            "Privasi" to { privacyDialog() },
            "Tes kebocoran" to { leakTestDialog() },
            "Pembaruan" to { updatesDialog() },
            "Diagnostik" to { diagnosticsDialog() },
            "Unduhan" to { downloadsDialog() },
            "Notifikasi" to { notificationsDialog() },
            "Bank API Key" to { apiKeyBankDialog() },
            "Proxy manual" to { manualProxyDialog() },
            "Sync Project" to { syncProjectDialog() },
            "Muse Talk · Supabase" to { supabaseSettingsDialog() }
        )
        for ((text, action) in settingsRows) {
            settingsSection.addView(dashboardRow(text) { action() })
        }

        // Bawah dashboard: switch Dark|Light, lalu grid menu kecil
        // Proxy/VPN | Pengaturan | Repo sejajar.
        val themeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = glassBg(22)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(12) }
        }
        fun themeBtn(text: String, dark: Boolean) = smallButton(text) {
            AppCompatDelegate.setDefaultNightMode(
                if (dark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO)
        }.apply {
            val active = night == dark
            setTextColor(if (active) onAccent else inkSecondary)
            background = if (active) glassAccentBg(18) else glassBg(18)
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
        }
        themeRow.addView(themeBtn("Dark", true).apply {
            withDeckIcon(DeckIcon.MOON, if (night) onAccent else inkSecondary, 17) })
        themeRow.addView(themeBtn("Light", false).apply {
            withDeckIcon(DeckIcon.SUN, if (!night) onAccent else inkSecondary, 17) })
        val menuGrid = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(5) }
        }
        fun menuCell(
            text: String, icon: DeckIcon, last: Boolean = false,
            action: () -> Unit
        ) = smallButton(text, action).apply {
                withDeckIcon(icon, ink, 18)
                textSize = 13f
                setTextColor(ink)
                background = glassBg(20)
                elevation = dp(2).toFloat()
                minHeight = dp(52)
                setPadding(dp(4), dp(6), dp(4), dp(6))
                layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
                    .apply { if (!last) marginEnd = dp(6) }
            }
        menuGrid.addView(menuCell("Proxy/VPN", DeckIcon.SHIELD) {
            switchDashTab(3); updateManageProfilesLabel()
        })
        menuGrid.addView(menuCell("Pengaturan", DeckIcon.SETTINGS) {
            switchDashTab(3)
        })
        menuGrid.addView(menuCell("Repo/Skill", DeckIcon.CODE, last = true) { repoDialog() })
        val menuGrid2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(5) }
        }
        menuGrid2.addView(menuCell("Sync Project", DeckIcon.REFRESH) { syncProjectDialog() })
        menuGrid2.addView(menuCell("Laporan", DeckIcon.REPORT, last = true) {
            reportChannelDialog()
        })

        // ---- Rakit 4 tab MUSENATIX: Akun | Monitor | Sesi |
        // Pengaturan. Semua fungsi lama dipetakan, tidak ada
        // yang hilang: Akun=ringkasan+broadcast/talk+grid akun+
        // menu cepat, Monitor=ringkasan sesi+aktivitas+auto
        // approve+notifikasi+log unduhan+detail akun,
        // Sesi=tab RAM+cookie, Pengaturan=tema+VPN+semua dialog.
        (heading.parent as? ViewGroup)?.removeView(heading)
        (accountSection.parent as? ViewGroup)?.removeView(accountSection)
        val akunTab = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        akunTab.addView(heading)
        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        summaryContainer = summary
        akunTab.addView(summary)
        val broadcastRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(14) }
        }
        broadcastRow.addView(smallButton(
            s("Broadcast", "Broadcast")) {
            broadcastDialog()
        }.apply {
            textSize = 15f; minHeight = dp(56)
            setTypeface(typeface, Typeface.BOLD)
            withDeckIcon(DeckIcon.PLAY, ink, 16)
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f)
                .apply { marginEnd = dp(10) }
        })
        broadcastRow.addView(smallButton(
            "Muse Talk") {
            museTalkDialog()
        }.apply {
            textSize = 15f; minHeight = dp(56)
            setTypeface(typeface, Typeface.BOLD)
            withDeckIcon(DeckIcon.LOCK, ink, 16)
            layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f)
        })
        akunTab.addView(broadcastRow)
        akunTab.addView(label(
            s("Akun Muse", "Muse accounts"), 20f, bold = true
        ).apply { setPadding(dp(2), dp(22), dp(2), dp(2)) })
        akunTab.addView(accountSection)
        akunTab.addView(label(
            s("Menu Cepat", "Quick menu"), 17f, bold = true
        ).apply { setPadding(dp(2), dp(20), dp(2), dp(4)) })
        akunTab.addView(menuGrid)
        akunTab.addView(menuGrid2)

        val monitorTab = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        monitorSection = monitorTab
        val sesiTab = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        sesiSection = sesiTab

        val pengaturanTab = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        pengaturanTab.addView(label(
            s("Pengaturan", "Settings"), 24f, bold = true
        ).apply { setPadding(dp(2), dp(6), dp(2), dp(4)) })
        pengaturanTab.addView(themeRow)
        vpnSection.visibility = View.VISIBLE
        pengaturanTab.addView(vpnSection)
        settingsSection.visibility = View.VISIBLE
        pengaturanTab.addView(settingsSection)
        pengaturanTab.addView(dashboardRow("Repo/Skill") { repoDialog() })
        pengaturanTab.addView(dashboardRow(
            s("Channel Laporan", "Report channel")) {
            reportChannelDialog()
        })
        pengaturanTab.addView(dashboardRow("Broadcast") {
            broadcastDialog()
        })

        dashTabSections.clear()
        dashTabSections.addAll(
            listOf(akunTab, monitorTab, sesiTab, pengaturanTab))
        for (section in dashTabSections) {
            dashboardContent.addView(section)
        }

        dashboardScroll = ScrollView(this).apply {
            background = dashboardBg()
            isFillViewport = true
            addView(dashboardContent)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        // SATU navigation bar floating untuk semuanya: pill
        // membulat penuh melayang di atas konten (margin
        // kiri-kanan-bawah, bayangan halus, tidak nempel tepi),
        // memuat SEMUA tombol Akun|Monitor|Sesi|Pengaturan|
        // Ganti akun|Muat ulang. Akun dan dashboard permukaan
        // yang sama: cukup satu tombol Akun, tanpa Beranda
        // duplikat. Tidak ada bar kedua — bar lama dan pill
        // tab dashboard dilebur ke sini.
        val unifiedNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(
                if (night) Color.parseColor("#1b1b1d")
                else Color.parseColor("#fffdf8"), 36, hairline)
            elevation = dp(10).toFloat()
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        dashTabButtons.clear()
        val navIcons = mapOf(
            "akun" to DeckIcon.ACCOUNT,
            "monitor" to DeckIcon.MONITOR,
            "sesi" to DeckIcon.SESSION,
            "pengaturan" to DeckIcon.SETTINGS,
            "ganti" to DeckIcon.SWAP,
            "muat" to DeckIcon.REFRESH
        )
        for ((navIndex, item) in UnifiedNav.items.withIndex()) {
            val label = s(item.labelId, item.labelEn)
            val btn = smallButton(label) {
                when (item.id) {
                    "ganti" -> showAccountSwitcherPopup()
                    "muat" -> {
                        closeDashboard()
                        if (!vpnState.blocked) activeWebView()?.reload()
                    }
                    else -> {
                        // Akun = dashboard itu sendiri: ketuk di
                        // halaman akun membuka tab Akun, ketuk lagi
                        // saat tab Akun tampil kembali ke halaman
                        // akun. Tab lain membuka dashboard tab itu.
                        if (dashboardOpen && item.tabIndex == 0 &&
                            dashTab == 0
                        ) {
                            closeDashboard()
                        } else {
                            if (!dashboardOpen) openDashboard()
                            switchDashTab(item.tabIndex)
                        }
                    }
                }
            }.apply {
                textSize = 8.5f
                maxLines = 2
                gravity = Gravity.CENTER
                includeFontPadding = false
                setLineSpacing(0f, 0.95f)
                background = roundedBg(Color.TRANSPARENT, 28)
                elevation = 0f
                setTextColor(inkSecondary)
                withDeckIcon(
                    navIcons.getValue(item.id), inkSecondary, 20, top = true)
                compoundDrawablePadding = dp(3)
                minHeight = dp(58)
                setPadding(dp(1), dp(5), dp(1), dp(5))
                contentDescription = when (item.id) {
                    "ganti" -> s("Ganti akun, pindah akun", "Switch account")
                    "muat" -> s("Muat ulang halaman", "Reload the page")
                    "akun" -> s(
                        "Akun, dashboard akun",
                        "Accounts, account dashboard")
                    else -> label
                }
                layoutParams = LinearLayout.LayoutParams(
                    0, dp(58), item.weight)
                    .apply {
                        if (navIndex < UnifiedNav.items.lastIndex) {
                            marginEnd = dp(2)
                        }
                    }
            }
            attachNavSwipe(btn)
            if (item.tabIndex >= 0) dashTabButtons.add(btn)
            if (item.id == "ganti") bottomSwitcherButton = btn
            if (item.id == "akun") homeButton = btn
            unifiedNav.addView(btn)
        }
        dashboardRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(canvas)
            visibility = View.GONE
            addView(dashboardScroll)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        // Dashboard menggantikan area WebView, WebView tidak
        // dibuat ulang jadi sesi/halaman tetap hidup. Bar
        // navigasi tunggal floating ditambah ke frame luar.
        content.addView(dashboardRoot)

        // Frame luar supaya kartu tour bisa melayang di atas dashboard juga.
        val frame = FrameLayout(this).apply {
            setBackgroundColor(canvas)
            addView(
                content,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            addView(
                unifiedNav,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                ).apply { setMargins(dp(10), 0, dp(10), dp(12)) }
            )
            // Gagang kecil untuk memunculkan lagi bar yang
            // disembunyikan (geser bar ke bawah untuk hide).
            val navHandle = smallButton("") { setNavHidden(false) }.apply {
                withDeckIcon(DeckIcon.CHEVRON_UP, inkSecondary, 18)
                background = roundedBg(
                    if (night) Color.parseColor("#1b1b1d")
                    else Color.parseColor("#fffdf8"), 20, hairline)
                elevation = dp(8).toFloat()
                minHeight = dp(28)
                setPadding(dp(18), dp(2), dp(18), dp(2))
                visibility = View.GONE
                contentDescription = s(
                    "Tampilkan navigasi", "Show navigation")
            }
            navHandleView = navHandle
            addView(
                navHandle,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                ).apply { setMargins(0, 0, 0, dp(8)) }
            )
        }
        unifiedNavView = unifiedNav
        rootFrame = frame
        ViewCompat.setOnApplyWindowInsetsListener(frame) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(frame)
        updateActiveAccountLabel()
    }

    private fun dashboardSectionTitle(text: String): TextView =
        label(text, 14f, bold = true, color = inkSecondary).apply {
            setPadding(dp(4), dp(18), dp(4), dp(6))
            isSingleLine = false
            ellipsize = null
        }

    /** Baris menu dashboard: teks UTUH (wrap), target ≥52dp. */
    private fun dashboardRow(text: String, action: () -> Unit): Button =
        smallButton(text, action).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            textSize = 16f
            minHeight = dp(52)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }

    /**
     * Kartu Auto approve di paling atas Pengaturan (paritas Muse
     * Switcher Indo). Dulu logika bridge-nya ada tapi tidak ada UI
     * yang menyetel flag-nya, jadi fitur tidak bisa dinyalakan.
     * Bawaan MATI; sub-toggle hanya tampil saat utama nyala,
     * persis Indo.
     */
    private fun autoApproveCard(): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glassBg(22)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        card.addView(label(
            s(
                "Auto approve \u00b7 Persetujuan otomatis izin alat",
                "Auto approve \u00b7 Automatic tool permission approval"
            ),
            16f, bold = true
        ).apply { isSingleLine = false; ellipsize = null })
        card.addView(label(
            s(
                "Mengurangi ketuk \u201cIzinkan\u201d manual, tetap melindungi " +
                    "batas akun seperti keluar dan pembayaran",
                "Fewer manual \u201cAllow\u201d taps, while account limits " +
                    "like sign-out and payment stay protected"
            ),
            12f, color = inkSecondary
        ).apply {
            isSingleLine = false; ellipsize = null
            setPadding(0, dp(2), 0, dp(4))
        })
        val status = label("", 12f, color = inkSecondary).apply {
            isSingleLine = false; ellipsize = null
            setPadding(0, dp(4), 0, 0)
        }
        autoApproveStatusText = status
        val sub = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        autoApproveSubSection = sub
        fun refreshAutoApproveUi() {
            val current = store.autoApprove
            sub.visibility = if (current.enabled) View.VISIBLE else View.GONE
            status.text = if (current.enabled) {
                s(
                    "Status: auto-approve NYALA untuk akun yang dibuka. " +
                        "Kartu izin alat di halaman Muse diklik otomatis; " +
                        "izin akun/pembayaran tidak pernah diloloskan.",
                    "Status: auto-approve ON for the open account. Tool " +
                        "permission cards on the Muse page are clicked " +
                        "automatically; account/payment approvals never are."
                )
            } else {
                s(
                    "Status: auto-approve MATI. Nyalakan toggle di atas " +
                        "biar kartu izin alat diklik otomatis.",
                    "Status: auto-approve OFF. Turn the toggle above on " +
                        "to click tool permission cards automatically."
                )
            }
        }
        fun toggleRow(
            title: String,
            subtitle: String,
            checked: Boolean,
            onChange: (Boolean) -> Unit
        ): LinearLayout {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val sw = SwitchCompat(this).apply {
                text = title
                textSize = 15f
                setTextColor(ink)
                minHeight = dp(48)
                isSingleLine = false
                // isChecked sebelum listener: rebuild UI (ganti tema)
                // tidak boleh memicu toast/push palsu.
                isChecked = checked
                setOnCheckedChangeListener { _, value -> onChange(value) }
            }
            row.addView(sw)
            row.addView(label(subtitle, 12f, color = inkSecondary).apply {
                isSingleLine = false; ellipsize = null
                setPadding(dp(4), 0, 0, 0)
            })
            return row
        }
        val initial = store.autoApprove
        card.addView(toggleRow(
            s(
                "Setujui otomatis kartu izin alat Muse",
                "Automatically approve Muse tool permission cards"
            ),
            s(
                "Loloskan otomatis saat kartu permintaan izin terdeteksi",
                "Approve automatically when a permission card is detected"
            ),
            initial.enabled
        ) { value ->
            store.autoApprove = store.autoApprove.copy(enabled = value)
            pushAutoApproveFlagsToAll()
            refreshAutoApproveUi()
            toast(
                if (value) s("Auto approve NYALA", "Auto approve ON")
                else s("Auto approve MATI", "Auto approve OFF")
            )
        })
        card.addView(status)
        sub.addView(toggleRow(
            s(
                "Utamakan klik \u201cSelalu izinkan\u201d",
                "Prefer clicking \u201cAlways allow\u201d"
            ),
            s(
                "Kalau mati, utamakan klik \u201cIzinkan sekali\u201d",
                "When off, prefer clicking \u201cAllow once\u201d"
            ),
            initial.preferAlways
        ) { value ->
            store.autoApprove = store.autoApprove.copy(preferAlways = value)
            pushAutoApproveFlagsToAll()
            toast(
                if (value) {
                    s(
                        "Auto approve: utamakan Selalu izinkan",
                        "Auto approve: prefer Always allow"
                    )
                } else {
                    s(
                        "Auto approve: utamakan Izinkan sekali",
                        "Auto approve: prefer Allow once"
                    )
                }
            )
        })
        sub.addView(toggleRow(
            s(
                "Loloskan semua izin alat dan jaringan",
                "Approve all tool and network permissions"
            ),
            s(
                "Mencakup izin jaringan seperti \u201cIzinkan Muse " +
                    "membuka koneksi langsung\u201d",
                "Includes network permissions like \u201cAllow Muse to " +
                    "open a direct connection\u201d"
            ),
            initial.allTools
        ) { value ->
            store.autoApprove = store.autoApprove.copy(allTools = value)
            pushAutoApproveFlagsToAll()
            toast(
                if (value) {
                    s(
                        "Auto approve: semua izin alat dan jaringan",
                        "Auto approve: all tool and network permissions"
                    )
                } else {
                    s(
                        "Auto approve: izin jaringan tidak diloloskan",
                        "Auto approve: network permissions not approved"
                    )
                }
            )
        })
        card.addView(sub)
        // Per kategori + per slot (paritas Pro): kosong = semua.
        card.addView(label(
            s(
                "Batasi per kategori / slot (kosong = semua). " +
                    "Pembayaran, hapus data, password, dan OTP " +
                    "TIDAK PERNAH auto-approve.",
                "Limit by category / slot (empty = all). Payment, " +
                    "data deletion, password, and OTP are NEVER " +
                    "auto-approved."),
            12f, color = inkSecondary
        ).apply { setPadding(0, dp(12), 0, dp(4)) })
        for (cat in allCategories()) {
            val cb = android.widget.CheckBox(this).apply {
                text = s("Kategori $cat", "Category $cat")
                setTextColor(ink)
                isChecked = store.autoApprove.categories
                    .any { it.equals(cat, true) }
                setOnCheckedChangeListener { _, checked ->
                    val cur = store.autoApprove
                    store.autoApprove = cur.copy(
                        categories = if (checked) {
                            cur.categories + cat
                        } else {
                            cur.categories.filterNot {
                                it.equals(cat, true)
                            }.toSet()
                        })
                    pushAutoApproveFlagsToAll()
                }
            }
            card.addView(cb)
        }
        for (account in accounts) {
            val cb = android.widget.CheckBox(this).apply {
                text = s(
                    "Slot ${account.name}", "Slot ${account.name}")
                setTextColor(ink)
                isChecked = account.id in store.autoApprove.slots
                setOnCheckedChangeListener { _, checked ->
                    val cur = store.autoApprove
                    store.autoApprove = cur.copy(
                        slots = if (checked) {
                            cur.slots + account.id
                        } else {
                            cur.slots - account.id
                        })
                    pushAutoApproveFlagsToAll()
                }
            }
            card.addView(cb)
        }
        refreshAutoApproveUi()
        return card
    }

    /** Push flag auto-approve ke satu WebView (paritas Indo). */
    private fun pushAutoApproveFlags(web: WebView) {
        try {
            val settings = store.autoApprove
            val accountId = webViews.entries
                .firstOrNull { it.value === web }?.key
                ?: activeAccountId
            val account = accounts.firstOrNull { it.id == accountId }
            val allowed = account != null &&
                autoApproveAllowedFor(
                    settings, account.category, account.id)
            web.evaluateJavascript(
                autoApproveFlagsJs(
                    settings.copy(enabled = allowed)), null)
        } catch (e: Exception) { }
    }

    /**
     * Push ke semua WebView hidup: akun aktif + akun lain yang
     * sudah dibuat + refresh latar + popup. Akun yang belum dibuka
     * dapat flag saat bridge di-inject di onPageFinished.
     */
    private fun pushAutoApproveFlagsToAll() {
        val targets = LinkedHashSet<WebView>()
        targets.addAll(webViews.values)
        bgRefreshWebView?.let { targets.add(it) }
        popupWebView?.let { targets.add(it) }
        for (web in targets) pushAutoApproveFlags(web)
    }

    /**
     * Repo/Skill per akun, terpisah skill vs repo, tidak digabung.
     * Akun OFF tidak dibaca/dibangunkan. Belum terbaca tampil
     * jujur + status diagnostik terakhir dari bridge (dulu status
     * ini dibuang Kotlin, jadi dialog selalu bilang belum kebaca
     * tanpa alasan — salah satu akar fitur ini terasa tidak ada).
     */
    private fun repoDialog() {
        fun daftar(arr: org.json.JSONArray?): String =
            if (arr != null && arr.length() > 0)
                (0 until arr.length()).joinToString(", ") {
                    arr.optString(it)
                }
            else s("belum kebaca", "not read yet")
        val sb = StringBuilder()
        for (a in accounts) {
            sb.append(if (a.sleeping) "\ud83d\udd34 " else "\ud83d\udfe2 ")
                .append(a.name).append("\n")
            if (a.sleeping) {
                sb.appendLine(s(
                    "  OFF — tidak dibaca, tidak dibangunkan.",
                    "  OFF — not read, not woken."))
                sb.appendLine()
                continue
            }
            val u = usageByAccount[a.id]
            val skills = u?.optJSONArray("installedSkills")
            val repos = u?.optJSONArray("installedRepos")
            val lama = u?.optJSONArray("installedNames")
            sb.appendLine("  Skill: " + daftar(skills))
            sb.appendLine("  Repo: " + daftar(repos))
            if ((skills == null || skills.length() == 0) &&
                (repos == null || repos.length() == 0) &&
                lama != null && lama.length() > 0) {
                sb.appendLine(s(
                    "  Data lama gabungan: ", "  Old combined data: ") +
                    daftar(lama))
            }
            val status = u?.optString("installedStatus").orEmpty()
            if (status.isNotBlank()) {
                sb.appendLine("  Status baca: $status")
            }
            sb.appendLine()
        }
        AlertDialog.Builder(this)
            .setTitle(s("Repo/Skill per akun", "Repo/Skill per account"))
            .setMessage(if (accounts.isEmpty()) "Belum ada akun."
                else sb.toString().trim())
            .setPositiveButton(s("Tutup", "Close"), null).show()
    }

    /** Format angka kuota gaya Indonesia: 4700 -> "4.700". */
    private fun formatQuotaNumber(v: Double): String {
        val bulat = v == Math.floor(v)
        val mentah = if (bulat) v.toLong().toString()
            else String.format(java.util.Locale.US, "%.2f", v)
                .trimEnd('0').trimEnd('.')
        val bagian = mentah.split(".")
        val ribuan = bagian[0].reversed().chunked(3)
            .joinToString(".").reversed()
        return if (bagian.size > 1) ribuan + "," + bagian[1] else ribuan
    }

    /** Angka kuota ringkas: 29000000 -> "29 jt", 30900000 -> "30,9 jt". */
    private fun formatQuotaCompact(v: Double): String {
        fun ringkas(x: Double, satuan: String): String {
            val teks = String.format(java.util.Locale.US, "%.1f", x)
                .removeSuffix(".0").replace(".", ",")
            return teks + satuan
        }
        return when {
            v >= 1_000_000 -> ringkas(v / 1_000_000, " jt")
            v >= 1_000 -> ringkas(v / 1_000, " rb")
            else -> formatQuotaNumber(v)
        }
    }

    /**
     * Teks kanan bar Bonus: persen sisa + jumlah absolut
     * sisa/total HANYA bila absolut itu dari pecahan label
     * tampilan halaman (bonusAbsolut="label"). Angka mentah
     * topupBalance/topupTotal bukan token tampilan (screenshot
     * HP 2026-12-23: 1.165.478.514/1.240.000.000 padahal akun
     * aslinya sisa 29 jt token) dan skalanya tidak terbukti di
     * kode, jadi tidak pernah ditampilkan; total tidak terbaca
     * dari label = label jujur. Cache lama tanpa penanda label
     * ikut tersembunyi. Akun tanpa bonus (bonusState kosong)
     * dibedakan dari belum kebaca.
     */
    private fun bonusBarText(u: JSONObject?, remaining: Int?): String {
        if (u?.optString("bonusState") == "kosong") {
            return s("tidak ada bonus", "no bonus")
        }
        if (remaining == null) return s("belum kebaca", "not read yet")
        val dariLabel = u?.optString("bonusAbsolut") == "label"
        val total = if (dariLabel && u != null && u.has("bonusTotal"))
            u.optDouble("bonusTotal", Double.NaN) else Double.NaN
        val sisa = if (dariLabel && u != null && u.has("bonusBalance"))
            u.optDouble("bonusBalance", Double.NaN) else Double.NaN
        return if (total.isFinite() && total > 0 && sisa.isFinite()) {
            val unit = u?.optString("bonusUnit").orEmpty()
            "Sisa $remaining% \u00b7 " + formatQuotaCompact(sisa) +
                "/" + formatQuotaCompact(total) +
                if (unit.isNotBlank()) " $unit" else " token"
        } else {
            s("Sisa $remaining% \u00b7 total belum kebaca",
                "$remaining% left \u00b7 total not read yet")
        }
    }

    /** Bar usage: teks sisa %, isi = terpakai (100-sisa), merah hanya sisa<=15. */
    private fun usageBar(
        title: String, remaining: Int?, rightText: String? = null
    ): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) }
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(label(title, 11f, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        head.addView(label(
            rightText ?: if (remaining == null) "belum kebaca"
                else "Sisa $remaining%",
            11f, bold = true,
            color = if (remaining != null && remaining <= 15) danger else inkSecondary))
        col.addView(head)
        val track = FrameLayout(this).apply {
            background = roundedBg(Color.argb(46, 120, 120, 128), 4)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply { topMargin = dp(2) }
        }
        if (remaining != null) {
            val used = (100 - remaining).coerceIn(0, 100)
            if (used > 0) track.addView(View(this).apply {
                background = roundedBg(if (remaining <= 15) danger else accent, 4)
                layoutParams = FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT)
            }.also { v ->
                track.post {
                    val w = (track.width * used / 100f).toInt().coerceAtLeast(dp(5))
                    v.layoutParams = FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT)
                }
            })
        }
        col.addView(track)
        return col
    }

    private fun updateManageProfilesLabel() {
        if (!::manageProfilesButton.isInitialized) return
        val selectedProfile =
            profiles.firstOrNull { it.id == store.selectedProfileId }
        manageProfilesButton.text = if (selectedProfile != null) {
            s(
                "Kelola profil VPN (terpilih: ${selectedProfile.name})",
                "Manage VPN profiles (selected: ${selectedProfile.name})"
            )
        } else {
            s(
                "Kelola profil VPN (belum ada profil)",
                "Manage VPN profiles (no profile yet)"
            )
        }
    }

    /** Muat cache avatar/usage semua akun dari disk (sekali saat start). */
    private fun loadProfileCaches() {
        for (account in accounts) {
            val cache = store.loadProfileCache(account.id) ?: continue
            // v1.0.8: avatar cache lama tidak dipercaya (bisa ikon
            // spreadsheet/adegan acak). Tampil huruf awal sampai
            // bridge ketat membaca avatar benar; paksa refresh
            // latar dengan mengosongkan cap waktu profil.
            val avatarDipercaya = cache.avatarTrusted && cache.avatar.isNotBlank()
            if (avatarDipercaya) avatarByAccount[account.id] = cache.avatar
            var usage: JSONObject? = null
            cache.usageJson?.let { raw ->
                try {
                    usage = JSONObject(raw)
                } catch (e: Exception) { }
            }
            // Migrasi Bonus sekali jalan: cache lama tanpa penanda
            // bonusV108 berisi persen TERPAKAI yang ditampilkan
            // sebagai sisa (kebalik). Balik sekali di sini, tandai,
            // tulis balik. Avatar/Weekly/sesi tidak disentuh.
            var migrasi = false
            usage?.let { u ->
                if (u.has("extraRemainingPercent") && u.optInt("bonusV108") != 1) {
                    val mentah = u.optInt("extraRemainingPercent").coerceIn(0, 100)
                    u.put("extraRemainingPercent", 100 - mentah)
                    u.put("bonusV108", 1)
                    migrasi = true
                }
            }
            if (usage != null) usageByAccount[account.id] = usage
            if (migrasi || !avatarDipercaya) {
                val avatarSimpan = if (avatarDipercaya) cache.avatar else null
                io.execute {
                    store.saveProfileCache(
                        account.id, avatarSimpan, usage,
                        avatarTrusted = avatarDipercaya
                    )
                }
            }
            if (cache.updatedAtMs > 0L && avatarDipercaya) {
                profileUpdatedAtMs[account.id] = cache.updatedAtMs
            }
        }
    }

    /** Tulis balik cache akun ini (merge di Store, tidak pernah reset). */
    private fun persistProfileCache(accountId: String) {
        profileUpdatedAtMs[accountId] = System.currentTimeMillis()
        val avatar = avatarByAccount[accountId]
        val usage = usageByAccount[accountId]
        // Avatar di memori hanya berasal dari cache terpercaya
        // atau laporan bridge ketat v1.0.8, jadi boleh ditandai
        // terpercaya saat ditulis balik.
        val trusted = !avatar.isNullOrBlank()
        io.execute {
            store.saveProfileCache(accountId, avatar, usage, avatarTrusted = trusted)
        }
    }

    /**
     * Refresh latar saat dashboard dibuka: akun yang sudah login tapi
     * WebView-nya belum pernah dibuat di proses ini (habis restart)
     * dimuat satu per satu di WebView tersembunyi supaya bridge bisa
     * melaporkan avatar/usage terbaru. Tidak mengganti akun aktif,
     * tidak menutup dashboard, tidak login/logout, cookie/sesi profil
     * yang sama dipakai apa adanya. Akun tidur dihormati (hemat RAM),
     * akun yang WebView-nya sudah hidup bridge-nya jalan sendiri.
     * Gagal/timeout = cache lama tetap tampil, tidak balik kosong.
     */
    private fun refreshProfilesInBackground() {
        if (testNoHome || vpnState.blocked) return
        if (bgRefreshAccountId != null || bgRefreshQueue.isNotEmpty()) return
        val now = System.currentTimeMillis()
        if (now - lastBgSweepMs < 5 * 60_000L) return
        val staleBefore = now - 10 * 60_000L
        val candidates = accounts.filter { account ->
            account.id != activeAccountId &&
                !account.sleeping &&
                account.sessionStatus == SessionStatus.MUSE_LOADED &&
                !webViews.containsKey(account.id) &&
                (profileUpdatedAtMs[account.id] ?: 0L) < staleBefore
        }
        if (candidates.isEmpty()) return
        lastBgSweepMs = now
        bgRefreshQueue.addAll(candidates.map { it.id })
        nextBackgroundRefresh()
    }

    private fun nextBackgroundRefresh() {
        if (bgRefreshAccountId != null) return
        if (vpnState.blocked) {
            bgRefreshQueue.clear()
            return
        }
        val id = bgRefreshQueue.removeFirstOrNull() ?: return
        val account = accounts.firstOrNull { it.id == id }
        if (account == null || account.sleeping || id == activeAccountId ||
            webViews.containsKey(id)
        ) {
            nextBackgroundRefresh()
            return
        }
        bgRefreshAccountId = id
        bgRefreshQuotaSeen = false
        val web = createWebView(id)
        web.visibility = View.INVISIBLE
        bgRefreshWebView = web
        if (::webContainer.isInitialized) {
            webContainer.addView(
                web, 0,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            blockedOverlay.bringToFront()
        }
        web.loadUrl(homeUrlFor(id))
        // Batas per akun: lewat ini lanjut akun berikutnya, cache
        // lama akun ini tetap tampil apa adanya.
        mainHandler.postDelayed({ finishBackgroundRefresh(id) }, 25_000L)
    }

    private fun finishBackgroundRefresh(id: String) {
        if (bgRefreshAccountId != id) return
        bgRefreshAccountId = null
        bgRefreshWebView?.let { web ->
            (web.parent as? ViewGroup)?.removeView(web)
            web.stopLoading()
            web.destroy()
        }
        bgRefreshWebView = null
        flushCookies()
        renderAccounts()
        nextBackgroundRefresh()
    }

    private fun updateSyncButton() {
        val btn = syncButton ?: return
        btn.text = ""
        btn.isEnabled = true
        btn.alpha = if (syncInProgress) 0.55f else 1f
        if (syncInProgress) {
            if (btn.animation == null) {
                btn.startAnimation(
                    android.view.animation.RotateAnimation(
                        0f, 360f,
                        android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f,
                        android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f
                    ).apply {
                        duration = 900L
                        repeatCount =
                            android.view.animation.Animation.INFINITE
                        interpolator =
                            android.view.animation.LinearInterpolator()
                    }
                )
            }
        } else {
            btn.clearAnimation()
            btn.rotation = 0f
        }
    }

    /**
     * Tombol sync dashboard: perbarui kuota Weekly/Bonus + foto
     * avatar SEMUA akun berurutan dari sesi login masing-masing.
     * Akun yang WebView-nya hidup dipaksa ambil ulang lewat bridge;
     * akun lain dimuat di WebView tersembunyi satu per satu (pola
     * refresh latar). Tidak pindah tampilan dari dashboard, tidak
     * login/logout, akun aktif tidak diganti. Akun gagal tidak
     * menghentikan akun lain dan cache lamanya tetap tampil.
     * Satu sinkron jalan: ketukan berikutnya tidak menumpuk.
     */
    private fun startSyncAll() {
        if (syncInProgress) {
            toast(s(
                "Sinkronisasi lagi jalan, tunggu selesai dulu.",
                "Sync is already running, wait for it to finish."
            ))
            return
        }
        if (vpnState.blocked) {
            toast(s(
                "VPN lagi memblokir trafik, sinkronisasi ditunda.",
                "VPN is blocking traffic, sync postponed."
            ))
            return
        }
        if (accounts.isEmpty()) return
        // Hentikan antrean refresh latar otomatis supaya tidak
        // berebut WebView tersembunyi dengan sinkron manual.
        bgRefreshQueue.clear()
        syncQueue.clear()
        // Akun OFF dikeluarkan dari sync (hemat RAM): WebView-nya
        // tidak dibuat hanya untuk mengambil kuota/avatar.
        val onAccounts = accounts.filter { !it.sleeping }
        if (onAccounts.isEmpty()) {
            toast(s(
                "Semua akun OFF, tidak ada yang disinkronkan.",
                "All accounts are OFF, nothing to sync."))
            return
        }
        syncQueue.addAll(onAccounts.map { it.id })
        syncSuccessCount = 0
        syncFailCount = 0
        syncInProgress = true
        updateSyncButton()
        toast(s(
            "Menyinkronkan kuota + avatar ${onAccounts.size} akun ON\u2026",
            "Syncing quota + avatar for ${onAccounts.size} ON accounts\u2026"
        ))
        nextSyncAccount()
    }

    private fun nextSyncAccount() {
        val id = syncQueue.removeFirstOrNull()
        if (id == null) {
            syncInProgress = false
            syncCurrentId = null
            updateSyncButton()
            renderAccounts()
            toast(s(
                "Sinkronisasi selesai: $syncSuccessCount berhasil, " +
                    "$syncFailCount gagal.",
                "Sync done: $syncSuccessCount succeeded, " +
                    "$syncFailCount failed."
            ))
            return
        }
        val account = accounts.firstOrNull { it.id == id }
        if (account == null || account.sleeping) {
            // Dimatikan di tengah sync: lewati, bukan kegagalan.
            nextSyncAccount()
            return
        }
        if (vpnState.blocked) {
            syncFailCount++
            nextSyncAccount()
            return
        }
        syncCurrentId = id
        syncQuotaSeen = false
        val existing = webViews[id]
        if (existing != null) {
            existing.evaluateJavascript(
                "window.__museSinkronPaksa && window.__museSinkronPaksa()",
                null
            )
            mainHandler.postDelayed({ finishSyncAccount(id) }, 20_000L)
        } else {
            val web = createWebView(id)
            web.visibility = View.INVISIBLE
            syncHiddenWebView = web
            if (::webContainer.isInitialized) {
                webContainer.addView(
                    web, 0,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                blockedOverlay.bringToFront()
            }
            web.loadUrl(homeUrlFor(id))
            mainHandler.postDelayed({ finishSyncAccount(id) }, 30_000L)
        }
    }

    private fun finishSyncAccount(id: String, count: Boolean = true) {
        if (syncCurrentId != id) return
        if (count) {
            if (syncQuotaSeen) syncSuccessCount++ else syncFailCount++
        }
        syncCurrentId = null
        syncHiddenWebView?.let { web ->
            (web.parent as? ViewGroup)?.removeView(web)
            web.stopLoading()
            web.destroy()
        }
        syncHiddenWebView = null
        flushCookies()
        renderAccounts()
        nextSyncAccount()
    }

    private fun openDashboard() {
        if (!::dashboardScroll.isInitialized) return
        // Selalu mulai dari atas (daftar akun dulu), bukan sisa
        // scroll tour/pengaturan sebelumnya.
        dashboardScroll.scrollTo(0, 0)
        updateManageProfilesLabel()
        renderAccounts()
        switchDashTab(dashTab, animate = false)
        dashboardOpen = true
        dashboardRoot.visibility = View.VISIBLE
        if (::webContainer.isInitialized) webContainer.visibility = View.GONE
        refreshUnifiedNav()
        refreshProfilesInBackground()
        maybeDailyReports()
    }

    private fun closeDashboard() {
        if (!dashboardOpen) return
        dashboardOpen = false
        if (::dashboardRoot.isInitialized) {
            dashboardRoot.visibility = View.GONE
        }
        if (::webContainer.isInitialized) webContainer.visibility = View.VISIBLE
        refreshUnifiedNav()
    }

    /**
     * Keadaan visual bar navigasi tunggal floating: tab aktif
     * pill putih hanya saat dashboard terbuka (Akun menyala
     * saat permukaan dashboard akun tampil), sisanya abu.
     */
    private fun refreshUnifiedNav() {
        val active = UnifiedNav.activeTabIndex(dashboardOpen, dashTab)
        for ((i, btn) in dashTabButtons.withIndex()) {
            val isActive = i == active
            btn.background = if (isActive) glassAccentBg(18)
                else roundedBg(Color.TRANSPARENT, 18)
            btn.setTextColor(if (isActive) onAccent else inkSecondary)
            (btn.compoundDrawables[1] as? DeckIconDrawable)?.tintColor =
                if (isActive) onAccent else inkSecondary
            btn.setTypeface(
                btn.typeface,
                if (isActive) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    /**
     * Geser tombol bar navigasi ke bawah untuk menyembunyikan
     * bar. Sentuhan biasa tetap jadi klik tombol.
     */
    // Klik tetap lewat performClick di ACTION_UP; listener ini
    // hanya menambah gestur geser-bawah untuk hide.
    @SuppressLint("ClickableViewAccessibility")
    private fun attachNavSwipe(btn: Button) {
        var downY = 0f
        var swiped = false
        btn.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY; swiped = false; false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!swiped && event.rawY - downY > dp(40)) {
                        swiped = true
                        setNavHidden(true)
                    }
                    swiped
                }
                MotionEvent.ACTION_UP -> {
                    if (!swiped) btn.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> swiped
                else -> false
            }
        }
    }

    /**
     * Sembunyikan/munculkan floating navigation bar dengan
     * animasi halus. Saat hide, padding bawah konten dilepas
     * supaya WebView/dashboard penuh dan tidak terhalang;
     * yang tersisa hanya gagang kecil di tepi bawah.
     */
    private fun setNavHidden(hidden: Boolean) {
        val nav = unifiedNavView ?: return
        if (hidden == navHidden) return
        navHidden = hidden
        val handle = navHandleView
        if (hidden) {
            nav.animate()
                .translationY(nav.height + dp(24).toFloat())
                .alpha(0f).setDuration(220)
                .withEndAction {
                    nav.visibility = View.GONE
                    handle?.apply {
                        alpha = 0f
                        visibility = View.VISIBLE
                        animate().alpha(1f).setDuration(160).start()
                    }
                }.start()
            mainContentView?.setPadding(0, 0, 0, dp(8))
        } else {
            handle?.visibility = View.GONE
            nav.visibility = View.VISIBLE
            nav.translationY = nav.height + dp(24).toFloat()
            nav.alpha = 0f
            nav.animate().translationY(0f).alpha(1f)
                .setDuration(220).start()
            mainContentView?.setPadding(0, 0, 0, dp(88))
        }
    }

    private fun updateActiveAccountLabel() {
        if (!::activeAccountLabel.isInitialized) return
        activeAccountLabel.text =
            accounts.firstOrNull { it.id == activeAccountId }?.name ?: "Muse Switcher"
    }

    // ---------------- Akun & WebView ----------------

    private fun activeWebView(): WebView? = activeAccountId?.let { webViews[it] }

    /** URL awal slot Multi AI akun ini (preset/URL sendiri). */
    private fun homeUrlFor(accountId: String?): String {
        val account = accounts.firstOrNull { it.id == accountId }
            ?: return HOME_URL
        return AiProviders.targetUrl(account.provider, account.targetUrl)
    }

    /**
     * Daftar akun di dashboard: avatar, nama + status jujur,
     * bar Weekly/Bonus, pin/edit/hapus, lalu tombol
     * + Tambah akun + Impor. Dashboard sendiri yang scroll.
     */

    /** Pindah tab dashboard dengan transisi halus. */
    private fun switchDashTab(index: Int, animate: Boolean = true) {
        dashTab = index.coerceIn(0, 3)
        for ((i, section) in dashTabSections.withIndex()) {
            section.visibility =
                if (i == dashTab) View.VISIBLE else View.GONE
        }
        refreshUnifiedNav()
        when (dashTab) {
            0 -> renderSummary()
            1 -> renderMonitor()
            2 -> renderSesi()
        }
        if (::dashboardScroll.isInitialized) {
            dashboardScroll.scrollTo(0, 0)
        }
        if (animate) {
            dashTabSections.getOrNull(dashTab)?.apply {
                alpha = 0f
                translationY = dp(14).toFloat()
                animate().alpha(1f).translationY(0f)
                    .setDuration(220).start()
            }
        }
    }

    /** Kartu Ringkasan Akun MUSENATIX + total Weekly/Bonus desain 4. */
    private fun renderSummary() {
        val container = summaryContainer ?: return
        container.removeAllViews()
        val on = accounts.count { !it.sleeping }
        val weeklyValues = accounts.mapNotNull {
            usageByAccount[it.id]?.optInt("remainingPercent", -1)
                ?.takeIf { v -> v >= 0 }
        }
        val avgWeekly = if (weeklyValues.isEmpty()) null
            else weeklyValues.average().toInt()
        val cardView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                if (night) intArrayOf(
                    Color.parseColor("#2c2c2f"),
                    Color.parseColor("#171719"))
                else intArrayOf(
                    Color.parseColor("#fffdf8"),
                    Color.parseColor("#f3ecdf"))
            ).apply {
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), hairline)
            }
            elevation = dp(4).toFloat()
            setPadding(dp(20), dp(20), dp(20), dp(20))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(16) }
        }
        val ring = label(
            "$on/${accounts.size}\n" + s("akun", "accounts"),
            17f, bold = true
        ).apply {
            gravity = Gravity.CENTER
            background = DeckRingDrawable(
                if (accounts.isEmpty()) 0f
                else on.toFloat() / accounts.size,
                accent,
                if (night) Color.parseColor("#333338") else hairline,
                dp(8).toFloat())
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(96))
        }
        cardView.addView(label(
            s("RINGKASAN AKUN", "ACCOUNT SUMMARY"), 11f, bold = true,
            color = inkSecondary).apply {
            letterSpacing = 0.14f
            setPadding(dp(2), 0, 0, dp(14))
        })
        val summaryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        summaryRow.addView(ring)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(20) }
        }
        texts.addView(label("Muse", 26f, bold = true).apply {
            setPadding(0, dp(4), 0, dp(2))
        })
        texts.addView(label(
            s("$on akun siap dipakai", "$on accounts ready"),
            15f, bold = true))
        texts.addView(label(
            s(
                "Sesi tiap akun terpisah dan tersimpan di slotnya sendiri.",
                "Each account session is separate in its own slot."),
            13f, color = inkSecondary
        ).apply { setPadding(0, dp(4), 0, 0) })
        texts.addView(label(
            if (avgWeekly == null) s(
                "Weekly: belum kebaca", "Weekly: not read yet")
            else s(
                "Weekly rata-rata sisa $avgWeekly%",
                "Weekly average $avgWeekly% left"),
            13f, bold = true
        ).apply { setPadding(0, dp(10), 0, 0) })
        summaryRow.addView(texts)
        cardView.addView(summaryRow)
        container.addView(cardView)
    }

    private fun monitorCard(title: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glassBg(26)
            elevation = dp(3).toFloat()
            setPadding(dp(18), dp(16), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(14) }
            addView(label(title, 17f, bold = true).apply {
                setPadding(0, 0, 0, dp(8))
            })
        }

    /** Tab Monitor MUSENATIX. */
    private fun renderMonitor() {
        val container = monitorSection ?: return
        container.removeAllViews()
        container.addView(label("MONITOR", 24f, bold = true).apply {
            setPadding(dp(2), dp(6), dp(2), dp(2))
        })
        container.addView(label(
            s("AKUN TERTAUT DI PERANGKAT INI",
                "ACCOUNTS LINKED ON THIS DEVICE"),
            11f, bold = true, color = inkSecondary
        ).apply { setPadding(dp(2), 0, dp(2), dp(6)) })
        val on = accounts.count { !it.sleeping }
        val ringkasan = monitorCard(s("Ringkasan Sesi", "Session summary"))
        ringkasan.addView(label(
            s(
                "Profil: ${accounts.size} akun · Login ON: $on/" +
                    "${accounts.size} · Tab hangat: ${webViews.size} · " +
                    "Pernah dibuka: " +
                    "${accounts.count { it.lastActiveMs > 0 }} akun",
                "Profiles: ${accounts.size} · ON: $on/" +
                    "${accounts.size} · Warm tabs: ${webViews.size} · " +
                    "Opened before: " +
                    "${accounts.count { it.lastActiveMs > 0 }}"),
            14f, color = inkSecondary))
        // Aktivitas 7 hari dari terakhir aktif tiap akun.
        ringkasan.addView(label(
            s("Aktivitas Sesi 7 Hari", "7-day session activity"),
            15f, bold = true
        ).apply { setPadding(0, dp(16), 0, dp(8)) })
        val chart = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        val dayMs = 24L * 60 * 60 * 1000
        val todayStart = System.currentTimeMillis() -
            (System.currentTimeMillis() % dayMs)
        val dayNames = listOf("Min", "Sen", "Sel", "Rab", "Kam", "Jum", "Sab")
        for (back in 6 downTo 0) {
            val start = todayStart - back * dayMs
            val count = accounts.count {
                it.lastActiveMs in start until start + dayMs
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(label(count.toString(), 11f, bold = true).apply {
                gravity = Gravity.CENTER
            })
            col.addView(View(this).apply {
                background = roundedBg(accent, 6)
                layoutParams = LinearLayout.LayoutParams(
                    dp(22), dp(8 + count * 18)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(4); bottomMargin = dp(6)
                }
            })
            val cal = java.util.Calendar.getInstance()
            cal.timeInMillis = start
            col.addView(label(
                dayNames[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1],
                11f, color = inkSecondary
            ).apply { gravity = Gravity.CENTER })
            chart.addView(col)
        }
        ringkasan.addView(chart)
        container.addView(ringkasan)
        container.addView(autoApproveCard())
        val notifCard = monitorCard(
            s("Notifikasi pesan akun", "Account message notifications"))
        val notifSwitch = SwitchCompat(this).apply {
            text = s(
                "Suara bawaan HP saat ada pesan baru di akun ON",
                "Default phone sound for new messages on ON accounts")
            textSize = 14f
            setTextColor(ink)
            minHeight = dp(52)
            isChecked = store.notifyMessages
            setOnCheckedChangeListener { _, checked ->
                store.notifyMessages = checked
            }
        }
        notifCard.addView(notifSwitch)
        notifCard.addView(dashboardRow(
            s("Pengaturan notifikasi + tes", "Notification settings + test")
        ) { notificationsDialog() })
        container.addView(notifCard)
        val logCard = monitorCard(s("Log Unduhan", "Download log"))
        logCard.addView(label(
            s(
                "Riwayat unduhan dari semua akun, lengkap dengan sebab gagalnya.",
                "Download history from all accounts, with failure reasons."),
            13f, color = inkSecondary))
        logCard.addView(dashboardRow(
            s("Buka log unduhan", "Open download log")
        ) { downloadsDialog() })
        container.addView(logCard)
        container.addView(label(
            s("Detail Akun", "Account details"), 18f, bold = true
        ).apply { setPadding(dp(2), dp(20), dp(2), dp(4)) })
        for (account in accounts) {
            val u = usageByAccount[account.id]
            val weekly = u?.optInt("remainingPercent", -1)
                ?.takeIf { it >= 0 }
            val bonus = u?.optInt("extraRemainingPercent", -1)
                ?.takeIf { it >= 0 }
            val detail = monitorCard(account.name)
            detail.addView(label(
                (if (account.sleeping) "\ud83d\udd34 OFF" else "\ud83d\udfe2 ON") +
                    " · " + AiProviders.byId(account.provider).label +
                    " · " + account.detectedEmail.ifBlank {
                        account.email.ifBlank {
                            s("Gmail belum kebaca", "Gmail not read yet")
                        }
                    },
                13f, color = inkSecondary))
            detail.addView(usageBar("Weekly", weekly))
            detail.addView(usageBar("Bonus", bonus, bonusBarText(u, bonus)))
            container.addView(detail)
        }
    }

    /** Tab Sesi MUSENATIX: tab RAM + cookie tersimpan. */
    private fun renderSesi() {
        val container = sesiSection ?: return
        container.removeAllViews()
        container.addView(label(
            s("SESI", "SESSIONS"), 24f, bold = true
        ).apply { setPadding(dp(2), dp(6), dp(2), dp(2)) })
        container.addView(label(
            s("TAB HANGAT & COOKIE LOGIN", "WARM TABS & LOGIN COOKIES"),
            11f, bold = true, color = inkSecondary
        ).apply { setPadding(dp(2), 0, dp(2), dp(6)) })
        val live = monitorCard(
            s("Sesi & Memori  ·  LIVE", "Sessions & memory  ·  LIVE"))
        live.addView(label(
            s(
                "Kelola tab aktif di RAM & cookie login. Membebaskan " +
                    "tab melepas WebView dari RAM tanpa menghapus " +
                    "cookie login akun.",
                "Manage active RAM tabs & login cookies. Freeing a " +
                    "tab releases its WebView without deleting cookies."),
            13f, color = inkSecondary))
        container.addView(live)
        val ram = monitorCard(s("Tab Aktif di RAM", "Active RAM tabs"))
        ram.addView(label(
            s("${webViews.size} WebView terbuka",
                "${webViews.size} WebViews open"),
            13f, color = inkSecondary))
        for ((id, _) in webViews) {
            val account = accounts.firstOrNull { it.id == id }
            ram.addView(label(
                "\ud83d\udfe2 " + (account?.name ?: id) +
                    if (id == activeAccountId) {
                        s(" · sedang dibuka", " · currently open")
                    } else s(" · hangat di RAM", " · warm in RAM"),
                14f
            ).apply { setPadding(0, dp(8), 0, 0) })
        }
        ram.addView(dashboardRow(
            s("Bebaskan tab selain akun aktif",
                "Free tabs except the active account")
        ) {
            val bebas = webViews.keys.filter { it != activeAccountId }
            for (id in bebas) {
                webViews.remove(id)?.let { web ->
                    (web.parent as? ViewGroup)?.removeView(web)
                    web.stopLoading()
                    web.destroy()
                }
            }
            toast(s(
                "${bebas.size} tab dibebaskan, cookie login tetap tersimpan.",
                "${bebas.size} tabs freed, login cookies kept."))
            renderSesi()
        })
        container.addView(ram)
        val cookie = monitorCard(
            s("Cookie Login Tersimpan", "Saved login cookies"))
        cookie.addView(label(
            s("${accounts.size} profil", "${accounts.size} profiles"),
            13f, color = inkSecondary))
        for (account in accounts) {
            cookie.addView(label(
                "\ud83d\udd12 " + account.name + " · " +
                    AiProviders.byId(account.provider).label,
                14f, bold = true
            ).apply { setPadding(0, dp(10), 0, 0) })
            cookie.addView(label(
                if (account.lastActiveMs > 0) s(
                    "Terakhir dibuka " + relativeTimeShort(
                        account.lastActiveMs,
                        System.currentTimeMillis(), uiLang),
                    "Last opened " + relativeTimeShort(
                        account.lastActiveMs,
                        System.currentTimeMillis(), uiLang))
                else s("Belum pernah dibuka", "Never opened yet"),
                12f, color = inkSecondary))
        }
        container.addView(cookie)
    }

    private fun renderAccounts() {
        if (!::accountArea.isInitialized) return
        dashboardSubtitle?.text = s(
            "${accounts.size} akun wadah terpisah",
            "${accounts.size} separate account slots")
        renderSummary()
        accountArea.removeAllViews()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        // Chip status desain 4: Semua | Aktif | Nonaktif | + Tambah
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10); bottomMargin = dp(4) }
        }
        val statusLabels = listOf(
            s("Semua", "All"), s("Aktif", "Active"),
            s("Nonaktif", "Inactive"))
        for ((index, text) in statusLabels.withIndex()) {
            val btn = smallButton(
                text + when (index) {
                    1 -> " \ud83d\udfe2"
                    2 -> " \ud83d\udd34"
                    else -> ""
                }
            ) {
                statusFilter = index
                renderAccounts()
            }.apply {
                textSize = 13f; minHeight = dp(44)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    0, dp(44), 1f).apply { marginEnd = dp(8) }
            }
            styleCategoryChip(btn, statusFilter == index)
            statusRow.addView(btn)
        }
        val addChip = smallButton(
            "+ " + s("Tambah", "Add")) { addAccountDialog() }
            .apply {
                textSize = 13f; minHeight = dp(44)
                setTextColor(onAccent)
                background = glassAccentBg(20)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
            }
        addAccountBtn = addChip
        statusRow.addView(addChip)
        container.addView(statusRow)
        container.addView(categoryChipsRow())
        val visible = visibleAccounts()
        if (visible.isEmpty()) {
            container.addView(label(
                s("Tidak ada akun di filter ini.",
                  "No accounts in this filter."),
                13f, color = inkSecondary
            ).apply { setPadding(dp(4), dp(14), dp(4), dp(14)) })
        }
        // Grid akun 2 kolom MUSENATIX + kartu Tambahkan Akun.
        val cells = mutableListOf<View>()
        for (account in visible) cells.add(accountRow(account))
        cells.add(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = glassBg(24)
            elevation = dp(3).toFloat()
            setPadding(dp(14), dp(22), dp(14), dp(22))
            isClickable = true; isFocusable = true
            contentDescription = s("Tambahkan akun", "Add account")
            setOnClickListener { addAccountDialog() }
            addView(label("+", 30f, bold = true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(2), inkSecondary)
                }
                layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
            })
            addView(label(
                s("Tambahkan Akun", "Add account"), 15f, bold = true
            ).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, 0)
            })
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        var i = 0
        while (i < cells.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(10) }
            }
            val first = cells[i]
            (first.layoutParams as? LinearLayout.LayoutParams)?.apply {
                width = 0; weight = 1f; marginEnd = dp(10)
            }
            row.addView(first)
            if (i + 1 < cells.size) {
                val second = cells[i + 1]
                (second.layoutParams as? LinearLayout.LayoutParams)?.apply {
                    width = 0; weight = 1f
                }
                row.addView(second)
            } else {
                row.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                })
            }
            container.addView(row)
            i += 2
        }
        container.addView(smallButton(
            "\u2601 " + s("Impor file .conf VPN", "Import VPN .conf file")
        ) {
            importLauncher.launch(arrayOf("*/*"))
        }.apply {
            textSize = 14f; minHeight = dp(52)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52))
                .apply { topMargin = dp(14) }
        })
        accountArea.addView(container)
        updateActiveAccountLabel()
    }

    private fun defaultCategories() = listOf("YT", "Affiliate", "Microstock")

    /**
     * Muat daftar kategori persisten. Instalasi lama (belum ada
     * daftar tersimpan) diinisialisasi dari bawaan + kategori bebas
     * yang sudah nempel di akun, persis tampilan v1.1.4, lalu
     * disimpan. Kategori akun yang tidak ada di daftar (mis. data
     * pulih) digabung masuk supaya tidak ada akun yatim kategori.
     */
    private fun loadCategories(): MutableList<String> {
        val stored = store.loadCategories()
        val base = stored ?: run {
            val custom = accounts.map { it.category.trim() }
                .filter { it.isNotBlank() && defaultCategories().none { d ->
                    d.equals(it, ignoreCase = true) } }
                .distinctBy { it.lowercase() }
                .sortedBy { it.lowercase() }
            (defaultCategories() + custom).toMutableList()
        }
        var changed = stored == null
        // "Off" kini kategori tetap bawaan aplikasi, bukan kategori
        // pengguna: buang dari daftar terkelola bila pernah dibuat.
        // account.category akun tidak disentuh.
        if (base.removeAll { it.equals("Off", ignoreCase = true) }) {
            changed = true
        }
        for (account in accounts) {
            val cat = account.category.trim()
            if (cat.isNotBlank() &&
                !cat.equals("Off", ignoreCase = true) &&
                base.none { it.equals(cat, ignoreCase = true) }) {
                base.add(cat)
                changed = true
            }
        }
        if (changed) store.saveCategories(base)
        return base
    }

    private fun allCategories(): List<String> =
        categories.filterNot { it.equals("Off", ignoreCase = true) }

    /** Nama kanonis kategori yang sudah ada, atau null bila baru. */
    private fun existingCategory(raw: String): String? {
        val clean = raw.trim().take(40)
        if (clean.isBlank()) return null
        return categories.firstOrNull { it.equals(clean, ignoreCase = true) }
    }

    /** Tambah kategori (kosong pun tampil). True bila benar baru. */
    private fun addCategory(raw: String): String? {
        val clean = raw.trim().take(40)
        if (clean.isBlank()) return null
        // Nama Off dicadangkan untuk kategori tetap akun OFF.
        if (clean.equals("Off", ignoreCase = true)) return null
        existingCategory(clean)?.let { return it }
        categories.add(clean)
        store.saveCategories(categories)
        return clean
    }

    private fun addCategoryDialog() {
        val input = EditText(this).apply {
            hint = s("Nama kategori, mis. Crypto",
                     "Category name, e.g. Crypto")
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle(s("Tambah kategori", "Add category"))
            .setView(input)
            .setPositiveButton(s("Tambah", "Add")) { _, _ ->
                val v = input.text.toString().trim()
                if (v.isBlank()) return@setPositiveButton
                val existed = existingCategory(v) != null
                val added = addCategory(v)
                renderAccounts()
                toast(
                    if (existed) s(
                        "Kategori $added sudah ada.",
                        "Category $added already exists.")
                    else s(
                        "Kategori $added ditambahkan. Seret kartu akun ke chip-nya.",
                        "Category $added added. Drag an account card onto its chip.")
                )
            }
            .setNegativeButton(s("Batal", "Cancel"), null)
            .show()
    }

    /** Menu kelola satu kategori: ganti nama / hapus. */
    private fun manageCategoryDialog(category: String) {
        val count = accounts.count {
            it.category.trim().equals(category, ignoreCase = true) }
        AlertDialog.Builder(this)
            .setTitle(s("Kategori $category", "Category $category"))
            .setItems(arrayOf(
                s("Ganti nama\u2026", "Rename\u2026"),
                s("Hapus kategori", "Delete category")
            )) { _, which ->
                if (which == 0) renameCategoryDialog(category)
                else deleteCategoryDialog(category, count)
            }
            .setNegativeButton(s("Batal", "Cancel"), null)
            .show()
    }

    private fun renameCategoryDialog(category: String) {
        val input = EditText(this).apply {
            setText(category)
            setSelection(text.length)
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle(s("Ganti nama kategori", "Rename category"))
            .setView(input)
            .setPositiveButton(s("Simpan", "Save")) { _, _ ->
                val v = input.text.toString().trim().take(40)
                if (v.isBlank() ||
                    v.equals(category, ignoreCase = true)) {
                    return@setPositiveButton
                }
                if (v.equals("Off", ignoreCase = true)) {
                    toast(s(
                        "Nama Off dicadangkan untuk akun OFF.",
                        "The name Off is reserved for OFF accounts."))
                    return@setPositiveButton
                }
                val clash = existingCategory(v)
                if (clash != null) {
                    toast(s(
                        "Kategori $clash sudah ada, nama tidak diganti.",
                        "Category $clash already exists, not renamed."))
                    return@setPositiveButton
                }
                val idx = categories.indexOfFirst {
                    it.equals(category, ignoreCase = true) }
                if (idx >= 0) categories[idx] = v
                for (account in accounts) {
                    if (account.category.trim()
                            .equals(category, ignoreCase = true)) {
                        account.category = v
                    }
                }
                if (categoryFilter?.equals(category, ignoreCase = true) == true) {
                    categoryFilter = v
                }
                store.saveCategories(categories)
                store.saveAccounts(accounts)
                renderAccounts()
                toast(s(
                    "Kategori $category jadi $v.",
                    "Category $category renamed to $v."))
            }
            .setNegativeButton(s("Batal", "Cancel"), null)
            .show()
    }

    private fun deleteCategoryDialog(category: String, count: Int) {
        AlertDialog.Builder(this)
            .setTitle(s("Hapus kategori $category?",
                        "Delete category $category?"))
            .setMessage(
                if (count == 0) s(
                    "Kategori ini kosong, langsung terhapus.",
                    "This category is empty and will be deleted.")
                else s(
                    "$count akun di dalamnya pindah ke Tanpa kategori, " +
                        "akunnya tidak ikut terhapus.",
                    "$count account(s) in it move to No category; " +
                        "the accounts themselves are not deleted."))
            .setPositiveButton(s("Hapus", "Delete")) { _, _ ->
                categories.removeAll {
                    it.equals(category, ignoreCase = true) }
                for (account in accounts) {
                    if (account.category.trim()
                            .equals(category, ignoreCase = true)) {
                        account.category = ""
                    }
                }
                if (categoryFilter?.equals(category, ignoreCase = true) == true) {
                    categoryFilter = null
                }
                store.saveCategories(categories)
                store.saveAccounts(accounts)
                renderAccounts()
                toast(s(
                    "Kategori $category dihapus.",
                    "Category $category deleted."))
            }
            .setNegativeButton(s("Batal", "Cancel"), null)
            .show()
    }

    /** Daftar semua kategori untuk dikelola (dari menu kartu akun). */
    private fun manageCategoriesDialog() {
        val options = allCategories() +
            s("Tambah kategori\u2026", "Add category\u2026")
        AlertDialog.Builder(this)
            .setTitle(s("Kelola kategori", "Manage categories"))
            .setItems(options.toTypedArray()) { _, which ->
                if (which < allCategories().size) {
                    manageCategoryDialog(allCategories()[which])
                } else {
                    addCategoryDialog()
                }
            }
            .setNegativeButton(s("Batal", "Cancel"), null)
            .show()
    }

    /**
     * Urutan dashboard: berkategori di atas terkelompok urut
     * kategorinya, belum berkategori selalu paling bawah. Di dalam
     * kategori pin dihormati, lalu urutan asal (sort stabil).
     */
    private fun visibleAccounts(): List<Account> {
        val order = allCategories()
        fun groupRank(a: Account): Int {
            val cat = a.category.trim()
            if (cat.isBlank()) return Int.MAX_VALUE
            val idx = order.indexOfFirst { it.equals(cat, ignoreCase = true) }
            return if (idx >= 0) idx else order.size
        }
        val byStatus = when (statusFilter) {
            0 -> accounts
            2 -> accounts.filter { it.sleeping }
            else -> accounts.filter { !it.sleeping }
        }
        val filtered = when (val f = categoryFilter) {
            OFF_FILTER -> byStatus.filter { it.sleeping }
            null -> byStatus
            "" -> byStatus.filter { it.category.isBlank() }
            else -> byStatus.filter {
                it.category.trim().equals(f, ignoreCase = true) }
        }
        return filtered.sortedWith(
            compareBy<Account> { groupRank(it) }
                .thenByDescending { it.pinned }
        )
    }

    private fun styleCategoryChip(btn: Button, selected: Boolean,
                                  highlighted: Boolean = false) {
        btn.background = when {
            highlighted -> glassAccentBg(18)
            selected -> glassAccentBg(18)
            else -> glassBg(18)
        }
        btn.setTextColor(if (selected || highlighted) onAccent else ink)
        btn.scaleX = if (highlighted) 1.12f else 1f
        btn.scaleY = if (highlighted) 1.12f else 1f
    }

    /**
     * Chip filter kategori + target drag kartu akun. Ketuk chip =
     * saring daftar. Seret kartu akun (tekan lama) lalu lepas di
     * chip = akun masuk kategori itu; lepas di luar = batal,
     * tidak mengubah apa pun. Chip Semua bukan target kategori.
     */
    private fun categoryChipsRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(2), 0, dp(8))
        }
        fun chip(text: String, value: String?, manage: String? = null) {
            val selected = categoryFilter == value
            val btn = smallButton(text) {
                categoryFilter = value
                renderAccounts()
            }.apply {
                if (manage != null) {
                    // Tekan lama chip kategori = ganti nama / hapus.
                    setOnLongClickListener {
                        manageCategoryDialog(manage)
                        true
                    }
                }
                textSize = 13f
                minHeight = dp(40)
                setPadding(dp(14), dp(6), dp(14), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)
                ).apply { marginEnd = dp(8) }
                contentDescription = if (manage != null) s(
                    "Filter kategori $text, lepas kartu akun di sini, " +
                        "tekan lama untuk ganti nama atau hapus",
                    "Filter category $text, drop an account card here, " +
                        "long-press to rename or delete"
                ) else s(
                    "Filter kategori $text, atau lepas kartu akun di sini",
                    "Filter category $text, or drop an account card here"
                )
            }
            styleCategoryChip(btn, selected)
            // Chip Off bukan target drag: ON/OFF hanya lewat switch
            // kartu, drag tidak boleh mengubah state ON/OFF.
            if (value != null && value != OFF_FILTER) {
                btn.setOnDragListener { _, event ->
                    when (event.action) {
                        android.view.DragEvent.ACTION_DRAG_ENTERED -> {
                            styleCategoryChip(btn, selected, highlighted = true)
                            true
                        }
                        android.view.DragEvent.ACTION_DRAG_EXITED,
                        android.view.DragEvent.ACTION_DRAG_ENDED -> {
                            styleCategoryChip(btn, selected)
                            true
                        }
                        android.view.DragEvent.ACTION_DROP -> {
                            styleCategoryChip(btn, selected)
                            val accountId = event.clipData
                                ?.getItemAt(0)?.text?.toString()
                            val account = accounts.firstOrNull {
                                it.id == accountId }
                            if (account != null && !account.sleeping) {
                                setAccountCategory(account, value)
                            }
                            true
                        }
                        else -> true
                    }
                }
            }
            row.addView(btn)
        }
        chip(s("Semua", "All"), null)
        for (cat in allCategories()) chip(cat, cat, manage = cat)
        chip(s("Tanpa kategori", "No category"), "")
        // Kategori tetap Off: tidak bisa dihapus/diganti nama
        // (tanpa manage), isinya akun OFF saja.
        chip("Off", OFF_FILTER)
        // Chip + : tambah kategori langsung dari dashboard,
        // kategori kosong tetap tampil + jadi target drag.
        val addBtn = smallButton("+") { addCategoryDialog() }.apply {
            textSize = 16f
            minHeight = dp(40)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)
            ).apply { marginEnd = dp(8) }
            contentDescription = s("Tambah kategori", "Add category")
        }
        styleCategoryChip(addBtn, selected = false)
        row.addView(addBtn)
        return android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun setAccountCategory(account: Account, raw: String) {
        val clean = raw.trim().take(40)
        if (clean.equals("Off", ignoreCase = true)) {
            toast(s(
                "Nama Off dicadangkan untuk akun OFF; pakai switch " +
                    "di kartu akun untuk mematikan akun.",
                "The name Off is reserved for OFF accounts; use " +
                    "the switch on the account card to turn it off."))
            return
        }
        // Kategori baru dari kartu akun ikut masuk daftar terkelola.
        account.category = if (clean.isBlank()) "" else
            addCategory(clean) ?: clean
        store.saveAccounts(accounts)
        renderAccounts()
        toast(
            if (account.category.isBlank()) s(
                "${account.name} dilepas dari kategori.",
                "${account.name} removed from its category.")
            else s(
                "${account.name} masuk kategori ${account.category}.",
                "${account.name} moved to category ${account.category}.")
        )
    }

    /** Menu kategori dari kartu akun (cadangan selain drag). */
    private fun categoryDialog(account: Account) {
        val options = allCategories() +
            s("Tanpa kategori (lepas)", "No category (remove)") +
            s("Kategori baru\u2026", "New category\u2026") +
            s("Kelola kategori\u2026", "Manage categories\u2026")
        AlertDialog.Builder(this)
            .setTitle(s("Kategori ${account.name}",
                        "Category for ${account.name}"))
            .setItems(options.toTypedArray()) { _, which ->
                when {
                    which < allCategories().size ->
                        setAccountCategory(account, allCategories()[which])
                    which == allCategories().size ->
                        setAccountCategory(account, "")
                    which == allCategories().size + 2 ->
                        manageCategoriesDialog()
                    else -> {
                        val input = EditText(this).apply {
                            hint = s("Nama kategori, mis. Crypto",
                                     "Category name, e.g. Crypto")
                            setSingleLine(true)
                        }
                        AlertDialog.Builder(this)
                            .setTitle(s("Kategori baru", "New category"))
                            .setView(input)
                            .setPositiveButton(s("Simpan", "Save")) { _, _ ->
                                val v = input.text.toString().trim()
                                if (v.isNotBlank()) {
                                    setAccountCategory(account, v)
                                }
                            }
                            .setNegativeButton(s("Batal", "Cancel"), null)
                            .show()
                    }
                }
            }
            .setNegativeButton(s("Batal", "Cancel"), null)
            .show()
    }

    /**
     * Popup list akun LEBAR dari tombol Ganti akun (design sheet
     * "Pilih akun"): judul, baris avatar+nama+status, akun aktif
     * ter-highlight + centang biru di kanan.
     */
    private fun showAccountSwitcherPopup() {
        val anchor = bottomSwitcherButton ?: return
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glassBg(28, pekat = true)
            elevation = dp(12).toFloat()
            setPadding(dp(20), dp(10), dp(20), dp(20))
        }
        // Drag handle tengah atas, seperti design.
        sheet.addView(View(this).apply {
            background = roundedBg(
                if (night) Color.parseColor("#5a5a61") else hairline, 3
            )
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(5)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            }
        })
        sheet.addView(label(s("Pilih akun", "Choose account"), 22f, bold = true).apply {
            setPadding(0, 0, 0, dp(12))
        })
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Akun OFF tidak ditawarkan untuk dibuka (hemat RAM);
        // nyalakan dulu lewat switch di dashboard kategori Off.
        val onAccounts = accounts.filter { !it.sleeping }
        if (onAccounts.isEmpty()) {
            rows.addView(label(
                if (accounts.isEmpty()) s("Belum ada akun", "No accounts yet")
                else s(
                    "Semua akun OFF. Nyalakan lewat switch di " +
                        "dashboard kategori Off.",
                    "All accounts are OFF. Turn one on with its " +
                        "switch in the dashboard Off category."), 15f,
                color = inkSecondary
            ).apply { setPadding(dp(4), dp(10), dp(4), dp(10)) })
        }
        val palette = listOf("#7d9db3", "#b07a4a", "#5da24a", "#8a5fc0", "#c05a7a", "#4a9db0")
        var popupRef: PopupWindow? = null
        val sortedOn = onAccounts.sortedByDescending { it.pinned }
        for ((index, account) in sortedOn.withIndex()) {
            val selected = account.id == activeAccountId
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = if (selected) glassBg(20, selected = true)
                    else glassBg(20)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                isClickable = true; isFocusable = true
                contentDescription = s(
                    "Pindah ke akun ${account.name}",
                    "Switch to account ${account.name}"
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    popupRef?.dismiss()
                    closeDashboard()
                    switchAccount(account.id)
                }
            }
            val avatarData = avatarByAccount[account.id]
            val bmp = try {
                if (!avatarData.isNullOrBlank() && avatarData.contains(",")) {
                    val bytes = Base64.decode(
                        avatarData.substringAfter(","), Base64.DEFAULT
                    )
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } else null
            } catch (e: Exception) { null }
            if (bmp != null) {
                row.addView(ImageView(this).apply {
                    setImageBitmap(bmp)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                })
            } else {
                row.addView(label(
                    account.name.trim().firstOrNull()?.uppercase() ?: "A",
                    19f, bold = true, color = Color.WHITE
                ).apply {
                    gravity = Gravity.CENTER
                    background = roundedBg(
                        Color.parseColor(palette[index % palette.size]), 24
                    )
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                })
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { marginStart = dp(14) }
            }
            texts.addView(label(account.name, 17f, bold = true).apply {
                isSingleLine = true; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val status = when {
                selected -> s("Sedang digunakan", "Currently in use")
                account.lastActiveMs <= 0L ->
                    s("Belum pernah digunakan", "Never used yet")
                else -> s(
                    "Terakhir digunakan " + relativeTimeShort(
                        account.lastActiveMs, System.currentTimeMillis(), uiLang
                    ),
                    "Last used " + relativeTimeShort(
                        account.lastActiveMs, System.currentTimeMillis(), uiLang
                    )
                )
            }
            texts.addView(label(
                if (account.sleeping && !selected) {
                    s("Tidur \u00b7 ", "Sleeping \u00b7 ") + status
                } else status,
                14f, color = inkSecondary
            ).apply {
                isSingleLine = true; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(texts)
            if (selected) {
                row.addView(label("\u2713", 24f, bold = true, color = accent).apply {
                    setPadding(dp(8), 0, dp(4), 0)
                })
            }
            rows.addView(row)
            if (index < sortedOn.lastIndex) {
                rows.addView(View(this).apply {
                    setBackgroundColor(hairline)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
                    ).apply { marginStart = dp(74); topMargin = dp(2); bottomMargin = dp(2) }
                })
            }
        }
        val rowsScroll = ScrollView(this).apply { addView(rows) }
        sheet.addView(rowsScroll)
        // Sheet lebar: hampir selebar layar, muncul di atas bar bawah.
        val popupWidth = resources.displayMetrics.widthPixels - dp(24)
        sheet.measure(
            View.MeasureSpec.makeMeasureSpec(popupWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val maxHeight = (resources.displayMetrics.heightPixels * 0.65f).toInt()
        val popupHeight = minOf(sheet.measuredHeight, maxHeight)
        val popup = PopupWindow(sheet, popupWidth, popupHeight, true).apply {
            elevation = dp(12).toFloat()
            isOutsideTouchable = true
        }
        popupRef = popup
        popup.showAsDropDown(anchor, 0, -(anchor.height + popupHeight + dp(14)))
    }

    private fun addAccountButton(): Button {
        val add = smallButton(s("+ Tambah akun", "+ Add account")) {
            addAccountDialog()
        }
        add.textSize = 14f
        add.setTextColor(onAccent)
        add.background = glassAccentBg(22)
        add.minHeight = dp(44)
        add.setPadding(dp(12), dp(4), dp(12), dp(4))
        add.layoutParams = LinearLayout.LayoutParams(0, dp(44), 1.2f)
        add.isEnabled = multiProfileSupported
        add.alpha = if (multiProfileSupported) 1f else 0.4f
        return add
    }

    private fun accountRow(account: Account): View {
        val selected = account.id == activeAccountId
        val u = usageByAccount[account.id]
        val weekly = if (u != null && u.has("remainingPercent")) u.optInt("remainingPercent") else null
        val bonus = if (u != null && u.has("extraRemainingPercent")) u.optInt("extraRemainingPercent") else null
        val cardView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glassBg(24, selected = selected)
            elevation = dp(3).toFloat()
            setPadding(dp(14), dp(14), dp(10), dp(14))
            isClickable = true; isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                if (account.sleeping) {
                    toast(s(
                        "${account.name} OFF. Nyalakan switch-nya " +
                            "dulu untuk membuka akun ini.",
                        "${account.name} is OFF. Turn its switch " +
                            "on first to open this account."))
                } else {
                    switchAccount(account.id)
                }
            }
            // Tekan lama lalu seret kartu ke chip kategori di atas:
            // lepas di chip = masuk kategori itu, lepas di luar =
            // batal. Ketuk biasa tetap masuk akun, scroll tetap
            // jalan sebelum tekan lama terpicu.
            setOnLongClickListener {
                // Akun OFF tidak bisa di-drag: state ON/OFF hanya
                // berubah lewat switch, kategori asal tetap utuh.
                if (account.sleeping) return@setOnLongClickListener true
                val clip = android.content.ClipData.newPlainText(
                    "accountId", account.id)
                alpha = 0.55f
                startDragAndDrop(
                    clip, View.DragShadowBuilder(this), account.id, 0)
                true
            }
            setOnDragListener { v, event ->
                if (event.action ==
                    android.view.DragEvent.ACTION_DRAG_ENDED) {
                    v.alpha = 1f
                }
                false
            }
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        // Indikator lampu: hijau = akun ON/hidup, merah = OFF/mati.
        // Sinkron switch ON/OFF + state persisten (sleeping), tampil
        // di semua kategori termasuk Off.
        head.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (account.sleeping) danger else success)
                setStroke(dp(2), Color.argb(90, 255, 255, 255))
            }
            contentDescription = s(
                "Indikator ${account.name}: " +
                    if (account.sleeping) "merah, OFF" else "hijau, ON",
                "Indicator for ${account.name}: " +
                    if (account.sleeping) "red, OFF" else "green, ON")
            layoutParams = LinearLayout.LayoutParams(dp(12), dp(12))
                .apply { marginEnd = dp(8) }
        })
        // Badge angka belum-dicek: kejadian approval/agent
        // selesai yang terdeteksi watcher akun ON ini, reset saat
        // akun dibuka. Akun OFF tidak bertambah (watcher mati).
        val unread = store.unreadCount(account.id)
        if (unread > 0) {
            head.addView(label(
                if (unread > 99) "99+" else unread.toString(),
                11f, bold = true, color = Color.WHITE).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(danger)
                }
                contentDescription = s(
                    "$unread belum dicek di ${account.name}",
                    "$unread unchecked in ${account.name}")
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(20))
                    .apply { marginEnd = dp(8); minimumWidth = dp(20) }
                setPadding(dp(5), 0, dp(5), 0)
            })
        }
        val avatarData = avatarByAccount[account.id]
        val bmp = try {
            if (!avatarData.isNullOrBlank() && avatarData.contains(",")) {
                val bytes = Base64.decode(avatarData.substringAfter(","), Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } else null
        } catch (e: Exception) { null }
        if (bmp != null) {
            head.addView(ImageView(this).apply {
                setImageBitmap(bmp); scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            })
        } else {
            head.addView(label(account.name.trim().firstOrNull()?.uppercase() ?: "A",
                15f, bold = true, color = Color.WHITE).apply {
                gravity = Gravity.CENTER
                background = glassAccentBg(12)
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            })
        }
        val main = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(12) }
        }
        main.addView(label(
            (if (account.pinned) "\ud83d\udccc " else "") + account.name,
            15f, bold = true
        ).apply {
            isSingleLine = true; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val reset = u?.optString("resetText")?.takeIf { it.isNotBlank() }
        // Cache lama tetap ditampilkan, tapi jujur ditandai supaya
        // tidak dikira angka detik ini.
        val cacheAgeMs = System.currentTimeMillis() -
            (profileUpdatedAtMs[account.id] ?: 0L)
        val staleLabel = if (weekly != null && cacheAgeMs > 10 * 60_000L) {
            s("data terakhir", "last data")
        } else null
        main.addView(label(
            listOfNotNull(
                weekly?.let { "Sisa $it%" },
                reset,
                staleLabel,
                if (weekly == null) sessionStatusLabel(account.sessionStatus, uiLang) else null
            ).joinToString(" \u00b7 "),
            12f, color = inkSecondary).apply {
            isSingleLine = true; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        // Label kategori ringkas di bawah nama/status.
        main.addView(label(
            (if (account.sleeping) "OFF \u00b7 " else "") +
                account.category.trim().ifBlank {
                    s("Tanpa kategori", "No category") },
            11f, bold = true,
            color = if (account.category.isBlank()) inkSecondary else accent
        ).apply {
            isSingleLine = true; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        main.addView(label(
            account.detectedEmail.ifBlank { account.email }
                .ifBlank {
                    s("Gmail: belum kebaca", "Gmail: not read yet")
                },
            11f, color = inkSecondary).apply {
            isSingleLine = true; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        head.addView(main)
        // Aksi di baris bawah kartu grid: pin/edit/hapus TIDAK
        // pernah pindah akun; hanya badan kartu yang pindah.
        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        }
        fun act(icon: DeckIcon, color: Int, desc: String, fn: () -> Unit) =
            smallButton("", fn).apply {
                withDeckIcon(icon, color, 19)
                compoundDrawablePadding = 0
                textSize = 15f; setTextColor(color)
                background = roundedBg(Color.TRANSPARENT, 10)
                minWidth = dp(34); minimumWidth = dp(34); minHeight = dp(38)
                setPadding(dp(2), dp(2), dp(2), dp(2))
                contentDescription = desc
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(38))
            }
        actionsRow.addView(act(DeckIcon.TAG, inkSecondary,
            s("Kategori ${account.name}", "Category for ${account.name}")
        ) { categoryDialog(account) })
        actionsRow.addView(act(DeckIcon.PIN, inkSecondary,
            if (account.pinned) s("Lepas pin ${account.name}", "Unpin ${account.name}")
            else s("Pin ${account.name} ke atas", "Pin ${account.name} to top")
        ) {
            account.pinned = !account.pinned
            store.saveAccounts(accounts)
            renderAccounts()
            toast(
                if (account.pinned) s("${account.name} dipin ke atas.", "${account.name} pinned to top.")
                else s("Pin ${account.name} dilepas.", "${account.name} unpinned.")
            )
        }.apply { alpha = if (account.pinned) 1f else 0.35f })
        actionsRow.addView(act(DeckIcon.PENCIL, inkSecondary,
            s("Edit ${account.name}", "Edit ${account.name}")
        ) { accountMenuDialog(account) })
        actionsRow.addView(act(DeckIcon.TRASH, danger,
            s("Hapus ${account.name}", "Delete ${account.name}")
        ) {
            AlertDialog.Builder(this)
                .setTitle(s("Hapus akun?", "Delete account?"))
                .setMessage(s(
                    "${account.name} dan sesinya dihapus dari aplikasi ini.",
                    "${account.name} and its session are removed from this app."
                ))
                .setPositiveButton(s("Hapus", "Delete")) { _, _ -> deleteAccount(account) }
                .setNegativeButton(s("Batal", "Cancel"), null)
                .show()
        })
        // Switch ON/OFF per akun (hemat RAM): OFF = WebView
        // dihancurkan + keluar dari sync/watcher, akun hanya
        // tampil di kategori Off. State persisten (sleeping).
        val onOffSwitch = SwitchCompat(this).apply {
            text = if (account.sleeping) "OFF" else "ON"
            textSize = 11f
            setTextColor(if (account.sleeping) inkSecondary else ink)
            setTypeface(typeface, Typeface.BOLD)
            minHeight = dp(40)
            setPadding(dp(2), 0, dp(2), 0)
            contentDescription = s(
                "Switch ON/OFF ${account.name}, sekarang " +
                    if (account.sleeping) "OFF" else "ON",
                "ON/OFF switch for ${account.name}, currently " +
                    if (account.sleeping) "OFF" else "ON")
            // isChecked sebelum listener: render ulang tidak
            // memicu perubahan state palsu.
            isChecked = !account.sleeping
            setOnCheckedChangeListener { _, checked ->
                setAccountOnOff(account, checked)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40))
        }
        actionsRow.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        actionsRow.addView(onOffSwitch)
        cardView.addView(head)
        cardView.addView(label(
            AiProviders.byId(account.provider).label, 11f, bold = true,
            color = inkSecondary
        ).apply { setPadding(dp(2), dp(8), 0, 0) })
        cardView.addView(usageBar("Weekly", weekly))
        cardView.addView(usageBar("Bonus", bonus, bonusBarText(u, bonus)))
        cardView.addView(actionsRow)
        return cardView
    }


    // ---------------- Broadcast + Laporan agent ----------------

    private data class SendJob(
        val account: Account, val message: String,
        val token: String, val isReport: Boolean,
        val manualReport: Boolean = false,
        /** JSON [{name,type,data(base64)}] gambar bulk, sama
         *  untuk semua akun tujuan. */
        val imagesJson: String = "[]",
        val imageCount: Int = 0
    )

    private val sendQueue = ArrayDeque<SendJob>()
    private var sendCurrent: SendJob? = null
    private var sendHiddenWebView: WebView? = null
    private var sendResults = mutableListOf<String>()
    private var sendOnDone: ((List<String>) -> Unit)? = null
    private var sendTimeout: Runnable? = null

    /**
     * Antrean kirim berurutan ke chat agent akun ON terpilih,
     * jeda 3 detik antar akun (anti-spam), token anti-dobel per
     * akun. Akun OFF tidak pernah masuk antrean. Hasil per akun
     * jujur dari verifikasi composer di bridge.
     */
    private fun startSendQueue(
        jobs: List<SendJob>, onDone: (List<String>) -> Unit
    ) {
        if (sendCurrent != null || sendQueue.isNotEmpty()) {
            toast(s(
                "Pengiriman lagi jalan, tunggu selesai dulu.",
                "A send is already running, wait for it to finish."))
            return
        }
        if (vpnState.blocked) {
            toast(s(
                "VPN lagi memblokir trafik, pengiriman ditunda.",
                "VPN is blocking traffic, sending postponed."))
            return
        }
        sendQueue.addAll(jobs.filter { !it.account.sleeping })
        sendResults = mutableListOf()
        sendOnDone = onDone
        nextSendJob()
    }

    private fun nextSendJob() {
        val job = sendQueue.removeFirstOrNull()
        if (job == null) {
            val done = sendOnDone
            sendOnDone = null
            done?.invoke(sendResults.toList())
            return
        }
        if (job.account.sleeping) {
            sendResults.add(s(
                "${job.account.name}: OFF, dilewati",
                "${job.account.name}: OFF, skipped"))
            nextSendJob()
            return
        }
        sendCurrent = job
        val existing = webViews[job.account.id]
        if (existing != null) {
            injectSend(existing, job)
        } else {
            // Akun ON belum dibuka: WebView tersembunyi sekali
            // pakai, dihancurkan sesudah selesai.
            val web = createWebView(job.account.id)
            web.visibility = View.INVISIBLE
            sendHiddenWebView = web
            if (::webContainer.isInitialized) {
                webContainer.addView(web, 0,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT))
                blockedOverlay.bringToFront()
            }
            web.loadUrl(homeUrlFor(job.account.id))
            var waited = 0
            val poll = object : Runnable {
                override fun run() {
                    if (sendCurrent !== job) return
                    waited++
                    val url = web.url.orEmpty()
                    if (url.startsWith("http") && waited >= 2) {
                        injectSend(web, job)
                    } else if (waited >= 40) {
                        finishSendJob(false,
                            s("halaman akun tidak termuat",
                                "account page did not load"))
                    } else {
                        mainHandler.postDelayed(this, 1_000L)
                    }
                }
            }
            mainHandler.postDelayed(poll, 1_000L)
        }
        val timeoutMs = if (job.isReport || job.imageCount > 0) {
            180_000L
        } else 60_000L
        val timeout = Runnable {
            if (sendCurrent === job) {
                finishSendJob(false,
                    s("timeout, tidak ada bukti terkirim",
                        "timeout, no proof of sending"))
            }
        }
        sendTimeout = timeout
        mainHandler.postDelayed(timeout, timeoutMs)
    }

    private fun injectSend(web: WebView, job: SendJob) {
        val fn = if (job.isReport) "__museReportRequest"
            else "__museBroadcastSend"
        val js = "window.$fn && window.$fn(" +
            JSONObject.quote(job.message) + ", " +
            JSONObject.quote(job.token) + ", " +
            job.imagesJson + ")"
        // Bridge di-inject di onPageFinished; SPA/WebView tersembunyi
        // yang baru dimuat bisa belum siap. Coba lagi tiap 2 detik
        // sampai fungsi bridge menjawab true (maks ~24 detik);
        // token anti-dobel di bridge mencegah kirim dua kali.
        var percobaan = 0
        fun coba() {
            if (sendCurrent !== job) return
            percobaan++
            web.evaluateJavascript(js) { raw ->
                if (raw != "true" && sendCurrent === job &&
                    percobaan < 12) {
                    mainHandler.postDelayed({ coba() }, 2_000L)
                }
            }
        }
        coba()
    }

    private fun finishSendJob(ok: Boolean, reason: String) {
        val job = sendCurrent ?: return
        sendCurrent = null
        sendTimeout?.let { mainHandler.removeCallbacks(it) }
        sendTimeout = null
        sendHiddenWebView?.let { web ->
            (web.parent as? ViewGroup)?.removeView(web)
            web.stopLoading()
            web.destroy()
        }
        sendHiddenWebView = null
        sendResults.add(
            "${job.account.name}: " +
                if (ok) s("terkirim", "sent") + " ($reason)"
                else s("gagal", "failed") + " ($reason)")
        // Jeda wajar antar akun.
        mainHandler.postDelayed({ nextSendJob() }, 3_000L)
    }

    private fun onBroadcastResult(token: String, ok: Boolean,
                                  reason: String) {
        val job = sendCurrent ?: return
        if (job.token != token) return
        if (job.isReport && ok) {
            // Permintaan terkirim; tunggu balasan agent.
            ReportChannel.markReportDay(this, job.account.id)
            return
        }
        if (job.isReport && !ok) {
            ReportChannel.appendEntry(this, job.account.name,
                fromAgent = false,
                s("Permintaan laporan gagal terkirim: $reason",
                    "Report request failed to send: $reason"))
        }
        finishSendJob(ok, reason)
    }

    private fun onReportReply(token: String, ok: Boolean,
                              text: String, reason: String) {
        val job = sendCurrent ?: return
        if (job.token != token || !job.isReport) return
        if (ok && text.isNotBlank()) {
            ReportChannel.appendEntry(this, job.account.name,
                fromAgent = true, text)
            finishSendJob(true,
                s("laporan agent masuk channel Laporan",
                    "agent report posted to the Report channel"))
        } else {
            ReportChannel.appendEntry(this, job.account.name,
                fromAgent = false,
                s("Balasan agent tidak tertangkap: $reason",
                    "Agent reply not captured: $reason"))
            finishSendJob(false, reason)
        }
    }

    private fun displayName(uri: Uri): String {
        var name = uri.lastPathSegment ?: "file"
        try {
            contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME),
                null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    name = cursor.getString(0) ?: name
                }
            }
        } catch (e: Exception) { }
        return name
    }

    private fun fileSize(uri: Uri): Long {
        try {
            contentResolver.query(
                uri, arrayOf(OpenableColumns.SIZE),
                null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    return cursor.getLong(0)
                }
            }
        } catch (e: Exception) { }
        return 0L
    }

    private fun updateBroadcastImageLabel() {
        val label = broadcastImageLabel ?: return
        label.text = if (broadcastImageUris.isEmpty()) {
            s(
                "Belum ada gambar. Bisa pilih banyak sekaligus " +
                    "(maks ${BulkImages.MAX_IMAGES} gambar, " +
                    "5 MB/gambar, total 15 MB).",
                "No images yet. Pick many at once " +
                    "(max ${BulkImages.MAX_IMAGES} images, " +
                    "5 MB each, 15 MB total).")
        } else {
            val totalMb = broadcastImageUris.sumOf { fileSize(it) } /
                (1024.0 * 1024.0)
            s(
                "${broadcastImageUris.size} gambar dipilih " +
                    "(${String.format(java.util.Locale.US, "%.1f", totalMb)} MB): " +
                    broadcastImageUris.joinToString(", ") {
                        displayName(it)
                    },
                "${broadcastImageUris.size} images chosen " +
                    "(${String.format(java.util.Locale.US, "%.1f", totalMb)} MB): " +
                    broadcastImageUris.joinToString(", ") {
                        displayName(it)
                    })
        }
    }

    /** Dialog Broadcast: pesan + gambar bulk + pilih akun ON. */
    private fun broadcastDialog() {
        val onAccounts = accounts.filter { !it.sleeping }
        if (onAccounts.isEmpty()) {
            toast(s(
                "Semua akun OFF, broadcast tidak jalan.",
                "All accounts are OFF, broadcast will not run."))
            return
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        layout.addView(label(s(
            "Pesan dikirim ke chat agent tiap akun tujuan. " +
                "Akun OFF tidak dikirimi dan tidak dibangunkan.",
            "The message goes to each target account's agent " +
                "chat. OFF accounts are not sent to or woken."),
            12f, color = inkSecondary))
        val input = EditText(this).apply {
            hint = s("Tulis pesan broadcast…", "Write the broadcast…")
            minLines = 3
        }
        layout.addView(input)
        val imageLabel = label("", 12f, color = inkSecondary).apply {
            setPadding(0, dp(10), 0, dp(6))
        }
        broadcastImageLabel = imageLabel
        layout.addView(imageLabel)
        updateBroadcastImageLabel()
        val imageRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        imageRow.addView(smallButton(
            s("Pilih gambar (bulk)", "Pick images (bulk)")
        ) {
            broadcastImagesLauncher.launch(arrayOf("image/*"))
        }.apply {
            withDeckIcon(DeckIcon.IMAGE, ink, 19)
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
                .apply { marginEnd = dp(8) }
        })
        imageRow.addView(smallButton(s("Hapus gambar", "Clear images")) {
            broadcastImageUris = emptyList()
            updateBroadcastImageLabel()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
        })
        layout.addView(imageRow)
        val checks = mutableListOf<Pair<Account, android.widget.CheckBox>>()
        for (a in accounts) {
            val cb = android.widget.CheckBox(this).apply {
                text = (if (a.sleeping) "🔴 " else "🟢 ") + a.name +
                    if (a.sleeping) " (OFF)" else ""
                isChecked = !a.sleeping
                isEnabled = !a.sleeping
            }
            checks.add(a to cb)
            layout.addView(cb)
        }
        AlertDialog.Builder(this)
            .setTitle("Broadcast")
            .setView(ScrollView(this).apply { addView(layout) })
            .setNegativeButton(s("Batal", "Cancel"), null)
            .setPositiveButton(s("Kirim", "Send")) { _, _ ->
                val pesan = input.text.toString().trim()
                val tujuan = checks.filter {
                    it.second.isChecked && !it.first.sleeping
                }.map { it.first }
                val uris = broadcastImageUris
                if ((pesan.isBlank() && uris.isEmpty()) ||
                    tujuan.isEmpty()) {
                    toast(s(
                        "Pesan/gambar kosong atau tidak ada akun tujuan.",
                        "Empty message/images or no target account."))
                    return@setPositiveButton
                }
                val picked = uris.map {
                    BulkImages.Picked(
                        displayName(it),
                        contentResolver.getType(it) ?: "image/jpeg",
                        fileSize(it))
                }
                when (val check = BulkImages.check(picked)) {
                    is BulkImages.Check.TooMany -> {
                        toast(s(
                            "Maks ${BulkImages.MAX_IMAGES} gambar sekali kirim.",
                            "Max ${BulkImages.MAX_IMAGES} images per send."))
                        return@setPositiveButton
                    }
                    is BulkImages.Check.TooBigOne -> {
                        toast(s(
                            "${check.name} lebih dari 5 MB.",
                            "${check.name} is over 5 MB."))
                        return@setPositiveButton
                    }
                    is BulkImages.Check.TooBigTotal -> {
                        toast(s(
                            "Total gambar lebih dari 15 MB.",
                            "Images total over 15 MB."))
                        return@setPositiveButton
                    }
                    is BulkImages.Check.NotImage -> {
                        toast(s(
                            "${check.name} bukan gambar.",
                            "${check.name} is not an image."))
                        return@setPositiveButton
                    }
                    BulkImages.Check.Ok -> { }
                }
                toast(s(
                    "Menyiapkan ${uris.size} gambar untuk " +
                        "${tujuan.size} akun…",
                    "Preparing ${uris.size} images for " +
                        "${tujuan.size} accounts…"))
                io.execute {
                    val arr = org.json.JSONArray()
                    var gagal: String? = null
                    for ((index, uri) in uris.withIndex()) {
                        try {
                            val bytes = contentResolver
                                .openInputStream(uri)?.use {
                                    it.readBytes()
                                } ?: throw IllegalStateException("kosong")
                            arr.put(org.json.JSONObject()
                                .put("name", picked[index].name)
                                .put("type", picked[index].mime)
                                .put("data", Base64.encodeToString(
                                    bytes, Base64.NO_WRAP)))
                        } catch (e: Exception) {
                            gagal = picked[index].name
                            break
                        }
                    }
                    mainHandler.post {
                        if (gagal != null) {
                            toast(s(
                                "Gambar $gagal tidak bisa dibaca, " +
                                    "broadcast batal.",
                                "Image $gagal could not be read, " +
                                    "broadcast cancelled."))
                            return@post
                        }
                        val runId = System.currentTimeMillis()
                        val imagesJson = arr.toString()
                        val jobs = BulkImages.plan(tujuan, uris.size)
                            .map { (account, count) ->
                                SendJob(
                                    account, pesan,
                                    "bc-$runId-${account.id}", false,
                                    imagesJson = imagesJson,
                                    imageCount = count)
                            }
                        toast(s(
                            "Broadcast ${uris.size} gambar ke " +
                                "${jobs.size} akun ON…",
                            "Broadcasting ${uris.size} images to " +
                                "${jobs.size} ON accounts…"))
                        startSendQueue(jobs) { hasil ->
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle(s("Hasil broadcast",
                                    "Broadcast result"))
                                .setMessage(hasil.joinToString("\n"))
                                .setPositiveButton(
                                    s("Tutup", "Close"), null)
                                .show()
                        }
                    }
                }
            }
            .show()
    }

    private val reportPrompt: String
        get() = s(
            "Laporan harian: tolong beri laporan singkat hari ini " +
                "untuk channel Laporan saya — apa yang sudah kamu " +
                "kerjakan, status terakhir, dan hal yang perlu saya " +
                "cek. Jawab langsung di chat ini.",
            "Daily report: please give a short report for today " +
                "for my Report channel — what you have done, the " +
                "latest status, and anything I should check. " +
                "Reply right in this chat.")

    /** Minta laporan ke akun terpilih ON sekarang (manual). */
    private fun requestReports(targets: List<Account>,
                               manual: Boolean) {
        val on = targets.filter { !it.sleeping }
        if (on.isEmpty()) {
            toast(s(
                "Tidak ada akun ON terpilih untuk laporan.",
                "No selected ON account for reports."))
            return
        }
        val runId = System.currentTimeMillis()
        val jobs = on.map {
            SendJob(it, reportPrompt, "rep-$runId-${it.id}",
                isReport = true, manualReport = manual)
        }
        toast(s(
            "Meminta laporan ke ${jobs.size} akun ON…",
            "Requesting reports from ${jobs.size} ON accounts…"))
        startSendQueue(jobs) { hasil ->
            toast(hasil.joinToString("\n"))
        }
    }

    /**
     * Laporan harian otomatis: sekali per akun per hari sesudah
     * 07:00, hanya saat aplikasi hidup dan akun ON. Tanpa
     * broadcast manual dari pengguna.
     */
    private fun maybeDailyReports() {
        if (!ReportChannel.isReportHour()) return
        val due = ReportChannel.dueAccounts(this, accounts)
        if (due.isEmpty()) return
        requestReports(due, manual = false)
    }

    /** Channel Laporan: pilih akun, otomatis harian, riwayat. */
    private fun reportChannelDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        layout.addView(label(s(
            "Agent Muse akun terpilih yang memberi laporan di " +
                "sini, tanpa disuruh tiap kali. Otomatis sekali " +
                "per akun per hari sesudah 07:00 saat aplikasi " +
                "hidup; akun OFF tidak dibangunkan.",
            "The selected accounts' Muse agents post their " +
                "reports here without being asked each time. " +
                "Automatic once per account per day after 07:00 " +
                "while the app is alive; OFF accounts are not woken."),
            12f, color = inkSecondary))
        val selected = ReportChannel.selectedIds(this)
            .toMutableSet()
        for (a in accounts) {
            val cb = android.widget.CheckBox(this).apply {
                text = (if (a.sleeping) "🔴 " else "🟢 ") + a.name +
                    if (a.sleeping) " (OFF)" else ""
                isChecked = a.id in selected
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected.add(a.id)
                    else selected.remove(a.id)
                    ReportChannel.setSelectedIds(
                        this@MainActivity, selected)
                }
            }
            layout.addView(cb)
        }
        val autoSwitch = SwitchCompat(this).apply {
            text = s("Laporan harian otomatis",
                "Automatic daily reports")
            isChecked = ReportChannel.dailyEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                ReportChannel.setDailyEnabled(
                    this@MainActivity, checked)
                if (checked) maybeDailyReports()
            }
        }
        layout.addView(autoSwitch)
        layout.addView(smallButton(s(
            "Minta laporan sekarang", "Request reports now")) {
            val targets = accounts.filter { it.id in selected }
            requestReports(targets, manual = true)
        })
        layout.addView(label(s("Riwayat laporan", "Report history"),
            14f, bold = true).apply {
            setPadding(0, dp(14), 0, dp(6))
        })
        val riwayat = ReportChannel.history(this)
        if (riwayat.isEmpty()) {
            layout.addView(label(s(
                "Belum ada laporan masuk.",
                "No reports yet."), 12f, color = inkSecondary))
        } else {
            for (e in riwayat.take(20)) {
                layout.addView(label(
                    ReportChannel.formatEntry(e), 12f).apply {
                    setPadding(0, dp(6), 0, dp(6))
                })
            }
        }
        AlertDialog.Builder(this)
            .setTitle(s("Channel Laporan", "Report channel"))
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton(s("Tutup", "Close"), null)
            .show()
    }

    // ---------------- Fitur Pro gratis v1.2.0 ----------------

    private fun loadTeamMessages(): MutableList<TeamMessage> = try {
        val arr = org.json.JSONArray(store.teamDataJson)
        MutableList(arr.length()) {
            TeamMessage.fromJson(arr.getJSONObject(it))
        }
    } catch (e: Exception) { mutableListOf() }

    private fun saveTeamMessages(messages: List<TeamMessage>) {
        val arr = org.json.JSONArray()
        for (m in messages.takeLast(500)) arr.put(m.toJson())
        store.teamDataJson = arr.toString()
    }

    private fun loadDivisions(): MutableList<String> = try {
        val arr = org.json.JSONArray(store.teamDivisionsJson)
        MutableList(arr.length()) { arr.optString(it) }
            .filter { it.isNotBlank() }.toMutableList()
            .ifEmpty { mutableListOf("Umum") }
    } catch (e: Exception) { mutableListOf("Umum") }

    private fun mentionText(text: String): CharSequence {
        val spannable = SpannableString(text)
        for (range in mentionRanges(text)) {
            spannable.setSpan(
                StyleSpan(Typeface.BOLD), range.first, range.last + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            spannable.setSpan(
                ForegroundColorSpan(
                    if (night) Color.parseColor("#8ec5ff")
                    else Color.parseColor("#1a5fb4")),
                range.first, range.last + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return spannable
    }

    /**
     * Muse Talk tim: ruang chat antar Muse per divisi, mention
     * @nama bold berwarna, polling, approval Setuju/Tolak, Stok
     * Konten, Transfer/Daftar Skill. Lokal selalu jalan; sinkron
     * Supabase milik pengguna sendiri bila diatur (pola
     * fnatyx/musetalk-bridge, tanpa server/kunci bawaan).
     */
    private fun museTalkDialog(division: String = "Umum") {
        val divisions = loadDivisions()
        val messages = loadTeamMessages()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        layout.addView(label(
            if (store.supabaseUrl.isBlank()) s(
                "Mode lokal di HP ini. Untuk sinkron antar perangkat, " +
                    "atur Supabase milikmu sendiri di Pengaturan > " +
                    "Muse Talk · Supabase (Project URL + anon key).",
                "Local mode on this phone. To sync across devices, " +
                    "set up your own Supabase in Settings > " +
                    "Muse Talk · Supabase (Project URL + anon key).")
            else s(
                "Supabase terhubung: ${store.supabaseUrl}",
                "Supabase connected: ${store.supabaseUrl}"),
            12f, color = inkSecondary))
        val divRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(6))
        }
        for (div in divisions) {
            val btn = smallButton(div) { museTalkDialog(div) }.apply {
                textSize = 13f; minHeight = dp(44)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
                    .apply { marginEnd = dp(8) }
            }
            styleCategoryChip(btn, div == division)
            divRow.addView(btn)
        }
        divRow.addView(smallButton("+ " + s("Divisi", "Division")) {
            val input = EditText(this).apply {
                hint = s("Nama divisi", "Division name")
                setSingleLine(true)
            }
            AlertDialog.Builder(this)
                .setTitle(s("Ruangan divisi baru", "New division room"))
                .setView(input)
                .setPositiveButton(s("Tambah", "Add")) { _, _ ->
                    val name = input.text.toString().trim()
                    if (name.isNotBlank() && name !in divisions) {
                        divisions.add(name)
                        store.teamDivisionsJson =
                            org.json.JSONArray(divisions).toString()
                    }
                    museTalkDialog(name.ifBlank { division })
                }
                .setNegativeButton(s("Batal", "Cancel"), null)
                .show()
        }.apply {
            textSize = 13f; minHeight = dp(44)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
        })
        layout.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(divRow)
        })
        val inDivision = messages.filter { it.division == division }
        if (inDivision.isEmpty()) {
            layout.addView(label(
                s("Belum ada pesan di ruangan $division.",
                    "No messages in $division yet."),
                13f, color = inkSecondary
            ).apply { setPadding(0, dp(10), 0, dp(10)) })
        }
        for (message in inDivision.takeLast(60)) {
            val cardView = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = glassBg(20)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(8) }
            }
            val kindLabel = when (message.kind) {
                "poll" -> s("Polling", "Poll")
                "approval" -> s("Approval izin", "Approval")
                "skill" -> "Skill"
                "stock" -> s("Stok Konten", "Content stock")
                else -> s("Pesan", "Message")
            }
            cardView.addView(label(
                "${message.author} · $kindLabel" +
                    if (message.status.isNotBlank()) {
                        " · ${message.status}"
                    } else "",
                11f, bold = true, color = inkSecondary))
            cardView.addView(TextView(this).apply {
                text = mentionText(message.text)
                textSize = 15f
                setTextColor(ink)
                setPadding(0, dp(4), 0, dp(4))
            })
            if (message.kind == "poll" || message.kind == "approval") {
                for (option in message.options) {
                    cardView.addView(smallButton(
                        "$option · ${message.votes[option] ?: 0}"
                    ) {
                        val updated = loadTeamMessages().map {
                            if (it.id == message.id) {
                                it.copy(votes = it.votes +
                                    (option to ((it.votes[option] ?: 0) + 1)))
                            } else it
                        }
                        saveTeamMessages(updated)
                        museTalkDialog(division)
                    }.apply {
                        minHeight = dp(48)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
                            .apply { topMargin = dp(6) }
                    })
                }
            }
            if (message.kind == "stock") {
                cardView.addView(smallButton(
                    s("Maju status: ", "Advance status: ") +
                        nextStockStatus(message.status)
                ) {
                    val updated = loadTeamMessages().map {
                        if (it.id == message.id) {
                            it.copy(status = nextStockStatus(it.status))
                        } else it
                    }
                    saveTeamMessages(updated)
                    museTalkDialog(division)
                }.apply {
                    minHeight = dp(48)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
                        .apply { topMargin = dp(6) }
                })
            }
            if (message.kind == "skill") {
                cardView.addView(smallButton(
                    s("Unduh / bagikan paket skill",
                        "Download / share skill package")
                ) {
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, message.text)
                    }
                    startActivity(Intent.createChooser(
                        share, s("Bagikan skill", "Share skill")))
                }.apply {
                    minHeight = dp(48)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
                        .apply { topMargin = dp(6) }
                })
            }
            layout.addView(cardView)
        }
        val input = EditText(this).apply {
            hint = s(
                "Tulis pesan, sebut @nama…",
                "Write a message, mention @name…")
            minLines = 2
        }
        layout.addView(input.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(14) }
        })
        fun addTeamMessage(kind: String, text: String,
                           options: List<String> = emptyList(),
                           status: String = "") {
            if (text.isBlank()) return
            val updated = loadTeamMessages()
            updated.add(TeamMessage(
                UUID.randomUUID().toString(), division,
                accounts.firstOrNull { it.id == activeAccountId }
                    ?.name ?: s("Saya", "Me"),
                kind, text, options, emptyMap(), status,
                System.currentTimeMillis()))
            saveTeamMessages(updated)
            museTalkDialog(division)
        }
        val actions = listOf<Pair<String, () -> Unit>>(
            s("Kirim pesan", "Send message") to {
                addTeamMessage("text", input.text.toString().trim())
            },
            s("Buat polling", "Create poll") to {
                addTeamMessage(
                    "poll", input.text.toString().trim()
                        .ifBlank { s("Polling", "Poll") },
                    listOf(s("Ya", "Yes"), s("Tidak", "No")))
            },
            s("Minta approval", "Request approval") to {
                addTeamMessage(
                    "approval", input.text.toString().trim()
                        .ifBlank { s("Minta izin", "Approval request") },
                    listOf(s("Setuju", "Approve"), s("Tolak", "Reject")))
            },
            s("Tambah Stok Konten", "Add content stock") to {
                addTeamMessage(
                    "stock", input.text.toString().trim()
                        .ifBlank { s("Konten baru", "New content") },
                    status = STOCK_STATUSES[0])
            },
            s("Transfer Skill", "Transfer skill") to {
                transferSkillDialog(division)
            },
            s("Daftar Skill", "Skill list") to {
                val skills = loadTeamMessages()
                    .filter { it.kind == "skill" }
                AlertDialog.Builder(this)
                    .setTitle(s("Daftar Skill", "Skill list"))
                    .setMessage(
                        if (skills.isEmpty()) s(
                            "Belum ada skill yang dikirim ke tim.",
                            "No skills sent to the team yet.")
                        else skills.joinToString("\n\n") {
                            "• ${it.text} (${it.division})"
                        })
                    .setPositiveButton(s("Tutup", "Close"), null)
                    .show()
            },
            s("Sinkron Supabase", "Sync Supabase") to {
                syncSupabase(division)
            }
        )
        for ((text, action) in actions) {
            layout.addView(dashboardRow(text) { action() })
        }
        AlertDialog.Builder(this)
            .setTitle("Muse Talk · $division")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton(s("Tutup", "Close"), null)
            .show()
    }

    private fun transferSkillDialog(division: String) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        layout.addView(label(
            s(
                "Kirim paket skill ke ruangan $division. File dipilih " +
                    "dari HP, nama + keterangan masuk ruang tim dengan " +
                    "tombol unduh/bagikan.",
                "Send a skill package to $division. Pick the file " +
                    "from your phone; its name + note go to the team " +
                    "room with a download/share button."),
            13f, color = inkSecondary))
        val fileLabel = label(
            s("Belum ada file skill dipilih.",
                "No skill file chosen yet."),
            13f, color = inkSecondary
        ).apply { setPadding(0, dp(10), 0, dp(6)) }
        skillFileLabel = fileLabel
        layout.addView(fileLabel)
        layout.addView(smallButton(s("Pilih file skill", "Pick skill file")) {
            skillFileLauncher.launch(arrayOf("*/*"))
        })
        val note = EditText(this).apply {
            hint = s("Keterangan skill…", "Skill note…")
            minLines = 2
        }
        layout.addView(note)
        AlertDialog.Builder(this)
            .setTitle(s("Transfer Skill", "Transfer skill"))
            .setView(ScrollView(this).apply { addView(layout) })
            .setNegativeButton(s("Batal", "Cancel"), null)
            .setPositiveButton(s("Kirim ke tim", "Send to team")) { _, _ ->
                val uri = skillFileUri
                val text = listOfNotNull(
                    uri?.let { displayName(it) },
                    note.text.toString().trim().ifBlank { null },
                    uri?.toString()
                ).joinToString("\n")
                if (text.isBlank()) {
                    toast(s(
                        "Pilih file atau tulis keterangan dulu.",
                        "Pick a file or write a note first."))
                    return@setPositiveButton
                }
                val updated = loadTeamMessages()
                updated.add(TeamMessage(
                    UUID.randomUUID().toString(), division,
                    accounts.firstOrNull { it.id == activeAccountId }
                        ?.name ?: s("Saya", "Me"),
                    "skill", text, atMs = System.currentTimeMillis()))
                saveTeamMessages(updated)
                skillFileUri = null
                museTalkDialog(division)
            }
            .show()
    }

    private fun supabaseSettingsDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        layout.addView(label(
            s(
                "Pakai proyek Supabase milikmu sendiri (pola " +
                    "fnatyx/musetalk-bridge): buat tabel app_data " +
                    "dengan setup.sql repo itu, lalu isi Project URL " +
                    "+ anon key di sini. Anon key disimpan terenkripsi " +
                    "di HP ini, tidak pernah ditampilkan utuh. " +
                    "Jangan pakai service role key.",
                "Use your own Supabase project (fnatyx/musetalk-bridge " +
                    "pattern): create the app_data table with that " +
                    "repo's setup.sql, then enter Project URL + anon " +
                    "key here. The anon key is stored encrypted on " +
                    "this phone and never shown in full. Never use " +
                    "the service role key."),
            13f, color = inkSecondary))
        val urlInput = EditText(this).apply {
            setText(store.supabaseUrl)
            hint = "https://xxxx.supabase.co"
            setSingleLine(true)
        }
        layout.addView(urlInput)
        val keyInput = EditText(this).apply {
            hint = s(
                "Anon key (tersimpan: " +
                    (store.loadSecret("__supabase_anon")
                        ?.let { maskSecret(it) }
                        ?: s("belum ada", "none yet")) + ")",
                "Anon key (stored: " +
                    (store.loadSecret("__supabase_anon")
                        ?.let { maskSecret(it) } ?: "none yet") + ")")
            setSingleLine(true)
        }
        layout.addView(keyInput)
        AlertDialog.Builder(this)
            .setTitle("Muse Talk · Supabase")
            .setView(ScrollView(this).apply { addView(layout) })
            .setNegativeButton(s("Batal", "Cancel"), null)
            .setPositiveButton(s("Simpan", "Save")) { _, _ ->
                store.supabaseUrl = urlInput.text.toString().trim()
                    .trimEnd('/')
                val key = keyInput.text.toString().trim()
                if (key.isNotBlank()) {
                    store.saveSecret("__supabase_anon", key)
                }
                toast(s(
                    "Pengaturan Supabase tersimpan.",
                    "Supabase settings saved."))
            }
            .show()
    }

    /** Sinkron ruang tim ke Supabase pengguna (app_data museBridge). */
    private fun syncSupabase(division: String) {
        val base = store.supabaseUrl
        val anon = store.loadSecret("__supabase_anon")
        if (base.isBlank() || anon.isNullOrBlank()) {
            toast(s(
                "Supabase belum diatur. Buka Pengaturan > " +
                    "Muse Talk · Supabase dulu.",
                "Supabase is not set up yet. Open Settings > " +
                    "Muse Talk · Supabase first."))
            supabaseSettingsDialog()
            return
        }
        toast(s("Sinkron Supabase…", "Syncing Supabase…"))
        io.execute {
            var error: String? = null
            try {
                fun request(method: String, path: String,
                            body: String?): Pair<Int, String> {
                    val conn = java.net.URL(base + path)
                        .openConnection() as java.net.HttpURLConnection
                    conn.requestMethod = method
                    conn.connectTimeout = 15_000
                    conn.readTimeout = 15_000
                    conn.setRequestProperty("apikey", anon)
                    conn.setRequestProperty(
                        "Authorization", "Bearer $anon")
                    conn.setRequestProperty(
                        "Content-Type", "application/json")
                    conn.setRequestProperty(
                        "Prefer", "return=representation")
                    if (body != null) {
                        conn.doOutput = true
                        conn.outputStream.use {
                            it.write(body.toByteArray(Charsets.UTF_8))
                        }
                    }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) {
                        conn.inputStream
                    } else conn.errorStream
                    val text = stream?.bufferedReader()?.readText()
                        .orEmpty()
                    conn.disconnect()
                    return code to text
                }
                val (getCode, getBody) = request(
                    "GET",
                    "/rest/v1/app_data?key=eq.museBridge&select=value",
                    null)
                var remote = emptyList<TeamMessage>()
                var exists = false
                if (getCode in 200..299) {
                    val arr = org.json.JSONArray(getBody)
                    if (arr.length() > 0) {
                        exists = true
                        val doc = org.json.JSONObject(
                            arr.getJSONObject(0).optString("value", "{}"))
                        val msgs = doc.optJSONArray("messages")
                            ?: org.json.JSONArray()
                        remote = List(msgs.length()) {
                            TeamMessage.fromJson(msgs.getJSONObject(it))
                        }
                    }
                }
                val merged = mergeTeamMessages(
                    loadTeamMessages(), remote)
                val doc = org.json.JSONObject()
                    .put("seq", merged.size)
                    .put("messages", org.json.JSONArray(
                        merged.map { it.toJson() }))
                val payload = org.json.JSONObject()
                    .put("key", "museBridge")
                    .put("value", doc.toString()).toString()
                val (writeCode, _) = if (exists) {
                    request(
                        "PATCH",
                        "/rest/v1/app_data?key=eq.museBridge", payload)
                } else {
                    request("POST", "/rest/v1/app_data", payload)
                }
                if (writeCode !in 200..299) {
                    error = "HTTP $writeCode"
                } else {
                    saveTeamMessages(merged)
                }
            } catch (e: Exception) {
                error = e.message ?: "gagal"
            }
            mainHandler.post {
                if (error == null) {
                    toast(s(
                        "Sinkron Supabase beres.",
                        "Supabase sync done."))
                    museTalkDialog(division)
                } else {
                    toast(s(
                        "Sinkron Supabase gagal: $error. " +
                            "Data lokal tetap aman.",
                        "Supabase sync failed: $error. " +
                            "Local data is safe."))
                }
            }
        }
    }

    /** Bank API Key: terenkripsi Keystore, tampil hanya masking. */
    private fun apiKeyBankDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        layout.addView(label(
            s(
                "Kunci disimpan terenkripsi (Android Keystore) hanya " +
                    "di HP ini. Nilai utuh tidak pernah ditampilkan " +
                    "atau dicatat log.",
                "Keys are stored encrypted (Android Keystore) only " +
                    "on this phone. Full values are never shown " +
                    "or logged."),
            13f, color = inkSecondary))
        val names = store.secretNames()
            .filter { !it.startsWith("__") }
        if (names.isEmpty()) {
            layout.addView(label(
                s("Belum ada kunci tersimpan.", "No keys stored yet."),
                13f, color = inkSecondary
            ).apply { setPadding(0, dp(12), 0, dp(6)) })
        }
        for (name in names) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, dp(8))
            }
            row.addView(label(
                "$name · " + maskSecret(
                    store.loadSecret(name).orEmpty()),
                14f, bold = true
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(smallButton(s("Salin", "Copy")) {
                val value = store.loadSecret(name).orEmpty()
                val clipboard = getSystemService(
                    android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(
                    android.content.ClipData.newPlainText(name, value))
                toast(s(
                    "Kunci $name disalin (tidak ditampilkan).",
                    "Key $name copied (not shown)."))
            })
            row.addView(smallButton(s("Hapus", "Delete")) {
                store.deleteSecret(name)
                apiKeyBankDialog()
            })
            layout.addView(row)
        }
        val nameInput = EditText(this).apply {
            hint = s("Nama kunci, mis. OpenAI", "Key name, e.g. OpenAI")
            setSingleLine(true)
        }
        layout.addView(nameInput.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(14) }
        })
        val valueInput = EditText(this).apply {
            hint = s("Nilai kunci API", "API key value")
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        layout.addView(valueInput)
        AlertDialog.Builder(this)
            .setTitle("Bank API Key")
            .setView(ScrollView(this).apply { addView(layout) })
            .setNegativeButton(s("Tutup", "Close"), null)
            .setPositiveButton(s("Simpan kunci", "Save key")) { _, _ ->
                val name = nameInput.text.toString().trim()
                val value = valueInput.text.toString().trim()
                if (name.isBlank() || value.isBlank()) {
                    toast(s(
                        "Nama dan nilai kunci wajib diisi.",
                        "Key name and value are required."))
                    return@setPositiveButton
                }
                store.saveSecret(name, value)
                toast(s(
                    "Kunci $name tersimpan terenkripsi.",
                    "Key $name stored encrypted."))
                apiKeyBankDialog()
            }
            .show()
    }

    /** Proxy manual global/per akun (WebView ProxyController). */
    private fun manualProxyDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        layout.addView(label(
            s(
                "Format host:port atau socks5://host:port. Proxy akun " +
                    "aktif menang atas proxy global. Bila VPN WireGuard " +
                    "nyala, jalur VPN yang berlaku dan proxy manual " +
                    "tidak dipakai (fail-closed tidak dilemahkan). " +
                    "Android WebView menerapkan proxy ke semua tab, " +
                    "jadi proxy per akun berlaku saat akun itu aktif.",
                "Format host:port or socks5://host:port. The active " +
                    "account proxy wins over the global one. While the " +
                    "WireGuard VPN is on, the VPN route applies and " +
                    "the manual proxy is not used (fail-closed stays). " +
                    "Android WebView applies a proxy to all tabs, so " +
                    "a per-account proxy applies while it is active."),
            13f, color = inkSecondary))
        val globalInput = EditText(this).apply {
            setText(store.manualProxyGlobal)
            hint = s("Proxy global (kosong = mati)",
                "Global proxy (empty = off)")
            setSingleLine(true)
        }
        layout.addView(globalInput.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(12) }
        })
        val perAccountInputs = mutableListOf<Pair<Account, EditText>>()
        for (account in accounts) {
            val input = EditText(this).apply {
                setText(store.manualProxyFor(account.id))
                hint = s(
                    "Proxy ${account.name} (kosong = ikut global)",
                    "Proxy for ${account.name} (empty = global)")
                setSingleLine(true)
            }
            perAccountInputs.add(account to input)
            layout.addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(s("Proxy manual", "Manual proxy"))
            .setView(ScrollView(this).apply { addView(layout) })
            .setNegativeButton(s("Batal", "Cancel"), null)
            .setPositiveButton(s("Simpan", "Save")) { _, _ ->
                val global = globalInput.text.toString().trim()
                if (global.isNotBlank() &&
                    parseManualProxy(global) == null) {
                    toast(s(
                        "Proxy global tidak valid, format host:port.",
                        "Global proxy invalid, use host:port."))
                    return@setPositiveButton
                }
                for ((account, input) in perAccountInputs) {
                    val value = input.text.toString().trim()
                    if (value.isNotBlank() &&
                        parseManualProxy(value) == null) {
                        toast(s(
                            "Proxy ${account.name} tidak valid.",
                            "Proxy for ${account.name} invalid."))
                        return@setPositiveButton
                    }
                }
                store.manualProxyGlobal = global
                for ((account, input) in perAccountInputs) {
                    store.setManualProxyFor(
                        account.id, input.text.toString().trim())
                }
                applyManualProxy()
                toast(s(
                    "Proxy manual tersimpan dan diterapkan.",
                    "Manual proxy saved and applied."))
            }
            .show()
    }

    private fun applyManualProxy() {
        try {
            if (!androidx.webkit.WebViewFeature.isFeatureSupported(
                    androidx.webkit.WebViewFeature.PROXY_OVERRIDE)) {
                return
            }
            val controller =
                androidx.webkit.ProxyController.getInstance()
            val raw = activeAccountId
                ?.let { store.manualProxyFor(it) }
                ?.ifBlank { null } ?: store.manualProxyGlobal
            val proxy = parseManualProxy(raw)
            if (proxy == null || store.vpnDesiredOn) {
                controller.clearProxyOverride(
                    java.util.concurrent.Executors.newSingleThreadExecutor()
                ) { }
                return
            }
            val config = androidx.webkit.ProxyConfig.Builder()
                .addProxyRule(proxy.rule())
                .build()
            controller.setProxyOverride(
                config,
                java.util.concurrent.Executors.newSingleThreadExecutor()
            ) { }
        } catch (e: Exception) {
            AppLog.log("manual_proxy_failed")
        }
    }

    /**
     * Sync Project: ekspor ringkasan/file konteks dari satu akun,
     * tempel/kirim ke akun lain satu tombol. Batas jujur: yang
     * pindah teks ringkasan, bukan sesi/memori internal provider.
     */
    private fun syncProjectDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        layout.addView(label(
            s(
                "Pindahkan konteks proyek antar akun: tulis/tempel " +
                    "ringkasan proyek, pilih akun tujuan, kirim. " +
                    "Yang pindah teks ringkasan ini saja, bukan sesi " +
                    "login atau memori internal provider.",
                "Move project context between accounts: write/paste " +
                    "the project summary, pick target accounts, send. " +
                    "Only this summary text moves, not login sessions " +
                    "or provider-internal memory."),
            13f, color = inkSecondary))
        val titleInput = EditText(this).apply {
            hint = s("Judul proyek", "Project title")
            setSingleLine(true)
        }
        layout.addView(titleInput.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(12) }
        })
        val bodyInput = EditText(this).apply {
            hint = s(
                "Ringkasan: tujuan, progres, file penting, " +
                    "langkah berikutnya…",
                "Summary: goal, progress, key files, next steps…")
            minLines = 5
        }
        layout.addView(bodyInput)
        layout.addView(smallButton(
            s("Ekspor ringkasan (salin)", "Export summary (copy)")
        ) {
            val packet = syncProjectPacket(
                titleInput.text.toString().trim(),
                bodyInput.text.toString().trim(),
                accounts.firstOrNull { it.id == activeAccountId }
                    ?.name ?: "-")
            val clipboard = getSystemService(
                android.content.ClipboardManager::class.java)
            clipboard?.setPrimaryClip(
                android.content.ClipData.newPlainText(
                    "sync-project", packet))
            toast(s(
                "Ringkasan proyek disalin, siap ditempel di akun lain.",
                "Project summary copied, ready to paste elsewhere."))
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52))
                .apply { topMargin = dp(10) }
        })
        val checks = mutableListOf<Pair<Account, android.widget.CheckBox>>()
        for (account in accounts) {
            val cb = android.widget.CheckBox(this).apply {
                text = (if (account.sleeping) "🔴 " else "🟢 ") +
                    account.name +
                    if (account.sleeping) " (OFF)" else ""
                isChecked = !account.sleeping &&
                    account.id != activeAccountId
                isEnabled = !account.sleeping
            }
            checks.add(account to cb)
            layout.addView(cb)
        }
        AlertDialog.Builder(this)
            .setTitle("Sync Project")
            .setView(ScrollView(this).apply { addView(layout) })
            .setNegativeButton(s("Batal", "Cancel"), null)
            .setPositiveButton(
                s("Kirim ke akun tujuan", "Send to target accounts")
            ) { _, _ ->
                val body = bodyInput.text.toString().trim()
                val targets = checks.filter {
                    it.second.isChecked && !it.first.sleeping
                }.map { it.first }
                if (body.isBlank() || targets.isEmpty()) {
                    toast(s(
                        "Ringkasan kosong atau tidak ada akun tujuan ON.",
                        "Empty summary or no ON target account."))
                    return@setPositiveButton
                }
                val packet = syncProjectPacket(
                    titleInput.text.toString().trim(), body,
                    accounts.firstOrNull { it.id == activeAccountId }
                        ?.name ?: "-")
                val runId = System.currentTimeMillis()
                val jobs = targets.map {
                    SendJob(it, packet, "sync-$runId-${it.id}", false)
                }
                startSendQueue(jobs) { hasil ->
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Sync Project")
                        .setMessage(hasil.joinToString("\n"))
                        .setPositiveButton(s("Tutup", "Close"), null)
                        .show()
                }
            }
            .show()
    }

    private fun switchAccount(id: String) {
        // Akun OFF tidak dibuka dari jalur mana pun (kartu, popup,
        // shortcut, notifikasi): nyalakan switch-nya dulu di
        // dashboard. WebView-nya memang tidak ada (hemat RAM).
        val target = accounts.firstOrNull { it.id == id }
        if (target?.sleeping == true) {
            toast(s(
                "${target.name} OFF. Nyalakan switch-nya di " +
                    "dashboard kategori Off dulu.",
                "${target.name} is OFF. Turn its switch on in " +
                    "the dashboard Off category first."))
            openDashboard()
            return
        }
        closeDashboard()
        store.setUnreadCount(id, 0)
        applyManualProxy()
        if (id == activeAccountId) { renderAccounts(); return }
        activeAccountId = id
        store.saveAccounts(accounts)
        touchAccount(id, null)
        store.activeAccountId = id
        renderAccounts()
        showAccount(id, loadHome = !vpnState.blocked)
        activeWebView()?.let { maybeAutofillEmail(it, id) }
    }

    private fun showAccount(id: String, loadHome: Boolean) {
        val account = accounts.firstOrNull { it.id == id }
        if (account?.sleeping == true) {
            // Akun tidur: jangan buat WebView (hemat RAM), tampilkan
            // placeholder. Sesi profil tetap tersimpan di perangkat.
            for ((_, other) in webViews) {
                (other.parent as? ViewGroup)?.removeView(other)
            }
            showSleepingPlaceholder(account)
            blockedOverlay.bringToFront()
            return
        }
        hideSleepingPlaceholder()
        val web = webViews.getOrPut(id) { createWebView(id) }
        // Ganti akun tidak mematikan auto approve: flag setting
        // yang sama di-push ke WebView akun tujuan.
        pushAutoApproveFlags(web)
        // Lepas semua WebView lain dari container; objeknya tetap hidup
        // (sesi + halaman background tidak hilang).
        for ((otherId, other) in webViews) {
            if (otherId != id && other.parent != null) {
                (other.parent as? ViewGroup)?.removeView(other)
            }
        }
        if (web.parent == null) {
            webContainer.addView(
                web, 0,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        blockedOverlay.bringToFront()
        if (loadHome && !testNoHome && web.url == null) web.loadUrl(homeUrlFor(id))
    }

    /**
     * Tidurkan akun: WebView dimatikan (RAM bebas), sesi/cookie profil
     * tetap tersimpan sehingga bangun tidak perlu login ulang selama
     * sesi server masih valid. VPN global + isolasi tidak berubah.
     */
    /**
     * Switch ON/OFF kartu dashboard. OFF memakai state sleeping
     * persisten yang sama: WebView dihancurkan, keluar dari
     * refresh/sync latar + watcher/notifikasi, sesi/cookie/cache
     * profil tidak dihapus, kategori asal tetap disimpan. ON
     * hanya menandai akun hidup lagi; WebView dibuat malas saat
     * akun dibuka, jadi menyalakan tidak langsung makan RAM.
     */
    private fun setAccountOnOff(account: Account, on: Boolean) {
        if (on) {
            if (!account.sleeping) return
            val wasAllOff = allAccountsOff()
            account.sleeping = false
            store.saveAccounts(accounts)
            AppLog.log("account_on")
            if (wasAllOff) resumeAfterAllOff()
            renderAccounts()
            toast(s(
                "${account.name} ON, balik ke kategori " +
                    account.category.trim().ifBlank { "Tanpa kategori" } +
                    ". Ketuk kartunya untuk membuka.",
                "${account.name} is ON, back in category " +
                    account.category.trim().ifBlank { "No category" } +
                    ". Tap its card to open it."))
        } else {
            sleepAccount(account)
        }
    }

    private fun sleepAccount(account: Account) {
        if (account.sleeping) return
        account.sleeping = true
        store.saveAccounts(accounts)
        // Keluar dari antrean latar: refresh + sync tidak boleh
        // membuat WebView akun OFF lagi.
        bgRefreshQueue.removeAll { it == account.id }
        if (bgRefreshAccountId == account.id) {
            finishBackgroundRefresh(account.id)
        }
        syncQueue.removeAll { it == account.id }
        if (syncCurrentId == account.id) {
            finishSyncAccount(account.id, count = false)
        }
        webViews.remove(account.id)?.let { web ->
            (web.parent as? ViewGroup)?.removeView(web)
            web.stopLoading()
            web.destroy()
        }
        // Popup (login/tautan) milik akun aktif ikut ditutup:
        // tidak ada WebView akun OFF yang tertinggal hidup.
        if (account.id == activeAccountId) closePopup()
        isolationHandlers.keys.removeAll { it !in webViews.values }
        downloadNameHandlers.keys.removeAll { it !in webViews.values }
        AppLog.log("account_slept")
        toast(
            s(
                "${account.name} OFF. WebView dimatikan hemat RAM; " +
                    "sesi tetap tersimpan, akun tampil di kategori Off.",
                "${account.name} is OFF. Its WebView is destroyed " +
                    "to save RAM; the session stays saved and the " +
                    "account shows in the Off category."
            )
        )
        if (allAccountsOff()) shutdownAllOff()
        if (account.id == activeAccountId) {
            // Akun aktif dimatikan: pindah aman ke dashboard,
            // tanpa crash dan tanpa logout. activeAccountId
            // tetap menunjuk akun ini sampai akun ON lain dibuka.
            hideSleepingPlaceholder()
            openDashboard()
        } else {
            renderAccounts()
        }
    }

    /**
     * Akun terakhir dimatikan: SEMUA aktivitas berhenti, termasuk
     * deteksi internet/IP. Monitor VPN berhenti, tunnel WireGuard
     * dimatikan (tunnel hanya mencakup package ini dan hanya
     * melayani akun-akunnya; tidak ada akun ON yang memakainya),
     * watcher latar + cek pembaruan berkala dibatalkan, antrean
     * refresh/sync dikosongkan. Keinginan VPN (vpnDesiredOn) tetap
     * tersimpan: disambung lagi saat akun pertama di-ON-kan.
     * Sesi/cookie/cache profil tidak disentuh.
     */
    private fun shutdownAllOff() {
        stopMonitor()
        cancelVpnReconnect(resetAttempt = true)
        WatchService.stop(this)
        UpdateWorker.cancel(this)
        bgRefreshQueue.clear()
        syncQueue.clear()
        dispatch(VpnEvent.GoDirect(null))
        renderState()
        io.execute {
            intentionalStop = true
            tunnelManager.stop()
            intentionalStop = false
        }
        AppLog.log("all_accounts_off_network_stopped")
    }

    /**
     * Akun pertama di-ON-kan sesudah semua OFF: hidupkan lagi yang
     * tadi dimatikan shutdownAllOff. VPN disambung ulang bila
     * memang diinginkan sebelum semua OFF (fail-closed: status
     * CONNECTING memblokir muatan sampai terverifikasi); bila VPN
     * tidak diinginkan, IP asli dideteksi lagi untuk tampilan.
     */
    private fun resumeAfterAllOff() {
        if (store.updateNotifyEnabled) UpdateWorker.schedule(this)
        val selected = profiles.firstOrNull { it.id == store.selectedProfileId }
        if (store.vpnDesiredOn && selected != null &&
            vpnState.status == VpnStatus.DIRECT
        ) {
            requestConnect(selected)
        } else if (!store.vpnDesiredOn) {
            refreshDirectIp()
        }
        maybeAutoUpdateCheck()
    }

    /** Bangunkan akun tidur: WebView dibuat lagi, sesi profil dipakai. */
    private fun wakeAccount(account: Account) {
        if (!account.sleeping) return
        val wasAllOff = allAccountsOff()
        account.sleeping = false
        store.saveAccounts(accounts)
        AppLog.log("account_woken")
        if (wasAllOff) resumeAfterAllOff()
        activeAccountId = account.id
        store.activeAccountId = account.id
        touchAccount(account.id, null)
        renderAccounts()
        showAccount(account.id, loadHome = !vpnState.blocked)
        toast(
            s(
                "Akun ${account.name} dibangunkan.",
                "Account ${account.name} is awake."
            )
        )
    }

    private fun showSleepingPlaceholder(account: Account) {
        hideSleepingPlaceholder()
        val placeholder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(canvas)
            setPadding(dp(28), dp(28), dp(28), dp(28))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        placeholder.addView(
            label(
                s(
                    "Akun ${account.name} sedang tidur",
                    "Account ${account.name} is sleeping"
                ),
                20f, bold = true
            ).apply { gravity = Gravity.CENTER }
        )
        placeholder.addView(
            label(
                s(
                    "WebView dimatikan untuk hemat RAM. Sesi tetap " +
                        "tersimpan; bangunkan untuk lanjut tanpa login " +
                        "ulang selama sesi masih valid.",
                    "Its WebView is off to save RAM. The session stays " +
                        "saved; wake it to continue without signing in " +
                        "again while the session is still valid."
                ),
                14f, color = inkSecondary
            ).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, dp(18))
            }
        )
        placeholder.addView(smallButton(s("Bangunkan akun", "Wake account")) {
            wakeAccount(account)
        })
        sleepingPlaceholder = placeholder
        webContainer.addView(placeholder)
    }

    private fun hideSleepingPlaceholder() {
        sleepingPlaceholder?.let { (it.parent as? ViewGroup)?.removeView(it) }
        sleepingPlaceholder = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(accountId: String): WebView {
        val web = WebView(this)
        // Profil HARUS dipasang sebelum API lain menyentuh WebView ini.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            WebViewCompat.setProfile(web, profileName(accountId))
            val profile = ProfileStore.getInstance().getOrCreateProfile(profileName(accountId))
            profile.cookieManager.setAcceptCookie(true)
            profile.cookieManager.setAcceptThirdPartyCookies(web, true)
        } else {
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        }
        configureWebView(web, accountId)
        injectStoredCookies(accountId)
        return web
    }

    /**
     * Suntikkan cookie sesi impor tersimpan ke profil WebView akun ini
     * saja. Nilai cookie tidak pernah ditampilkan/dilog.
     */
    private fun injectStoredCookies(accountId: String) {
        val cookies = store.loadAccountCookies(accountId)
        if (cookies.isEmpty()) return
        try {
            val manager = if (WebViewFeature.isFeatureSupported(
                    WebViewFeature.MULTI_PROFILE
                )
            ) {
                ProfileStore.getInstance()
                    .getOrCreateProfile(profileName(accountId)).cookieManager
            } else {
                CookieManager.getInstance()
            }
            for (cookie in cookies) {
                manager.setCookie(
                    "https://${cookie.domain}", cookieHeaderValue(cookie)
                )
            }
            manager.flush()
        } catch (e: Exception) {
            AppLog.log("cookie_inject_failed")
        }
    }

    /** Catat terakhir aktif + kategori sesi akun (tanpa URL/query). */
    private fun touchAccount(accountId: String, url: String?) {
        val account = accounts.firstOrNull { it.id == accountId } ?: return
        val now = System.currentTimeMillis()
        var changed = false
        if (now - account.lastActiveMs >= 60_000L) {
            account.lastActiveMs = now
            changed = true
        }
        if (url != null) {
            val uri = Uri.parse(url)
            val status = sessionStatusForUrl(uri.host, uri.path)
            if (status != SessionStatus.NOT_OPENED &&
                status != account.sessionStatus
            ) {
                account.sessionStatus = status
                changed = true
            }
        }
        if (changed) {
            store.saveAccounts(accounts)
            // Status kecil di baris akun harus ikut berubah.
            if (::accountArea.isInitialized) {
                renderAccounts()
            }
        }
    }

    /**
     * Bukti status login dari halaman itu sendiri: hanya boolean
     * keberadaan form login / kotak chat yang dihitung di dalam
     * halaman (tidak ada teks/email/isi chat yang keluar). Beranda
     * muse.ai yang menampilkan form login = "Belum login", bukan
     * "Sudah login" seperti bug lama. SPA dirender belakangan,
     * jadi probe diulang beberapa kali dengan jeda.
     */
    private fun probeSessionStatus(web: WebView, accountId: String) {
        if (vpnState.blocked) return
        val host = web.url?.let { Uri.parse(it).host } ?: return
        if (!isInAppHost(host)) return
        val script = """
            (function(){try{
              // Form login Muse: field "Mobile number or email"
              // (bukan type=email), jadi placeholder/autocomplete
              // ikut dibaca. Tetap boolean saja yang keluar.
              var email=!!document.querySelector(
                'input[type="email"],input[autocomplete="username"],' +
                'input[autocomplete="email"],input[autocomplete="tel"],' +
                'input[name*="email" i],input[placeholder*="email" i],' +
                'input[placeholder*="mobile" i]');
              var pw=!!document.querySelector('input[type="password"]');
              var composer=!!document.querySelector(
                'textarea,[contenteditable="true"]');
              var signin=false;
              var els=document.querySelectorAll('button,a,[role="button"]');
              for(var i=0;i<els.length&&i<200;i++){
                var tx=(els[i].innerText||els[i].textContent||'')
                  .trim().toLowerCase();
                if(tx==='sign in'||tx==='log in'||tx==='login'||tx==='masuk'||
                   tx.indexOf('continue with')===0){signin=true;break;}
              }
              if(!signin){
                var body=(document.body&&document.body.innerText||'')
                  .slice(0,3000).toLowerCase();
                signin=body.indexOf('log in or create an account')>=0||
                  body.indexOf('sign in to continue')>=0||
                  body.indexOf('masuk ke akun')>=0;
              }
              return [email?1:0,pw?1:0,signin?1:0,composer?1:0].join(',');
            }catch(e){return ''}})()
        """.trimIndent()
        web.evaluateJavascript(script) { raw ->
            val parts = raw?.trim('"')?.split(",") ?: return@evaluateJavascript
            if (parts.size != 4) return@evaluateJavascript
            val signals = PageSignals(
                hasEmailInput = parts[0] == "1",
                hasPasswordInput = parts[1] == "1",
                hasSignInAction = parts[2] == "1",
                hasChatComposer = parts[3] == "1"
            )
            val uri = web.url?.let { Uri.parse(it) }
            val status = sessionStatusForPage(uri?.host, uri?.path, signals)
            // Hanya bukti kuat yang mengubah status; "belum
            // diketahui" tidak menimpa bukti sebelumnya.
            if (status != SessionStatus.LOGIN_PAGE &&
                status != SessionStatus.MUSE_LOADED
            ) {
                return@evaluateJavascript
            }
            val account = accounts.firstOrNull { it.id == accountId }
                ?: return@evaluateJavascript
            if (account.sessionStatus != status) {
                account.sessionStatus = status
                store.saveAccounts(accounts)
                if (::accountArea.isInitialized) renderAccounts()
            }
        }
    }


    /**
     * Tekan lama foto/video di halaman Muse -> menu Simpan /
     * Simpan & bagikan. Tanpa ini user awam tidak punya cara
     * menyimpan media yang tidak punya tombol download.
     */
    private fun installMediaLongPress(web: WebView, accountId: String) {
        web.setOnLongClickListener {
            val hit = web.hitTestResult
            val url = hit.extra
            val isMedia = hit.type == WebView.HitTestResult.IMAGE_TYPE ||
                hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE ||
                hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE
            if (!isMedia || url.isNullOrEmpty()) {
                return@setOnLongClickListener false
            }
            val looksMedia = url.startsWith("blob:") ||
                url.startsWith("data:image") ||
                url.startsWith("data:video") ||
                Regex("(?i)\\.(png|jpe?g|gif|webp|avif|heic|mp4|webm|mov|m4v)(\\?|#|$)").containsMatchIn(url) ||
                hit.type != WebView.HitTestResult.SRC_ANCHOR_TYPE
            if (!looksMedia) return@setOnLongClickListener false
            mediaSaveDialog(accountId, url)
            true
        }
    }

    private fun mediaSaveDialog(accountId: String, url: String) {
        val choices = listOf(
            s("Simpan ke HP", "Save to phone"),
            s("Simpan lalu bagikan…", "Save, then share…")
        )
        choiceDialog(
            title = s("Foto/video ini", "This photo/video"),
            message = s(
                "Foto tersimpan ke Galeri (Pictures/Muse Deck), " +
                    "video ke Galeri (Movies/Muse Deck). Bagikan " +
                    "membuka pilihan aplikasi (Drive, WhatsApp, dll) " +
                    "sesudah file tersimpan.",
                "Photos are saved to the Gallery " +
                    "(Pictures/Muse Deck), videos to the Gallery " +
                    "(Movies/Muse Deck). Share opens the app " +
                    "picker (Drive, WhatsApp, …) once the file " +
                    "is saved."
            ),
            choices = choices,
            negativeLabel = s("Batal", "Cancel")
        ) { which ->
            shareNextDownload = which == 1
            startMediaDownload(accountId, url)
        }
    }

    private fun startMediaDownload(accountId: String, url: String) {
        val suggested = URLUtil.guessFileName(url, null, null)
        when (downloadRoute(url)) {
            DownloadRoute.BLOB ->
                startBlobDownload(accountId, url, suggested, null)
            DownloadRoute.DATA ->
                startDataDownload(url, suggested, null)
            DownloadRoute.HTTP -> {
                if (vpnState.blocked) {
                    shareNextDownload = false
                    toast(s(
                        "Download ditahan: VPN belum terbukti " +
                            "tersambung (fail-closed).",
                        "Download held: the VPN is not proven " +
                            "connected yet (fail-closed)."
                    ))
                    return
                }
                startHttpDownload(
                    accountId, url,
                    activeWebView()?.settings?.userAgentString,
                    suggested, null
                )
            }
            else -> {
                shareNextDownload = false
                toast(s(
                    "Media jenis ini belum bisa disimpan.",
                    "This kind of media cannot be saved yet."
                ))
            }
        }
    }

    private fun openDownload(uriText: String?, mime: String?) {
        if (uriText.isNullOrEmpty()) {
            toast(s("File tidak ditemukan lagi.",
                "That file can no longer be found."))
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(uriText),
                    mime ?: "*/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (e: Exception) {
            toast(s(
                "Tidak ada aplikasi untuk membuka file ini. " +
                    "Coba Bagikan ke aplikasi lain.",
                "No app can open this file. Try sharing it " +
                    "to another app."
            ))
        }
    }

    private fun shareDownload(
        uriText: String?, mime: String?, fileName: String
    ) {
        if (uriText.isNullOrEmpty()) {
            toast(s("File tidak ditemukan lagi.",
                "That file can no longer be found."))
            return
        }
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime ?: "*/*"
                putExtra(Intent.EXTRA_STREAM, Uri.parse(uriText))
                putExtra(Intent.EXTRA_TITLE, fileName)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(
                intent, s("Bagikan file", "Share file")))
        } catch (e: Exception) {
            toast(s("Tidak bisa membagikan file ini.",
                "Could not share this file."))
        }
    }

    private fun profileName(accountId: String): String = "account-$accountId"

    private fun installDownloadNameCapture(web: WebView) {
        if (!WebViewFeature.isFeatureSupported(
                WebViewFeature.DOCUMENT_START_SCRIPT
            )
        ) {
            return
        }
        downloadNameHandlers.remove(web)?.remove()
        downloadNameHandlers[web] = WebViewCompat
            .addDocumentStartJavaScript(
                web, DOWNLOAD_NAME_CAPTURE_SCRIPT, setOf("*")
            )
    }

    /**
     * Watchdog pratinjau browser: probe teks loading preview di
     * halaman akun aktif tiap 5 detik. Loading >15 detik = banner
     * jalan-keluar tampil; preview sehat/selesai = banner sembunyi
     * dan timer reset. Probe hanya membaca teks yang terlihat,
     * tidak menyentuh isi chat.
     */
    private fun startPreviewWatchdog() {
        if (previewWatchdogStarted) return
        previewWatchdogStarted = true
        val probe = object : Runnable {
            override fun run() {
                mainHandler.postDelayed(this, 5_000L)
                val web = activeWebView()
                if (web == null || dashboardOpen || vpnState.blocked ||
                    !appInForeground
                ) {
                    previewLoadingSinceMs = 0L
                    previewStuckBanner?.visibility = View.GONE
                    return
                }
                // Probe v1.2.2: kenali pill "Memuat tugas browser"
                // (regresi screenshot 2026-12-26, probe lama tidak
                // mengenalnya sehingga banner tidak pernah tampil)
                // dan periksa stream video/canvas benar-benar
                // tampil. Hasil "loading,stream" masing-masing 0/1.
                web.evaluateJavascript(
                    "(function(){try{" +
                        "var t=(document.body&&" +
                        "document.body.innerText||'');" +
                        "var loading=/memuat tugas browser|" +
                        "loading browser task|" +
                        "menyiapkan pratinjau browser|" +
                        "preparing browser preview|" +
                        "memuat pratinjau|loading preview|" +
                        "menghubungkan\\.\\.\\.|connecting\\.\\.\\." +
                        "/i.test(t)?1:0;" +
                        "var stream=0;" +
                        "var vs=document.querySelectorAll('video');" +
                        "for(var i=0;i<vs.length;i++){var v=vs[i];" +
                        "var r=v.getBoundingClientRect();" +
                        "if(v.readyState>=2&&v.videoWidth>0&&" +
                        "r.width>200&&r.height>200){stream=1;break;}}" +
                        "if(!stream){var cs=document.querySelectorAll" +
                        "('canvas');" +
                        "for(var j=0;j<cs.length;j++){var c=cs[j];" +
                        "var cr=c.getBoundingClientRect();" +
                        "if(cr.width>200&&cr.height>200&&" +
                        "c.width>0&&c.height>0){stream=1;break;}}}" +
                        "return loading+','+stream;" +
                        "}catch(e){return '0,0';}})()"
                ) { hasil ->
                    val bersih = hasil?.trim('"') ?: "0,0"
                    val bagian = bersih.split(",")
                    val loading = bagian.getOrNull(0) == "1"
                    val stream = bagian.getOrNull(1) == "1"
                    when (previewDecision(
                        loading, stream, previewLoadingSinceMs,
                        System.currentTimeMillis()
                    )) {
                        PreviewAction.HIDE -> {
                            previewLoadingSinceMs = 0L
                            previewStuckBanner?.visibility = View.GONE
                        }
                        PreviewAction.START_TIMER ->
                            previewLoadingSinceMs =
                                System.currentTimeMillis()
                        PreviewAction.WAIT -> Unit
                        PreviewAction.SHOW_BANNER ->
                            previewStuckBanner?.visibility = View.VISIBLE
                    }
                }
            }
        }
        mainHandler.postDelayed(probe, 5_000L)
    }

    /** Muat ulang preview macet: klik tombol coba-lagi halaman
     *  bila ada, selain itu muat ulang halaman akun ini. */
    private fun reloadStuckPreview() {
        val web = activeWebView() ?: return
        previewLoadingSinceMs = 0L
        previewStuckBanner?.visibility = View.GONE
        if (vpnState.blocked) return
        web.evaluateJavascript(
            "(function(){try{var bs=document.querySelectorAll(" +
                "'button,[role=\"button\"]');" +
                "for(var i=0;i<bs.length;i++){var tx=(bs[i].innerText||" +
                "bs[i].getAttribute('aria-label')||'').trim();" +
                "if(/^(muat ulang( pratinjau| preview)?|coba lagi|" +
                "retry|reload( preview)?|refresh)$/i" +
                ".test(tx)){bs[i].click();return 'clicked';}}" +
                "return 'none';}catch(e){return 'none';}})()"
        ) { hasil ->
            if (hasil != "\"clicked\"") web.reload()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(
        web: WebView,
        accountId: String,
        isPopup: Boolean = false
    ) {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = true
            // Pratinjau browser Muse bisa memuat iframe/stream
            // http/ws di dalam halaman https; NEVER_ALLOW membuat
            // preview mentok loading selamanya. COMPATIBILITY =
            // perilaku Chrome biasa (yang berbahaya tetap diblokir
            // WebView), fail-closed VPN tidak berubah.
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // Preview adalah video/canvas WebRTC: jangan sampai
            // gambar/stream ditahan setting, renderer akun aktif
            // jangan diturunkan prioritasnya sampai stream macet.
            loadsImagesAutomatically = true
            blockNetworkImage = false
            blockNetworkLoads = false
            cacheMode = WebSettings.LOAD_DEFAULT
            setGeolocationEnabled(false)
            safeBrowsingEnabled = true
            // Hilangkan token "; wv" supaya login tidak ditolak sebagai webview.
            userAgentString = userAgentString.replace("; wv", "")
            setSupportZoom(true)
            builtInZoomControls = false
            displayZoomControls = false
        }
        // Stream preview WebRTC/canvas butuh akselerasi hardware;
        // layer software membuat frame tidak pernah tampil di
        // sebagian HP (preview terlihat loading terus).
        web.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        web.setRendererPriorityPolicy(
            WebView.RENDERER_PRIORITY_IMPORTANT, false
        )
        if (night && WebViewFeature.isFeatureSupported(
                WebViewFeature.ALGORITHMIC_DARKENING
            )
        ) {
            androidx.webkit.WebSettingsCompat.setAlgorithmicDarkeningAllowed(web.settings, true)
        }
        web.webViewClient = DeckWebViewClient(accountId, isPopup)
        web.webChromeClient = DeckWebChromeClient(accountId)
        web.setDownloadListener(DeckDownloadListener(accountId))
        // Blob downloads stream at click time into a temp file;
        // they only land in Downloads after the listener above
        // confirms the same URL for this account.
        web.addJavascriptInterface(
            BlobDownloadBridge(accountId), "MuseDeckDownload"
        )
        web.addJavascriptInterface(SwitcherBridge(accountId), "MuseAndroid")
        web.addJavascriptInterface(SwitcherBridge(accountId), "MuseAndroidBridge")
        installDownloadNameCapture(web)
        installMediaLongPress(web, accountId)
        applyIsolation(web)
    }

    // ---------------- Privacy isolation + tes kebocoran ----------------

    private fun currentEffectiveIsolation(): EffectiveIsolation {
        val selected = profiles.firstOrNull { it.id == store.selectedProfileId }
            ?: profiles.firstOrNull()
        return effectiveIsolation(
            store.isolation,
            vpnDesired = vpnState.vpnDesired,
            profileName = vpnState.profileName ?: selected?.name,
            endpoint = selected?.endpoint
        )
    }

    private fun applyIsolation(web: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        val script = isolationScript(currentEffectiveIsolation()) +
            ExternalLinks.initScript
        lastIsolationScript = script
        isolationHandlers.remove(web)?.remove()
        isolationHandlers[web] =
            WebViewCompat.addDocumentStartJavaScript(web, script, setOf("*"))
    }

    /** Pasang ulang script bila nilai efektif berubah; reload bila perlu. */
    private fun refreshIsolation(reload: Boolean = false) {
        val script = isolationScript(currentEffectiveIsolation()) +
            ExternalLinks.initScript
        if (script == lastIsolationScript && !reload) return
        for (web in webViews.values) applyIsolation(web)
        popupWebView?.let { applyIsolation(it) }
        if (reload && !vpnState.blocked) activeWebView()?.reload()
    }

    /**
     * Dialog pesan + pilihan. AlertDialog.setMessage + setItems tidak
     * bisa digabung (item-nya disembunyikan Android, dialog jadi jalan
     * buntu) — terbukti di screenshot emulator. Jadi pesan dan tombol
     * pilihan dibangun sebagai custom view.
     */
    private fun choiceDialog(
        title: String,
        message: String,
        choices: List<String>,
        negativeLabel: String?,
        onCancel: (() -> Unit)? = null,
        onChoice: (Int) -> Unit
    ): AlertDialog {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        container.addView(label(message, 15f, color = inkSecondary))
        lateinit var dialog: AlertDialog
        choices.forEachIndexed { index, text ->
            val button = smallButton(text).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(10), dp(16), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
                setOnClickListener {
                    dialog.dismiss()
                    onChoice(index)
                }
            }
            container.addView(button)
        }
        val scroll = ScrollView(this).apply { addView(container) }
        val builder = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(scroll)
        if (negativeLabel != null) {
            builder.setNegativeButton(negativeLabel) { _, _ -> onCancel?.invoke() }
        }
        if (onCancel != null) builder.setOnCancelListener { onCancel() }
        dialog = builder.show()
        return dialog
    }

    private fun privacyDialog() {
        val settings = store.isolation
        val eff = currentEffectiveIsolation()
        val savedCount = store.listMediaDecisions().size
        val systemWord = s("sistem", "system")
        val items = arrayOf(
            s("Timezone halaman (privasi)", "Page timezone (privacy)") +
                ": ${settings.tzMode.name.lowercase()}" +
                (eff.timeZone?.let { " → $it" } ?: " → $systemWord"),
            s("Bahasa halaman (privasi)", "Page language (privacy)") +
                ": ${settings.langMode.name.lowercase()}" +
                (eff.language?.let { " → $it" } ?: " → $systemWord"),
            s("Lokasi GPS: diblokir", "GPS location: blocked"),
            s("WebRTC: diblokir, kecuali pratinjau browser Muse",
                    "WebRTC: blocked, except Muse browser preview"),
            s(
                "Mikrofon/kamera: tanya dulu, hanya muse.ai",
                "Microphone/camera: ask first, muse.ai only"
            ),
            s(
                "Izin mikrofon/kamera tersimpan ($savedCount)",
                "Saved microphone/camera permissions ($savedCount)"
            )
        )
        choiceDialog(
            title = s("Privasi / isolasi", "Privacy / isolation"),
            message = s(
                "Timezone/bahasa halaman mengikuti profil VPN (Auto). " +
                    "Ini yang dilihat website, terpisah dari bahasa tampilan " +
                    "aplikasi (Akun, lalu Pengaturan, lalu Bahasa). Timezone tersimpan di akun " +
                    "Muse diubah di settings akun. Mikrofon/kamera hanya " +
                    "setelah dialog izin per akun; WebRTC tetap diblokir kecuali pratinjau browser Muse (kandidat IP lokal disaring saat VPN).",
                "Page timezone/language follow the VPN profile (Auto). " +
                    "This is what websites see, separate from the app display " +
                    "language (Home, then Settings, then Language). The timezone saved in your " +
                    "Muse account is changed in account settings. " +
                    "Microphone/camera only after the per-account permission " +
                    "dialog; WebRTC stays blocked except Muse browser preview (local IP candidates filtered on VPN)."
            ),
            choices = items.toList(),
            negativeLabel = s("Tutup", "Close")
        ) { which ->
            when (which) {
                0 -> isolationModeDialog(isTimezone = true)
                1 -> isolationModeDialog(isTimezone = false)
                4 -> toast(
                        s(
                            "Mikrofon/kamera hanya dibuka setelah dialog izin " +
                                "per akun disetujui, dan hanya untuk muse.ai.",
                            "Microphone/camera only open after the per-account " +
                                "permission dialog is approved, and only for muse.ai."
                        )
                    )
                5 -> mediaDecisionsDialog()
                else -> toast(s("Selalu diblokir demi keamanan.", "Always blocked for safety."))
            }
        }
    }

    /** Daftar izin mic/kamera tersimpan; ketuk untuk cabut/ubah. */
    private fun mediaDecisionsDialog() {
        val entries = store.listMediaDecisions()
        if (entries.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(
                    s(
                        "Izin mikrofon/kamera tersimpan",
                        "Saved microphone/camera permissions"
                    )
                )
                .setMessage(
                    s(
                        "Belum ada izin tersimpan. Saat muse.ai meminta " +
                            "mikrofon/kamera, Muse Deck bertanya dulu: " +
                            "izinkan sekali, selalu izinkan untuk akun ini, " +
                            "atau blokir.",
                        "No saved permissions yet. When muse.ai asks for the " +
                            "microphone/camera, Muse Deck asks first: allow " +
                            "once, always allow for this account, or block."
                    )
                )
                .setPositiveButton(s("Tutup", "Close"), null)
                .show()
            return
        }
        val labels = entries.map { entry ->
            val accountName = accounts.firstOrNull { it.id == entry.accountId }?.name
                ?: s("Akun terhapus", "Deleted account")
            val decision = if (entry.decision == StoredMediaDecision.ALWAYS) {
                s("selalu izinkan", "always allowed")
            } else {
                s("diblokir", "blocked")
            }
            "$accountName · ${entry.host} · ${mediaKindLabel(entry.kind)}: $decision"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(
                s(
                    "Izin mikrofon/kamera tersimpan",
                    "Saved microphone/camera permissions"
                )
            )
            .setItems(labels) { _, which -> mediaDecisionActionsDialog(entries[which]) }
            .setNegativeButton(s("Tutup", "Close"), null)
            .show()
    }

    private fun mediaDecisionActionsDialog(entry: MediaPermissionEntry) {
        val accountName = accounts.firstOrNull { it.id == entry.accountId }?.name
            ?: s("Akun terhapus", "Deleted account")
        val flipLabel = if (entry.decision == StoredMediaDecision.ALWAYS) {
            s("Ubah jadi blokir", "Change to blocked")
        } else {
            s("Ubah jadi selalu izinkan", "Change to always allowed")
        }
        choiceDialog(
            title = "${mediaKindLabel(entry.kind)} — $accountName",
            message = s(
                "${entry.host} untuk akun ini: ",
                "${entry.host} for this account: "
            ) + if (entry.decision == StoredMediaDecision.ALWAYS) {
                s("selalu izinkan.", "always allowed.")
            } else {
                s("diblokir.", "blocked.")
            },
            choices = listOf(
                s("Cabut izin (tanya lagi nanti)", "Revoke permission (ask again later)"),
                flipLabel
            ),
            negativeLabel = s("Batal", "Cancel")
        ) { which ->
            when (which) {
                0 -> {
                    store.clearMediaDecision(entry.accountId, entry.host, entry.kind)
                    toast(
                        s(
                            "Izin ${mediaKindLabel(entry.kind).lowercase()} dicabut. " +
                                "Nanti ditanya lagi.",
                            "${mediaKindLabel(entry.kind)} permission revoked. " +
                                "You will be asked again later."
                        )
                    )
                }
                1 -> {
                    val flipped = if (entry.decision == StoredMediaDecision.ALWAYS) {
                        StoredMediaDecision.BLOCKED
                    } else {
                        StoredMediaDecision.ALWAYS
                    }
                    store.saveMediaDecision(
                        entry.accountId, entry.host, entry.kind, flipped
                    )
                    toast(
                        s(
                            "Izin ${mediaKindLabel(entry.kind).lowercase()} diubah.",
                            "${mediaKindLabel(entry.kind)} permission changed."
                        )
                    )
                }
            }
            mediaDecisionsDialog()
        }
    }

    private fun isolationModeDialog(isTimezone: Boolean) {
        val labels = arrayOf(
            s(
                "Auto — ikuti profil VPN (tidak pernah nilai asli HP)",
                "Auto — follow the VPN profile (never real phone values)"
            ),
            s("Custom — pilih sendiri", "Custom — choose yourself"),
            s(
                "System — nilai asli HP (hati-hati, bisa bocor)",
                "System — real phone values (careful, can leak)"
            )
        )
        AlertDialog.Builder(this)
            .setTitle(
                if (isTimezone) {
                    s("Timezone halaman (privasi)", "Page timezone (privacy)")
                } else {
                    s("Bahasa halaman (privasi)", "Page language (privacy)")
                }
            )
            .setItems(labels) { _, which ->
                val mode = IsolationMode.entries[which]
                if (mode == IsolationMode.CUSTOM) {
                    val options =
                        if (isTimezone) COMMON_TIMEZONES else COMMON_LANGUAGES
                    AlertDialog.Builder(this)
                        .setTitle(
                            if (isTimezone) {
                                s("Pilih timezone", "Choose timezone")
                            } else {
                                s("Pilih bahasa halaman", "Choose page language")
                            }
                        )
                        .setItems(options.toTypedArray()) { _, idx ->
                            saveIsolation(isTimezone, mode, options[idx])
                        }
                        .setNegativeButton(s("Batal", "Cancel"), null)
                        .show()
                } else {
                    saveIsolation(isTimezone, mode, null)
                }
            }
            .setNegativeButton(s("Batal", "Cancel"), null)
            .show()
    }

    private fun saveIsolation(isTimezone: Boolean, mode: IsolationMode, custom: String?) {
        val s = store.isolation
        store.isolation = if (isTimezone) {
            s.copy(tzMode = mode, tzCustom = custom ?: s.tzCustom)
        } else {
            s.copy(langMode = mode, langCustom = custom ?: s.langCustom)
        }
        refreshIsolation(reload = true)
        val eff = currentEffectiveIsolation()
        toast(
            s(
                "Isolasi diperbarui: timezone halaman ${eff.timeZone ?: "sistem"}, " +
                    "bahasa halaman ${eff.language ?: "sistem"}.",
                "Isolation updated: page timezone ${eff.timeZone ?: "system"}, " +
                    "page language ${eff.language ?: "system"}."
            )
        )
    }

    private fun leakTestDialog() {
        if (allAccountsOff()) {
            // Semua akun OFF: deteksi internet/IP ikut mati, tes
            // ini tidak menyentuh jaringan sama sekali.
            AlertDialog.Builder(this)
                .setTitle(s("Tes kebocoran", "Leak test"))
                .setMessage(s(
                    "Semua akun OFF: deteksi internet/IP mati, " +
                        "tidak ada probe yang dijalankan.",
                    "All accounts are OFF: internet/IP detection " +
                        "is off, no probe was run."))
                .setPositiveButton(s("Tutup", "Close"), null)
                .show()
            return
        }
        val eff = currentEffectiveIsolation()
        val state = vpnState
        val dialog = AlertDialog.Builder(this)
            .setTitle(s("Tes kebocoran", "Leak test"))
            .setMessage(s("Memeriksa…", "Checking…"))
            .setPositiveButton(s("Tutup", "Close"), null)
            .show()
        io.execute {
            val ip = IpProbe.fetchPublicIp()
            val verdict = when {
                state.status == VpnStatus.CONNECTED && ip != null &&
                    lastDirectIp != null && ip == lastDirectIp ->
                    s("⚠ IP sama dengan IP asli padahal VPN terhubung!",
                        "⚠ IP is the same as your real IP even though the VPN is connected!")
                state.status == VpnStatus.CONNECTED ->
                    s("✓ IP keluar lewat VPN, timezone/bahasa halaman mengikuti profil.",
                        "✓ IP exits via the VPN, page timezone/language follow the profile.")
                state.blocked ->
                    s("✓ Trafik akun diblokir (fail-closed), tidak ada yang bocor.",
                        "✓ Account traffic is blocked (fail-closed), nothing leaks.")
                else -> s("VPN mati: website melihat IP asli HP.",
                        "VPN off: websites see the phone's real IP.")
            }
            val text = buildString {
                appendLine(s("Status: ${statusText.text}", "Status: ${statusText.text}"))
                appendLine(
                    s(
                        "IP publik yang terlihat: ${ip ?: "tidak terdeteksi"}",
                        "Visible public IP: ${ip ?: "not detected"}"
                    )
                )
                appendLine(
                    s(
                        "Timezone halaman: ${eff.timeZone ?: "sistem HP"}",
                        "Page timezone: ${eff.timeZone ?: "phone system"}"
                    )
                )
                appendLine(
                    s(
                        "Bahasa halaman: ${eff.language ?: "sistem HP"}",
                        "Page language: ${eff.language ?: "phone system"}"
                    )
                )
                appendLine(s("Lokasi GPS: diblokir", "GPS location: blocked"))
                appendLine(s("WebRTC: diblokir, kecuali pratinjau browser Muse",
                        "WebRTC: blocked, except Muse browser preview"))
                appendLine(
                    s(
                        "Mikrofon/kamera: tanya dulu, hanya muse.ai",
                        "Microphone/camera: ask first, muse.ai only"
                    )
                )
                appendLine()
                append(verdict)
            }
            runOnUiThread { if (dialog.isShowing) dialog.setMessage(text) }
        }
    }

    // ---------------- Bahasa UI + onboarding ----------------

    /**
     * Ganti bahasa tampilan langsung tanpa restart: UI dibangun ulang,
     * WebView/sesi akun dan keadaan VPN tetap hidup. Bahasa halaman
     * privacy isolation tidak disentuh.
     */
    private fun setUiLanguage(language: UiLanguage) {
        store.uiLanguageRaw = language.name
        uiLang = language
        if (!mainUiStarted) return
        rebuildUiPreservingWebViews()
        toast(
            s(
                "Bahasa tampilan: Bahasa Indonesia",
                "Display language: English"
            )
        )
    }

    /**
     * Rebuild the shell (language or dark/light change) while the
     * account WebViews, sessions, and VPN state stay alive.
     * Without this, toggling the system theme left dark canvas
     * with light-mode text (unreadable account rows).
     */
    private fun rebuildUiPreservingWebViews() {
        // Dashboard yang sedang terbuka harus tetap terbuka sesudah
        // rebuild (mis. tap tema Dark|Light di dashboard): buildUi()
        // melahirkan dashboardScroll baru yang GONE, jadi tanpa ini
        // pengguna terlempar masuk halaman akun padahal cuma ganti tema.
        val wasDashboardOpen = dashboardOpen
        val dashboardScrollY =
            if (::dashboardScroll.isInitialized) dashboardScroll.scrollY else 0
        val wasVpnOpen = ::vpnSection.isInitialized &&
            vpnSection.visibility == View.VISIBLE
        val wasSettingsOpen = ::settingsSection.isInitialized &&
            settingsSection.visibility == View.VISIBLE
        popupDialog?.dismiss()
        clearTourHighlight()
        tourOverlay = null
        tourOnDone = null
        for (web in webViews.values) {
            (web.parent as? ViewGroup)?.removeView(web)
        }
        buildUi()
        renderAccounts()
        activeAccountId?.let { showAccount(it, loadHome = false) }
        renderState()
        if (wasDashboardOpen) {
            if (wasVpnOpen) {
                vpnSection.visibility = View.VISIBLE
                updateManageProfilesLabel()
            }
            if (wasSettingsOpen) settingsSection.visibility = View.VISIBLE
            openDashboard()
            // Kembalikan posisi scroll (openDashboard mulai dari atas),
            // supaya switch tema tetap di depan mata sesudah rebuild.
            dashboardScroll.post { dashboardScroll.scrollTo(0, dashboardScrollY) }
        }
    }

    private var lastNightMode: Boolean? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val nowNight = (newConfig.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val wasNight = lastNightMode
        lastNightMode = nowNight
        if (mainUiStarted && wasNight != null && wasNight != nowNight) {
            rebuildUiPreservingWebViews()
        }
    }

    /** Menu bahasa tampilan + putar ulang tour. */
    private fun languageDialog() {
        fun mark(language: UiLanguage, name: String): String =
            if (uiLang == language) "$name ✓" else name
        choiceDialog(
            title = s("Bahasa tampilan", "Display language"),
            message = s(
                "Bahasa teks Muse Deck saja. Ini tidak mengubah bahasa " +
                    "halaman yang dilihat website — itu diatur terpisah di " +
                    "Akun, lalu Pengaturan, lalu Privasi (bahasa halaman).",
                "The language of Muse Deck's own text only. This does not " +
                    "change the page language websites see — that is set " +
                    "separately in Home, then Settings, then Privacy (page language)."
            ),
            choices = listOf(
                mark(UiLanguage.INDONESIAN, "Bahasa Indonesia"),
                mark(UiLanguage.ENGLISH, "English"),
                s("Lihat tour lagi", "Replay the tour")
            ),
            negativeLabel = s("Tutup", "Close")
        ) { which ->
            when (which) {
                0 -> setUiLanguage(UiLanguage.INDONESIAN)
                1 -> setUiLanguage(UiLanguage.ENGLISH)
                else -> showTourReplay()
            }
        }
    }

    /**
     * Layar pertama pengguna baru: pilihan bahasa besar, sebelum UI
     * utama (dan sebelum muse.ai dimuat). Pilihan tersimpan; tour
     * sesudahnya tampil dalam bahasa itu.
     */
    private fun showLanguagePickerFirstRun() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(canvas)
            setPadding(dp(28), dp(28), dp(28), dp(28))
        }
        container.addView(
            label("Muse Deck", 30f, bold = true).apply { gravity = Gravity.CENTER }
        )
        container.addView(
            label(
                "Pilih bahasa / Choose your language",
                20f, bold = true
            ).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(18), 0, dp(8))
            }
        )
        container.addView(
            label(
                "Bahasa tampilan aplikasi. Bisa diganti kapan saja di " +
                    "Akun, lalu Pengaturan, lalu Bahasa. / App display language. " +
                    "You can change it anytime in Home, then Settings, then Language.",
                15f, color = inkSecondary
            ).apply {
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(24))
            }
        )
        fun bigChoice(text: String, language: UiLanguage): Button =
            Button(this).apply {
                this.text = text
                isAllCaps = false
                textSize = 20f
                setTypeface(typeface, Typeface.BOLD)
                val isDefault = uiLang == language
                setTextColor(if (isDefault) onAccent else ink)
                background = roundedBg(
                    if (isDefault) accent else card, 18, hairline
                )
                minHeight = dp(72)
                isSingleLine = false
                maxLines = 3
                ellipsize = null
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
                setOnClickListener {
                    store.uiLanguageRaw = language.name
                    uiLang = language
                    showTourFirstRun()
                }
            }
        container.addView(bigChoice("Bahasa Indonesia", UiLanguage.INDONESIAN))
        container.addView(bigChoice("English", UiLanguage.ENGLISH))
        val scroll = ScrollView(this).apply {
            setBackgroundColor(canvas)
            addView(container)
        }
        setContentView(scroll)
    }

    /**
     * Tour pertama: UI utama dibangun dulu, lalu kartu tour melayang
     * di bawah dan menunjuk elemen NYATA (Beranda, daftar akun di
     * dashboard, + Tambah akun, switch VPN, Pengaturan). Dashboard
     * dibuka/ditutup mengikuti langkah. Lewati selalu ada.
     */
    private fun showTourFirstRun() {
        tourOnDone = {
            store.onboardingTourDone = true
        }
        startMainUi()
        showTourOverlay()
    }

    /** Tour dari Beranda → Pengaturan → Ulangi tour. */
    private fun showTourReplay() {
        if (!mainUiStarted) return
        tourOnDone = {}
        closeDashboard()
        // Dashboard tertutup supaya langkah 1 (Beranda) terlihat bersih.
        mainHandler.postDelayed({ showTourOverlay() }, 350)
    }

    private data class TourStep(val title: String, val body: String)

    private fun tourSteps(): List<TourStep> = listOf(
        TourStep(
            s("1. Tombol Akun", "1. The Accounts button"),
            s(
                "Selamat datang! Layar utama sengaja bersih: halaman " +
                    "Muse besar di tengah. Semua menu ada di dashboard " +
                    "di balik tombol Akun di bar navigasi bawah — yang " +
                    "sedang dilingkari biru itu. Ketuk Akun untuk " +
                    "membuka dashboard, ketuk lagi untuk kembali.",
                "Welcome! The main screen is clean on purpose: the Muse " +
                    "page is big in the middle. Every menu lives in the " +
                    "dashboard behind the Accounts button in the bottom " +
                    "navigation bar — the one circled in blue. Tap Accounts to open " +
                    "the dashboard, tap it again to go back."
            )
        ),
        TourStep(
            s("2. Daftar akunmu", "2. Your account list"),
            s(
                "Dashboard sudah terbuka. Di sana ada daftar akunmu. " +
                    "Tiap akun login sendiri dan tidak tercampur. Status " +
                    "di bawah nama jujur: \"Sudah login\" atau \"Belum " +
                    "login\". Ketuk nama akun untuk berpindah — dashboard " +
                    "langsung menutup. Switch hijau On/Off: On = bangun, " +
                    "Off = tidur hemat RAM (login tetap tersimpan). " +
                    "Tombol \"…\" membuka menu akun: email, cookie, ganti " +
                    "nama, hapus.",
                "The dashboard is open now. There is your account " +
                    "list. Each account signs in separately and they " +
                    "never mix. The status under the name is honest: " +
                    "\"Signed in\" or \"Not signed in\". Tap an account " +
                    "name to switch — the dashboard closes right away. The " +
                    "green On/Off switch: On = awake, Off = sleeping to " +
                    "save RAM (the login stays saved). The \"…\" button " +
                    "opens the account menu: e-mail, cookie, rename, delete."
            )
        ),
        TourStep(
            s("3. Tambah akun", "3. Add an account"),
            s(
                "Mau akun kedua? Ketuk tombol \"+ Tambah akun\" yang " +
                    "dilingkari biru, beri nama, lalu login di halaman " +
                    "Muse seperti biasa. Ulangi untuk akun berikutnya — " +
                    "semuanya tetap terpisah.",
                "Want a second account? Tap the blue-circled " +
                    "\"+ Add account\" button, give it a name, then sign " +
                    "in on the Muse page as usual. Repeat for the next " +
                    "account — they all stay separate."
            )
        ),
        TourStep(
            s("4. Switch VPN (boleh dilewati)", "4. The VPN switch (optional)"),
            s(
                "Di bagian Proxy/VPN ada status, IP kamu, dan " +
                    "switch VPN yang dilingkari biru. VPN tidak wajib. " +
                    "Kalau mau memakai: ketuk \"Impor file .conf\", pilih " +
                    "file .conf dari penyedia VPN-mu, lalu nyalakan " +
                    "switch VPN. Selama VPN menyambung atau gagal, " +
                    "halaman diblokir supaya IP aslimu tidak bocor. " +
                    "Android hanya mengizinkan satu VPN aktif.",
                "Under Proxy/VPN you see the status, your IP, and " +
                    "the blue-circled VPN switch. The VPN is optional. " +
                    "To use it: tap \"Import .conf file\", pick the " +
                    ".conf file from your VPN provider, then turn the " +
                    "VPN switch on. While the VPN is connecting or has " +
                    "failed, pages are blocked so your real IP cannot " +
                    "leak. Android allows only one active VPN."
            )
        ),
        TourStep(
            s("5. Pengaturan, lalu selesai", "5. Settings, then done"),
            s(
                "Di bagian Pengaturan ada semuanya: Privasi, Tes " +
                    "kebocoran, Bahasa, Pembaruan, Diagnostik, Folder " +
                    "unduhan, Notifikasi, dan Ulangi tour kalau mau " +
                    "melihat tour ini lagi. Di bawah halaman Muse ada " +
                    "Akun (dashboard), Ganti akun, dan Muat ulang. " +
                    "Geser bar itu ke bawah untuk menyembunyikannya, " +
                    "ketuk gagang kecil di bawah untuk memunculkan lagi. " +
                    "Selesai — selamat memakai Muse Deck!",
                "Under Settings is everything else: Privacy, Leak test, " +
                    "Language, Updates, Diagnostics, Download folder, " +
                    "Notifications, and Replay the tour if you want to " +
                    "see this tour again. Below the Muse page are an " +
                    "Accounts (the dashboard), Switch account, and Reload. " +
                    "Done — enjoy Muse Deck!"
            )
        )
    )

    private fun showTourOverlay() {
        val frame = rootFrame ?: return
        if (tourOverlay != null) return
        val steps = tourSteps()
        val overlay = FrameLayout(this)
        // Kartu di bawah; area atas tetap tembus pandang supaya
        // elemen yang ditunjuk terlihat. Kartu sendiri menangkap ketuk.
        val cardView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(card, 20, hairline)
            setPadding(dp(20), dp(16), dp(20), dp(16))
            elevation = dp(8).toFloat()
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply { setMargins(dp(12), dp(12), dp(12), dp(12)) }
        }
        val progressText = label("", 13f, bold = true, color = inkSecondary)
        val progress = ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = steps.size
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6)
            ).apply { topMargin = dp(8) }
        }
        val titleText = label("", 21f, bold = true).apply {
            setPadding(0, dp(14), 0, dp(8))
            isSingleLine = false
            ellipsize = null
        }
        val bodyText = label("", 16f, color = inkSecondary).apply {
            setLineSpacing(0f, 1.25f)
            isSingleLine = false
            ellipsize = null
        }
        // Isi bisa di-scroll pada font besar; tombol selalu terlihat.
        val bodyScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(titleText)
                addView(bodyText)
            })
        }
        val backButton = smallButton(s("Kembali", "Back")).apply {
            textSize = 17f
            minHeight = dp(56)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
            setOnClickListener { showTourStep(tourStepIndex - 1) }
        }
        val skipButton = smallButton(s("Lewati", "Skip")).apply {
            textSize = 17f
            minHeight = dp(56)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = dp(10) }
            setOnClickListener { finishTour() }
        }
        val nextButton = smallButton(s("Lanjut", "Next")).apply {
            setTextColor(onAccent)
            background = roundedBg(accent, 14)
            setTypeface(typeface, Typeface.BOLD)
            textSize = 19f
            minHeight = dp(64)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
            setOnClickListener {
                if (tourStepIndex == steps.lastIndex) finishTour()
                else showTourStep(tourStepIndex + 1)
            }
        }
        cardView.addView(progressText)
        cardView.addView(progress)
        cardView.addView(bodyScroll)
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, 0)
        }
        buttons.addView(backButton)
        buttons.addView(skipButton)
        cardView.addView(buttons)
        cardView.addView(nextButton)
        overlay.addView(cardView)
        // Simpan referensi render di tag supaya showTourStep bisa
        // memperbarui kartu yang sama.
        overlay.tag = TourCard(progressText, progress, titleText, bodyText,
            backButton, nextButton, bodyScroll)
        tourOverlay = overlay
        frame.addView(
            overlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        showTourStep(0)
    }

    private class TourCard(
        val progressText: TextView,
        val progress: ProgressBar,
        val titleText: TextView,
        val bodyText: TextView,
        val backButton: Button,
        val nextButton: Button,
        val bodyScroll: ScrollView
    )

    private fun showTourStep(step: Int) {
        val overlay = tourOverlay ?: return
        val steps = tourSteps()
        tourStepIndex = tourStepAfter(step, 0, steps.size)
        val cardView = overlay.tag as TourCard
        cardView.progressText.text = s(
            "Langkah ${tourStepIndex + 1} dari ${steps.size}",
            "Step ${tourStepIndex + 1} of ${steps.size}"
        )
        cardView.progress.progress = tourStepIndex + 1
        cardView.titleText.text = steps[tourStepIndex].title
        cardView.bodyText.text = steps[tourStepIndex].body
        cardView.bodyScroll.scrollTo(0, 0)
        cardView.backButton.visibility =
            if (tourStepIndex == 0) View.GONE else View.VISIBLE
        cardView.nextButton.text = if (tourStepIndex == steps.lastIndex) {
            s("Selesai", "Finish")
        } else {
            s("Lanjut", "Next")
        }
        // Tunjuk elemen nyata: langkah 1 dashboard tertutup (Beranda
        // terlihat), langkah lain dashboard terbuka + scroll terkait.
        clearTourHighlight()
        when (tourStepIndex) {
            0 -> {
                closeDashboard()
                homeButton?.let { highlightTourTarget(it) }
            }
            1 -> {
                openDashboard()
                dashboardScroll.post { dashboardScroll.smoothScrollTo(0, 0) }
                highlightTourTarget(accountSection)
            }
            2 -> {
                openDashboard()
                dashboardScroll.post { dashboardScroll.smoothScrollTo(0, 0) }
                addAccountBtn?.let { highlightTourTarget(it) }
            }
            3 -> {
                openDashboard()
                vpnSection.visibility = View.VISIBLE
                updateManageProfilesLabel()
                scrollDashboardTo(vpnSection)
                highlightTourTarget(vpnSwitch)
            }
            else -> {
                openDashboard()
                settingsSection.visibility = View.VISIBLE
                scrollDashboardTo(settingsSection)
                highlightTourTarget(settingsSection)
            }
        }
    }

    private fun scrollDashboardTo(section: View) {
        dashboardScroll.post {
            // Offset section di dalam konten dashboard.
            var y = 0
            var v: View? = section
            while (v != null && v !== dashboardScroll) {
                y += v.top
                v = v.parent as? View
            }
            dashboardScroll.smoothScrollTo(0, maxOf(0, y - dp(12)))
        }
    }

    private fun highlightTourTarget(target: View) {
        tourHighlighted = target to target.background
        target.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(Color.argb(28, 0, 113, 227))
            setStroke(dp(3), accent)
        }
    }

    private fun clearTourHighlight() {
        tourHighlighted?.let { (view, bg) -> view.background = bg }
        tourHighlighted = null
    }

    private fun finishTour() {
        clearTourHighlight()
        tourOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
        tourOverlay = null
        closeDashboard()
        val done = tourOnDone
        tourOnDone = null
        done?.invoke()
        // Cek pembaruan yang ditunda selama tour pertama.
        maybeAutoUpdateCheck()
    }

    /** Bridge usage/avatar/repo dari Muse Switcher kita. */
    private inner class SwitcherBridge(private val accountId: String) {
        @JavascriptInterface fun reportQuota(json: String) {
            try {
                val obj = JSONObject(json)
                mainHandler.post {
                    // Merge, bukan timpa: laporan parsial (mis. tanpa
                    // bonus) tidak menghapus nilai lama yang kebaca.
                    // Akun terbukti tidak punya bonus: buang nilai
                    // bonus lama supaya tidak tampil basi.
                    if (obj.optString("bonusState") == "kosong") {
                        obj.remove("extraRemainingPercent")
                        obj.remove("bonusBalance")
                        obj.remove("bonusTotal")
                        obj.remove("bonusUnit")
                        obj.remove("bonusAbsolut")
                    }
                    // Laporan bonus segar tanpa absolut label:
                    // absolut mentah cache lama (angka miliar
                    // v1.1.8) jangan dihidupkan lagi oleh merge.
                    val bonusSegarTanpaLabel =
                        obj.optString("bonusState") == "ada" &&
                        obj.optString("bonusAbsolut") != "label"
                    val prev = usageByAccount[accountId]
                    if (prev != null) {
                        val keys = prev.keys()
                        val bonusKosong =
                            obj.optString("bonusState") == "kosong"
                        while (keys.hasNext()) {
                            val k = keys.next()
                            if (bonusKosong && k in setOf(
                                    "extraRemainingPercent", "bonusBalance",
                                    "bonusTotal", "bonusUnit",
                                    "bonusAbsolut")) continue
                            if (bonusSegarTanpaLabel && k in setOf(
                                    "bonusBalance", "bonusTotal",
                                    "bonusUnit", "bonusAbsolut")) continue
                            if (!obj.has(k)) obj.put(k, prev.get(k))
                        }
                    }
                    usageByAccount[accountId] = obj
                    persistProfileCache(accountId)
                    renderAccounts()
                    if (syncCurrentId == accountId && !syncQuotaSeen) {
                        syncQuotaSeen = true
                        // Jeda singkat memberi avatar kesempatan ikut
                        // dilaporkan sebelum lanjut akun berikutnya.
                        mainHandler.postDelayed(
                            { finishSyncAccount(accountId) }, 2_500L
                        )
                    }
                    if (bgRefreshAccountId == accountId && !bgRefreshQuotaSeen) {
                        bgRefreshQuotaSeen = true
                        // Jeda singkat memberi avatar kesempatan ikut
                        // dilaporkan sebelum WebView latar ditutup.
                        mainHandler.postDelayed(
                            { finishBackgroundRefresh(accountId) }, 2_500L
                        )
                    }
                }
            } catch (e: Exception) { }
        }
        @JavascriptInterface fun reportIdentity(avatar: String, email: String) {
            // Email hanya diterima dari field profil/akun di data
            // halaman (bridge), divalidasi formatnya, disimpan
            // persisten per akun. Akun OFF tidak punya WebView,
            // jadi tidak pernah terbaca/dibangunkan dari sini.
            val bersih = normalizeEmail(email)
            if (avatar.isNotBlank() || bersih != null) mainHandler.post {
                if (avatar.isNotBlank()) {
                    avatarByAccount[accountId] = avatar
                    persistProfileCache(accountId)
                }
                if (bersih != null) {
                    accounts.firstOrNull { it.id == accountId }
                        ?.let { akun ->
                            if (akun.detectedEmail != bersih) {
                                akun.detectedEmail = bersih
                                store.saveAccounts(accounts)
                            }
                        }
                }
                renderAccounts()
            }
        }
        @JavascriptInterface fun reportStatus(a: String, b: String) {
            mainHandler.post { onBotState(accountId, b) }
        }
        @JavascriptInterface fun reportStatusSnippet(
            botState: String, snippet: String
        ) {
            mainHandler.post { onBotState(accountId, botState, snippet) }
        }
        @JavascriptInterface fun reportUsageStatus(a: String, b: String) {}
        @JavascriptInterface fun reportIdentityStatus(a: String, b: String) {}
        @JavascriptInterface fun reportAutoApproved(label: String) {
            val clean = label.trim().take(60)
            if (clean.isNotEmpty()) mainHandler.post {
                toast(
                    s(
                        "Disetujui otomatis: $clean",
                        "Auto-approved: $clean"
                    )
                )
            }
        }
        @JavascriptInterface fun reportInstalled(json: String) {
            try {
                val o = JSONObject(json)
                val arr = o.optJSONArray("names") ?: return
                mainHandler.post {
                    val obj = usageByAccount[accountId] ?: JSONObject()
                    obj.put("installedNames", arr)
                    o.optJSONArray("skills")?.let {
                        obj.put("installedSkills", it)
                    }
                    o.optJSONArray("repos")?.let {
                        obj.put("installedRepos", it)
                    }
                    usageByAccount[accountId] = obj
                    persistProfileCache(accountId)
                }
            } catch (e: Exception) { }
        }
        @JavascriptInterface fun reportInstalledStatus(a: String, b: String) {
            // Status diagnostik baca repo/skill disimpan per akun
            // supaya dialog Repo/Skill jujur soal alasan belum
            // kebaca (dulu dibuang di sini).
            mainHandler.post {
                val obj = usageByAccount[accountId] ?: JSONObject()
                obj.put("installedStatus", "$a: $b".take(300))
                usageByAccount[accountId] = obj
                persistProfileCache(accountId)
            }
        }
        @JavascriptInterface fun postMessage(json: String) {
            try {
                val o = JSONObject(json)
                when (o.optString("type")) {
                    "autoApproved" -> reportAutoApproved(o.optString("label"))
                    "status" -> {
                        val snippet = o.optString("lastMessage")
                        mainHandler.post {
                            onBotState(accountId,
                                o.optString("botState"), snippet)
                        }
                    }
                    "quota" -> reportQuota(o.optString("quotaJson"))
                    "identity" -> reportIdentity(o.optString("avatar"), o.optString("email"))
                    "installed" -> {
                        val arr = o.optJSONArray("items") ?: return
                        mainHandler.post {
                            val obj = usageByAccount[accountId] ?: JSONObject()
                            obj.put("installedNames", arr)
                            o.optJSONArray("skills")?.let {
                                obj.put("installedSkills", it)
                            }
                            o.optJSONArray("repos")?.let {
                                obj.put("installedRepos", it)
                            }
                            usageByAccount[accountId] = obj
                            persistProfileCache(accountId)
                        }
                    }
                    "installedStatus" -> reportInstalledStatus(
                        o.optString("state"), o.optString("reason"))
                    "broadcastResult" -> mainHandler.post {
                        onBroadcastResult(o.optString("token"),
                            o.optBoolean("ok"), o.optString("reason"))
                    }
                    "reportReply" -> mainHandler.post {
                        onReportReply(o.optString("token"),
                            o.optBoolean("ok"), o.optString("text"),
                            o.optString("reason"))
                    }
                }
            } catch (e: Exception) { }
        }
    }

    /**
     * Status bot per akun dari bridge: needs_auth = kartu approval
     * menunggu, working -> idle = agent selesai menjawab (pesan
     * baru). Notifikasi hanya saat aplikasi di belakang layar,
     * dedupe per akun maks 1x per menit per jenis supaya tidak
     * spam. Di depan layar pengguna sudah melihatnya sendiri.
     */
    private fun onBotState(
        accountId: String,
        botState: String,
        snippet: String = lastSnippetByAccount[accountId].orEmpty()
    ) {
        // Akun OFF keluar dari watcher/notifikasi selama OFF.
        if (accounts.firstOrNull { it.id == accountId }?.sleeping == true) {
            return
        }
        val prev = lastBotStateByAccount[accountId]
        val prevSnippet = lastSnippetByAccount[accountId]
        lastBotStateByAccount[accountId] = botState
        if (snippet.isNotBlank()) {
            lastSnippetByAccount[accountId] = snippet
        }
        // Penekanan hanya bila akun ini persis sedang dibuka.
        // v1.1.13 menekan semua notif selama aplikasi di depan
        // (dashboard/akun lain ikut tertelan) dan hanya kenal
        // transisi working -> idle, jadi pesan yang datang saat
        // idle tidak pernah jadi notifikasi.
        val sedangDilihat = appInForeground && !dashboardOpen &&
            accountId == activeAccountId
        val event = notifyDecision(
            prev, botState, prevSnippet, snippet, sedangDilihat
        )
        if (event == NotifyEvent.NONE) return
        val approval = event == NotifyEvent.APPROVAL
        store.setUnreadCount(accountId,
            store.unreadCount(accountId) + 1)
        renderAccounts()
        // Coalesce singkat anti-burst streaming; ID notifikasi
        // stabil per akun menggantikan, bukan menumpuk.
        val key = accountId + if (approval) ":approval" else ":done"
        val now = System.currentTimeMillis()
        if (now - (lastNotifyAtByAccount[key] ?: 0L) < 30_000L) return
        lastNotifyAtByAccount[key] = now
        val account = accounts.firstOrNull { it.id == accountId } ?: return
        EventNotifications.notifyAccountEvent(
            this, store, accountId, account.name, approval,
            snippet = snippet.ifBlank {
                lastSnippetByAccount[accountId].orEmpty()
            }
        )
    }

    private fun injectSwitcherBridge(web: WebView) {
        // Flag dulu, baru bridge: scan pertama bridge langsung
        // membaca setting yang benar (akun aktif, akun lain, dan
        // WebView refresh latar semua lewat jalur ini).
        pushAutoApproveFlags(web)
        try {
            val js = assets.open("muse_bridge.js").bufferedReader().readText()
            web.evaluateJavascript(js, null)
        } catch (e: Exception) { }
    }

    private inner class DeckWebViewClient(
        private val accountId: String,
        private val isPopup: Boolean = false
    ) : WebViewClient() {
        private var popupNavigated = false
        override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?
        ): Boolean {
            val url = request?.url ?: return false
            // Sinyal tautan eksternal dari script halaman: buka di
            // browser sistem, halaman akun tidak berpindah.
            if (ExternalLinks.isSignalPath(url.path)) {
                ExternalLinks.parseSignal(url.path)?.let {
                    openExternal(Uri.parse(it))
                }
                return true
            }
            // Popup yang navigasi pertamanya ke host luar adalah
            // tautan target=_blank, bukan popup login: lempar ke
            // browser sistem dan tutup popup-nya.
            if (isPopup && !popupNavigated &&
                (url.scheme == "http" || url.scheme == "https") &&
                !isInAppHost(url.host)
            ) {
                popupNavigated = true
                openExternal(url)
                mainHandler.post { closePopup() }
                return true
            }
            if (isPopup) popupNavigated = true
            if (url.scheme != "http" && url.scheme != "https") {
                // Deep-link intent:// (mis. ajakan buka aplikasi Muse)
                // jangan lempar keluar: sesi akun harus tetap di sini.
                if (url.scheme == "intent") return true
                openExternal(url)
                return true
            }
            if (isInAppHost(url.host)) return false
            // Redirect otomatis (tanpa sentuhan pengguna) ke host luar
            // jangan melempar ke browser sistem: halaman pendaratan
            // muse.ai bisa redirect sendiri dan sesi akun hilang dari
            // aplikasi. Ketukan pengguna pada tautan luar tetap dibuka
            // di browser sistem.
            if (request?.hasGesture() != true) return false
            openExternal(url)
            return true
        }

        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?
        ): WebResourceResponse? {
            // Fail-closed lapis kedua: selama VPN menyambung/gagal, tidak ada
            // satu pun muatan (halaman, fetch, websocket upgrade HTTP) yang
            // boleh keluar dengan IP asli.
            if (vpnState.blocked) {
                return WebResourceResponse(
                    "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))
                )
            }
            // Hanya emulator CI (debug): file unduhan artifact-like
            // lokal dengan Content-Disposition attachment supaya
            // DownloadListener sungguhan terpicu. Fail-closed di atas
            // tetap menang saat VPN memblokir.
            if (testArtifact && request?.url?.host == "muse.ai" &&
                request.url.path == "/artifact-download.txt"
            ) {
                return WebResourceResponse(
                    "text/plain", "utf-8", 200, "OK",
                    mapOf(
                        "Content-Disposition" to
                            "attachment; filename=artifact-download.txt"
                    ),
                    ByteArrayInputStream("artifact uji\n".toByteArray())
                )
            }
            return null
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            progressBar.visibility = View.INVISIBLE
            flushCookies()
            touchAccount(accountId, url)
            if (view != null) {
                maybeAutofillEmail(view, accountId)
                injectSwitcherBridge(view)
                // Status login dari bukti halaman; SPA Muse
                // merender form/chat belakangan, probe diulang.
                probeSessionStatus(view, accountId)
                for (delayMs in longArrayOf(2_500L, 6_000L)) {
                    mainHandler.postDelayed(
                        { if (view.isAttachedToWindow) probeSessionStatus(view, accountId) },
                        delayMs
                    )
                }
            }
        }
        override fun onRenderProcessGone(
            view: WebView?,
            detail: android.webkit.RenderProcessGoneDetail?
        ): Boolean {
            // Renderer mati (OOM/GPU) tanpa handler ini = halaman
            // beku/loading selamanya dan aplikasi bisa ikut mati.
            // Buang WebView akun ini, sesi profil tetap persisten,
            // akun dibuka lagi memuat ulang dari sesi yang sama.
            val web = view ?: return true
            mainHandler.post {
                if (webViews[accountId] === web) webViews.remove(accountId)
                if (popupWebView === web) popupWebView = null
                if (WebViewFeature.isFeatureSupported(
                        WebViewFeature.DOCUMENT_START_SCRIPT
                    )
                ) {
                    isolationHandlers.remove(web)?.remove()
                    downloadNameHandlers.remove(web)?.remove()
                }
                (web.parent as? ViewGroup)?.removeView(web)
                try { web.destroy() } catch (e: Exception) { }
                toast(
                    s(
                        "Halaman akun dimuat ulang (renderer berhenti). " +
                            "Sesi login tetap tersimpan.",
                        "Account page reloaded (renderer stopped). " +
                            "The login session is still saved."
                    )
                )
                if (accountId == activeAccountId && !dashboardOpen &&
                    !vpnState.blocked
                ) {
                    showAccount(accountId, loadHome = true)
                }
            }
            return true
        }
    }

    private inner class DeckWebChromeClient(
        private val accountId: String
    ) : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            progressBar.progress = newProgress
            progressBar.visibility =
                if (newProgress in 1..99) View.VISIBLE else View.INVISIBLE
        }

        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: android.os.Message?
        ): Boolean {
            // Popup auth (Google/Facebook/Apple) di profil akun yang sama.
            val popup = WebView(this@MainActivity)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                WebViewCompat.setProfile(popup, profileName(accountId))
                val profile =
                    ProfileStore.getInstance().getOrCreateProfile(profileName(accountId))
                profile.cookieManager.setAcceptThirdPartyCookies(popup, true)
            }
            configureWebView(popup, accountId, isPopup = true)
            popupWebView = popup
            popupDialog = AlertDialog.Builder(this@MainActivity)
                .setView(popup)
                .setOnDismissListener { closePopup() }
                .show()
            val transport = resultMsg?.obj as? WebView.WebViewTransport
            transport?.webView = popup
            resultMsg?.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView?) {
            closePopup()
            if (!vpnState.blocked) activeWebView()?.reload()
        }

        override fun onShowFileChooser(
            webView: WebView?,
            filePathCallback: ValueCallback<Array<Uri>>?,
            fileChooserParams: FileChooserParams?
        ): Boolean {
            this@MainActivity.filePathCallback?.onReceiveValue(null)
            this@MainActivity.filePathCallback = filePathCallback
            val intent = fileChooserParams?.createIntent()
            if (intent == null) {
                this@MainActivity.filePathCallback = null
                return false
            }
            fileChooserLauncher.launch(intent)
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest?) {
            if (request == null) return
            handleMediaPermissionRequest(accountId, request)
        }

        override fun onPermissionRequestCanceled(request: PermissionRequest?) {
            if (request == null) return
            // Halaman membatalkan request (mis. navigasi): tutup dialog
            // yang sedang tampil, jangan grant apa pun.
            if (pendingMedia?.request == request) {
                mediaDialog?.dismiss()
                mediaDialog = null
                pendingMedia = null
                processNextMediaRequest()
            } else {
                mediaQueue.removeAll { it.request == request }
            }
        }

        override fun onGeolocationPermissionsShowPrompt(
            origin: String?,
            callback: GeolocationPermissions.Callback?
        ) {
            // Lokasi selalu ditolak, tanpa prompt.
            callback?.invoke(origin, false, false)
        }

        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
            val message = consoleMessage?.message() ?: return false
            if ((testMediaKind != null || testAutofill || testArtifact) &&
                message.startsWith("MUSEDECK_TEST ")
            ) {
                val result = message.removePrefix("MUSEDECK_TEST ") +
                    if (testArtifact) {
                        " route=" + vpnState.status.name.lowercase()
                    } else {
                        ""
                    }
                runOnUiThread {
                    testResultText?.text = getString(R.string.test_result, result)
                }
                return true
            }
            return false
        }
    }

    // ---------------- Izin mikrofon/kamera ----------------

    private fun runtimePermissionFor(kind: MediaKind): String = when (kind) {
        MediaKind.AUDIO -> Manifest.permission.RECORD_AUDIO
        MediaKind.VIDEO -> Manifest.permission.CAMERA
    }

    private fun hasRuntimePermission(kind: MediaKind): Boolean =
        ContextCompat.checkSelfPermission(
            this, runtimePermissionFor(kind)
        ) == PackageManager.PERMISSION_GRANTED

    private fun handleMediaPermissionRequest(
        accountId: String,
        request: PermissionRequest
    ) {
        val host = request.origin?.host?.lowercase()?.trimEnd('.')
        val kinds = mediaKindsIn(request.resources.toList())
        // Hanya muse.ai (+subdomain) yang boleh memicu prompt, dan
        // hanya untuk audio/video. Host/resource lain: deny diam-diam.
        if (!isMediaHostAllowed(host) || kinds.isEmpty() || host == null) {
            request.deny()
            return
        }
        mediaQueue.addLast(PendingMediaRequest(request, accountId, host, kinds))
        processNextMediaRequest()
    }

    private fun processNextMediaRequest() {
        if (pendingMedia != null || mediaQueue.isEmpty()) return
        pendingMedia = mediaQueue.removeFirst()
        advanceMediaRequest()
    }

    /** Putuskan jenis berikutnya: tersimpan, atau dialog per jenis. */
    private fun advanceMediaRequest() {
        val pending = pendingMedia ?: return
        while (pending.index < pending.kinds.size) {
            val kind = pending.kinds[pending.index]
            val stored = store.mediaDecision(pending.accountId, pending.host, kind)
            when (mediaAction(pending.host, stored)) {
                MediaAction.GRANT_STORED -> {
                    pending.approved.add(kind)
                    pending.index++
                }
                MediaAction.DENY_STORED, MediaAction.DENY_HOST -> pending.index++
                MediaAction.PROMPT -> {
                    showMediaPermissionDialog(pending, kind)
                    return
                }
            }
        }
        // Semua jenis diputuskan pengguna/tersimpan. Runtime permission
        // Android diminta hanya untuk yang disetujui dan belum dimiliki.
        if (pending.approved.isEmpty()) {
            finishMediaRequest(pending, emptyMap())
            return
        }
        val needed = pending.approved
            .filter { !hasRuntimePermission(it) }
            .map { runtimePermissionFor(it) }
            .distinct()
        if (needed.isEmpty()) {
            finishMediaRequest(pending, emptyMap())
        } else {
            mediaRuntimeLauncher.launch(needed.toTypedArray())
        }
    }

    private fun showMediaPermissionDialog(
        pending: PendingMediaRequest,
        kind: MediaKind
    ) {
        val accountName = accounts.firstOrNull { it.id == pending.accountId }?.name
            ?: s("Akun ini", "This account")
        val kindLower = mediaKindLabel(kind).lowercase()
        var decided = false
        fun choose(choice: MediaUserChoice?) {
            if (decided) return
            decided = true
            mediaDialog = null
            if (pendingMedia != pending) return
            if (choice != null) {
                val outcome = applyMediaChoice(choice)
                outcome.store?.let { decision ->
                    store.saveMediaDecision(
                        pending.accountId, pending.host, kind, decision
                    )
                }
                if (outcome.grantNow) pending.approved.add(kind)
            }
            // Batal (tombol kembali/ketuk luar) = tolak jenis ini saja,
            // tanpa menyimpan keputusan.
            pending.index++
            advanceMediaRequest()
        }
        mediaDialog = choiceDialog(
            title = s("Izinkan $kindLower?", "Allow $kindLower?"),
            message = s(
                "Akun \"$accountName\" — ${pending.host} meminta akses " +
                    "$kindLower (mis. voice input). Pilihan selalu/blokir " +
                    "tersimpan untuk akun ini dan bisa dicabut di Akun, lalu Pengaturan, lalu Privasi. " +
                    "WebRTC dan lokasi tetap diblokir.",
                "Account \"$accountName\" — ${pending.host} is asking for " +
                    "$kindLower access (e.g. voice input). Always/block " +
                    "choices are saved for this account and can be revoked " +
                    "in Settings, then Privacy. WebRTC and location stay blocked."
            ),
            choices = listOf(
                s("Izinkan sekali", "Allow once"),
                s("Selalu izinkan untuk akun ini", "Always allow for this account"),
                s("Blokir", "Block")
            ),
            negativeLabel = null,
            onCancel = { choose(null) }
        ) { which ->
            choose(
                when (which) {
                    0 -> MediaUserChoice.ONCE
                    1 -> MediaUserChoice.ALWAYS
                    else -> MediaUserChoice.BLOCK
                }
            )
        }
    }

    /**
     * Grant ke WebView hanya resource audio/video yang disetujui DAN
     * runtime permission-nya diberikan. Selain itu deny.
     */
    private fun finishMediaRequest(
        pending: PendingMediaRequest,
        runtimeGrants: Map<String, Boolean>
    ) {
        if (pendingMedia == pending) pendingMedia = null
        val grantedKinds = pending.approved.filter { kind ->
            hasRuntimePermission(kind) ||
                runtimeGrants[runtimePermissionFor(kind)] == true
        }.toSet()
        val resources = grantedResources(
            pending.request.resources.toList(), grantedKinds
        )
        if (resources.isEmpty()) {
            pending.request.deny()
            if (pending.approved.isNotEmpty()) {
                // Pengguna setuju di dialog aplikasi, tapi izin Android
                // ditolak: jelaskan jalan keluarnya, jangan diam.
                val labels = pending.approved.joinToString(s(" dan ", " and ")) {
                    mediaKindLabel(it).lowercase()
                }
                AlertDialog.Builder(this)
                    .setTitle(s("Izin Android ditolak", "Android permission denied"))
                    .setMessage(
                        s(
                            "Muse Deck belum diizinkan Android memakai $labels, " +
                                "jadi permintaan situs ditolak. Izinkan di " +
                                "Settings HP → Aplikasi → Muse Deck → Izin, " +
                                "lalu coba lagi.",
                            "Android has not allowed Muse Deck to use the " +
                                "$labels, so the site request was denied. " +
                                "Allow it in phone Settings → Apps → " +
                                "Muse Deck → Permissions, then try again."
                        )
                    )
                    .setPositiveButton(s("Buka Settings", "Open Settings")) { _, _ ->
                        try {
                            startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:$packageName")
                                )
                            )
                        } catch (e: Exception) {
                            toast(s("Settings tidak bisa dibuka dari sini.",
                                "Settings cannot be opened from here."))
                        }
                    }
                    .setNegativeButton(s("Tutup", "Close"), null)
                    .show()
            }
        } else {
            pending.request.grant(resources.toTypedArray())
        }
        processNextMediaRequest()
    }

    /** Halaman uji emulator (debug saja), origin muse.ai. */
    private fun debugMediaTestPage(kind: MediaKind): String {
        val constraints = if (kind == MediaKind.AUDIO) {
            "{ audio: true }"
        } else {
            "{ video: true }"
        }
        val permName = if (kind == MediaKind.AUDIO) "microphone" else "camera"
        return """
            <!doctype html><html><body>
            <h1>Tes ${mediaKindLabel(kind).lowercase()} Muse Deck</h1>
            <button onclick="run()" style="font-size:28px;padding:24px">
              Mulai tes ${mediaKindLabel(kind).lowercase()}
            </button>
            <p id="out">menunggu</p>
            <script>
            async function run() {
              var rtc = 'RTC tidak diblokir';
              try { new RTCPeerConnection(); } catch (e) { rtc = 'RTC diblokir'; }
              var perm = 'query-gagal';
              try {
                perm = (await navigator.permissions.query(
                  { name: '$permName' })).state;
              } catch (e) {}
              try {
                var stream = await navigator.mediaDevices.getUserMedia($constraints);
                stream.getTracks().forEach(function (t) { t.stop(); });
                report('OK perm=' + perm + ' ' + rtc);
              } catch (e) {
                report('ERROR ' + e.name + ' perm=' + perm + ' ' + rtc);
              }
            }
            function report(msg) {
              document.getElementById('out').textContent = msg;
              console.log('MUSEDECK_TEST ' + msg);
            }
            window.__musedeckTest = run;
            run();
            </script></body></html>
        """.trimIndent()
    }

    private class PendingBlobDownload(
        val accountId: String?,
        val url: String,
        var suggestedName: String?,
        var mime: String?,
        val tempFile: File,
        var confirmed: Boolean
    ) {
        var nextSeq = 0
        var totalBytes = 0L
        var bufferedBytes = 0L
        var streamDone = false
        var expectedChunks = -1
        // Bridge calls arrive on binder threads and can reorder;
        // out-of-order chunks wait here instead of being dropped.
        val buffered = java.util.TreeMap<Int, ByteArray>()
        val out: OutputStream = FileOutputStream(tempFile)
    }

    /**
     * Receives blob: download bytes streamed from the page.
     *
     * Root cause of the v1.0.9 "Failed to fetch" failure: the page
     * creates a blob URL, clicks a download anchor, then revokes
     * the URL (or created it in another frame). Fetching that URL
     * again from native, after the download listener fires, is
     * already too late. So the capture script now streams the
     * blob at click time, while it is still alive, into a temp
     * file via [beginBlob]; the bytes only land in Downloads
     * once [DeckDownloadListener] confirms the same URL. A page
     * cannot save a file on its own, and an unconfirmed stream
     * is deleted silently.
     */
    private inner class BlobDownloadBridge(
        private val accountId: String
    ) {
        @JavascriptInterface
        fun name(url: String, fileName: String) {
            if (pendingDownloadNames.size > 64) {
                pendingDownloadNames.clear()
            }
            if (fileName.isNotBlank()) {
                pendingDownloadNames[url] = fileName
            }
        }

        /** Click-time stream start; returns the pending id. */
        @JavascriptInterface
        fun beginBlob(url: String, fileName: String, mime: String): String {
            if (!url.startsWith("blob:") ||
                pendingBlobDownloads.size >= 6
            ) {
                return ""
            }
            val id = UUID.randomUUID().toString()
            val temp = File(cacheDir, "blob-download-$id.part")
            pendingBlobDownloads[id] = PendingBlobDownload(
                accountId, url,
                fileName.ifBlank { null },
                mime.ifBlank { null },
                temp, confirmed = false
            )
            // No listener confirmation: the click was handled by
            // the page itself; drop the temp file quietly.
            mainHandler.postDelayed({
                val pending = pendingBlobDownloads[id]
                if (pending != null && !pending.confirmed) {
                    discardBlobDownload(id)
                }
            }, 3 * 60_000L)
            mainHandler.postDelayed({
                if (pendingBlobDownloads.containsKey(id)) {
                    failBlobDownload(id, "timeout")
                }
            }, 10 * 60_000L)
            return id
        }

        @JavascriptInterface
        fun chunk(id: String, seq: Int, base64: String) {
            val pending = pendingBlobDownloads[id] ?: return
            synchronized(pending) {
                if (seq < 0 || seq < pending.nextSeq ||
                    pending.buffered.containsKey(seq)
                ) {
                    return
                }
                val bytes = try {
                    Base64.decode(base64, Base64.DEFAULT)
                } catch (e: Exception) {
                    failBlobDownload(id, "base64")
                    return
                }
                if (pending.totalBytes + pending.bufferedBytes +
                    bytes.size > MAX_DOWNLOAD_BYTES
                ) {
                    failBlobDownload(id, "too-large")
                    return
                }
                pending.buffered[seq] = bytes
                pending.bufferedBytes += bytes.size
                while (true) {
                    val next = pending.buffered
                        .remove(pending.nextSeq) ?: break
                    pending.bufferedBytes -= next.size
                    pending.out.write(next)
                    pending.totalBytes += next.size
                    pending.nextSeq++
                }
            }
            maybeFinalizeBlobDownload(id)
        }

        @JavascriptInterface
        fun done(id: String, totalChunks: Int) {
            val pending = pendingBlobDownloads[id] ?: return
            synchronized(pending) {
                pending.streamDone = true
                pending.expectedChunks = totalChunks
            }
            maybeFinalizeBlobDownload(id)
        }

        @JavascriptInterface
        fun fail(id: String, reason: String) {
            failBlobDownload(id, reason)
        }
    }

    private fun discardBlobDownload(id: String) {
        val pending = pendingBlobDownloads.remove(id) ?: return
        try {
            synchronized(pending) { pending.out.close() }
        } catch (e: Exception) {
            // Already closed; the temp file is deleted below.
        }
        pending.tempFile.delete()
    }

    /** Save once the stream finished AND the listener confirmed. */
    private fun maybeFinalizeBlobDownload(id: String) {
        val pending = pendingBlobDownloads[id] ?: return
        synchronized(pending) {
            if (!pending.confirmed || !pending.streamDone ||
                pending.buffered.isNotEmpty() ||
                (pending.expectedChunks >= 0 &&
                    pending.nextSeq < pending.expectedChunks)
            ) {
                return
            }
        }
        if (pendingBlobDownloads.remove(id) == null) return
        io.execute {
            try {
                synchronized(pending) { pending.out.close() }
                val saved = saveDownloadStream(
                    pending.suggestedName, pending.mime
                ) { pending.tempFile.inputStream() }
                onDownloadSaved(saved)
            } catch (e: Exception) {
                onDownloadFailed(e)
            } finally {
                pending.tempFile.delete()
            }
        }
    }

    private fun failBlobDownload(id: String, reason: String) {
        val pending = pendingBlobDownloads[id] ?: return
        val wasConfirmed = pending.confirmed
        discardBlobDownload(id)
        AppLog.log("download_failed blob")
        if (!wasConfirmed) {
            // Click-time stream failed before the listener fired;
            // the listener path still gets its own attempt, so no
            // dialog yet.
            return
        }
        shareNextDownload = false
        val accountId = pending.accountId
        val url = pending.url
        val suggested = pending.suggestedName
        val mime = pending.mime
        runOnUiThread {
            val builder = AlertDialog.Builder(this)
                .setTitle(s("Download gagal", "Download failed"))
                .setMessage(s(
                    "File dari halaman tidak bisa diambil " +
                        "($reason). Ketuk lagi tombol download " +
                        "di halaman Muse — file sementara di " +
                        "halaman mungkin sudah kedaluwarsa. " +
                        "Kalau tetap gagal, minta Muse mengirim " +
                        "link download-nya di chat.",
                    "The file could not be read from the page " +
                        "($reason). Tap the download button in " +
                        "the Muse page again — the temporary " +
                        "file in the page may have expired. If " +
                        "it keeps failing, ask Muse to send a " +
                        "download link in the chat."
                ))
                .setNegativeButton(s("Tutup", "Close"), null)
            if (accountId != null) {
                builder.setPositiveButton(
                    s("Coba lagi", "Try again")
                ) { _, _ ->
                    startBlobDownload(accountId, url, suggested, mime)
                }
            }
            builder.show()
        }
    }

    private inner class DeckDownloadListener(
        private val accountId: String
    ) : DownloadListener {
        override fun onDownloadStart(
            url: String?,
            userAgent: String?,
            contentDisposition: String?,
            mimetype: String?,
            contentLength: Long
        ) {
            if (url.isNullOrEmpty()) {
                toast(s("Download gagal: alamat kosong.",
                    "Download failed: empty address."))
                return
            }
            val suggested = pendingDownloadNames.remove(url)
                ?: contentDispositionFileName(contentDisposition)
                ?: URLUtil.guessFileName(url, contentDisposition, mimetype)
            when (downloadRoute(url)) {
                DownloadRoute.BLOB -> {
                    // Click-time stream already running for this
                    // URL: confirm it instead of fetching the
                    // (possibly revoked) blob URL a second time.
                    val pendingEntry = pendingBlobDownloads.entries
                        .firstOrNull {
                            !it.value.confirmed &&
                                it.value.url == url &&
                                it.value.accountId == accountId
                        }
                    if (pendingEntry != null) {
                        val pending = pendingEntry.value
                        synchronized(pending) {
                            pending.confirmed = true
                            if (pending.suggestedName.isNullOrBlank()) {
                                pending.suggestedName = suggested
                            }
                            if (pending.mime.isNullOrBlank()) {
                                pending.mime = mimetype
                            }
                        }
                        toastDownloadStarted(
                            pending.suggestedName, pending.mime
                        )
                        maybeFinalizeBlobDownload(pendingEntry.key)
                    } else {
                        startBlobDownload(
                            accountId, url, suggested, mimetype
                        )
                    }
                }
                DownloadRoute.DATA ->
                    startDataDownload(url, suggested, mimetype)
                DownloadRoute.HTTP -> {
                    if (vpnState.blocked) {
                        // Fail-closed: no traffic while the route is
                        // unproven, downloads included.
                        toast(s(
                            "Download ditahan: VPN belum terbukti " +
                                "tersambung (fail-closed).",
                            "Download held: the VPN is not proven " +
                                "connected yet (fail-closed)."
                        ))
                        return
                    }
                    startHttpDownload(
                        accountId, url, userAgent, suggested, mimetype
                    )
                }
                else -> toast(s(
                    "Download jenis ini belum didukung di Android.",
                    "This kind of download is not supported on " +
                        "Android yet."
                ))
            }
        }
    }

    private fun downloadTimestamp(): String =
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    private fun toastDownloadStarted(suggested: String?, mime: String?) {
        val label = meaningfulDownloadName(suggested)
            ?: "muse-${when {
                mime?.startsWith("video/") == true -> "video"
                mime?.startsWith("image/") == true -> "image"
                else -> "download"
            }}.${mimeToExt(mime) ?: "bin"}"
        toast(s(
            "Mengunduh $label…",
            "Downloading $label…"
        ))
    }

    private fun startBlobDownload(
        accountId: String,
        blobUrl: String,
        suggested: String?,
        mime: String?
    ) {
        val web = webViews[accountId] ?: popupWebView
        if (web == null) {
            toast(s("Download gagal: halaman tidak ditemukan.",
                "Download failed: page not found."))
            return
        }
        val id = UUID.randomUUID().toString()
        val temp = File(cacheDir, "blob-download-$id.part")
        pendingBlobDownloads[id] = PendingBlobDownload(
            accountId, blobUrl, suggested, mime, temp,
            confirmed = true
        )
        toastDownloadStarted(suggested, mime)
        // Prefer the capture script's registry: it still holds
        // the Blob object even after the page revoked its URL.
        // Pages loaded before this version fall back to fetch.
        val script = """
            (function() {
              var id = '$id';
              var url = ${org.json.JSONObject.quote(blobUrl)};
              if (window.__museDeckStreamBlob) {
                window.__museDeckStreamBlob(url, id);
                return;
              }
              fetch(url)
                .then(function(r) {
                  if (!r.ok) throw new Error('HTTP ' + r.status);
                  return r.blob();
                })
                .then(function(blob) {
                  var CH = 256 * 1024, seq = 0, off = 0;
                  function step() {
                    if (off >= blob.size) {
                      MuseDeckDownload.done(id, seq);
                      return;
                    }
                    var slice = blob.slice(
                      off, Math.min(off + CH, blob.size));
                    off += slice.size;
                    slice.arrayBuffer().then(function(buf) {
                      var bytes = new Uint8Array(buf), bin = '';
                      for (var i = 0; i < bytes.length; i += 8192) {
                        bin += String.fromCharCode.apply(null,
                          bytes.subarray(i, i + 8192));
                      }
                      MuseDeckDownload.chunk(id, seq++, btoa(bin));
                      step();
                    }).catch(function(e) {
                      MuseDeckDownload.fail(id, String(e));
                    });
                  }
                  if (blob.size === 0) {
                    MuseDeckDownload.done(id, 0);
                  } else {
                    step();
                  }
                })
                .catch(function(e) {
                  MuseDeckDownload.fail(id, String(e));
                });
            })();
        """.trimIndent()
        web.evaluateJavascript(script, null)
        // A page that never answers must not leak the pending entry.
        mainHandler.postDelayed({
            if (pendingBlobDownloads.containsKey(id)) {
                failBlobDownload(id, "timeout")
            }
        }, 10 * 60_000L)
    }

    private fun startDataDownload(
        dataUrl: String,
        suggested: String?,
        mime: String?
    ) {
        toastDownloadStarted(suggested, mime)
        io.execute {
            try {
                val comma = dataUrl.indexOf(',')
                if (comma < 0) throw IllegalStateException("data URL")
                val header = dataUrl.substring(5, comma)
                val dataMime = header.substringBefore(';')
                    .ifEmpty { mime }
                val payload = dataUrl.substring(comma + 1)
                val bytes = if (header.contains(";base64")) {
                    Base64.decode(payload, Base64.DEFAULT)
                } else {
                    java.net.URLDecoder.decode(
                        payload.replace("+", "%2B"), "UTF-8"
                    ).toByteArray(Charsets.UTF_8)
                }
                if (bytes.size > MAX_DOWNLOAD_BYTES) {
                    throw IllegalStateException("too-large")
                }
                val saved = saveDownloadStream(suggested, dataMime) {
                    ByteArrayInputStream(bytes)
                }
                onDownloadSaved(saved)
            } catch (e: Exception) {
                onDownloadFailed(e) {
                    startDataDownload(dataUrl, suggested, mime)
                }
            }
        }
    }

    private fun startHttpDownload(
        accountId: String,
        url: String,
        userAgent: String?,
        suggested: String?,
        mime: String?
    ) {
        toastDownloadStarted(suggested, mime)
        if (testArtifact) {
            testResultText?.append(
                getString(
                    R.string.test_download_started,
                    meaningfulDownloadName(suggested) ?: suggested ?: ""
                )
            )
        }
        io.execute {
            try {
                val saved = if (testArtifact &&
                    url.endsWith("/artifact-download.txt")
                ) {
                    // Emulator only: the intercept-served test file
                    // has no real server behind it.
                    saveDownloadStream(suggested, mime) {
                        ByteArrayInputStream(
                            "artifact uji\n".toByteArray()
                        )
                    }
                } else {
                    downloadHttpToFolder(
                        accountId, url, userAgent, suggested, mime
                    )
                }
                onDownloadSaved(saved)
            } catch (e: Exception) {
                onDownloadFailed(e) {
                    startHttpDownload(
                        accountId, url, userAgent, suggested, mime
                    )
                }
            }
        }
    }

    private data class SavedDownload(
        val fileName: String, val location: String,
        val uri: String? = null, val mime: String? = null
    )

    private fun onDownloadSaved(saved: SavedDownload) {
        AppLog.log("download_done")
        store.recordRecentDownload(
            saved.fileName, saved.location, saved.uri, saved.mime
        )
        EventNotifications.notifyDownloadDone(
            this, store, saved.fileName, saved.location,
            saved.uri, saved.mime
        )
        val share = shareNextDownload
        shareNextDownload = false
        runOnUiThread {
            toast(s(
                "Tersimpan: ${saved.fileName} di ${saved.location}. " +
                    "Lihat di Akun, lalu Pengaturan, lalu Unduhan.",
                "Saved: ${saved.fileName} in ${saved.location}. " +
                    "See it in Home, then Settings, then Downloads."
            ))
            if (share) {
                shareDownload(saved.uri, saved.mime, saved.fileName)
            }
        }
    }

    private fun onDownloadFailed(
        e: Exception, retry: (() -> Unit)? = null
    ) {
        AppLog.log("download_failed")
        shareNextDownload = false
        runOnUiThread {
            val builder = AlertDialog.Builder(this)
                .setTitle(s("Download gagal", "Download failed"))
                .setMessage(s(
                    "Tidak bisa mengunduh file: " +
                        (e.message ?: "alasan tidak dikenal") +
                        ". Periksa koneksi/VPN, lalu coba lagi. " +
                        "Kalau tetap gagal, minta Muse mengirim " +
                        "link download-nya, atau minta file " +
                        "dibagikan ke Google Drive.",
                    "Could not download the file: " +
                        localizeErrorMessage(e.message, uiLang) +
                        ". Check the connection/VPN, then try " +
                        "again. If it keeps failing, ask Muse " +
                        "to send a download link, or to share " +
                        "the file to Google Drive."
                ))
                .setNegativeButton(s("Tutup", "Close"), null)
            if (retry != null) {
                builder.setPositiveButton(
                    s("Coba lagi", "Try again")
                ) { _, _ -> retry() }
            }
            builder.show()
        }
    }

    private fun cookieHeader(accountId: String, url: String): String? = try {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            ProfileStore.getInstance()
                .getOrCreateProfile(profileName(accountId))
                .cookieManager.getCookie(url)
        } else {
            CookieManager.getInstance().getCookie(url)
        }
    } catch (e: Exception) {
        null
    }

    private fun flushCookies() {
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                for (account in accounts) {
                    ProfileStore.getInstance()
                        .getProfile(profileName(account.id))
                        ?.cookieManager?.flush()
                }
            } else {
                CookieManager.getInstance().flush()
            }
        } catch (e: Exception) {
            // Flush gagal bukan alasan crash; cookie tetap di memori profil.
        }
    }

    private fun closePopup() {
        popupDialog?.setOnDismissListener(null)
        popupDialog?.dismiss()
        popupDialog = null
        popupWebView?.destroy()
        popupWebView = null
    }

    private fun isInAppHost(host: String?): Boolean {
        if (host == null) return false
        val h = host.lowercase()
        return IN_APP_HOST_SUFFIXES.any { h == it || h.endsWith(".$it") }
    }

    private fun openExternal(uri: Uri) {
        // Hanya http/https yang boleh keluar; skema lain (file:,
        // intent:, handler aplikasi sembarang) ditolak diam-diam.
        if (uri.scheme != "http" && uri.scheme != "https") return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: Exception) {
            toast(s("Tidak ada aplikasi untuk membuka tautan ini.",
                "No app can open this link."))
        }
    }

    private fun stopAllLoading() {
        for (web in webViews.values) web.stopLoading()
        popupWebView?.stopLoading()
        // Fail-closed juga untuk refresh latar: berhenti total,
        // cache lama tetap tampil.
        bgRefreshQueue.clear()
        bgRefreshAccountId?.let { finishBackgroundRefresh(it) }
    }

    // ---------------- Dialog akun & profil ----------------

    private fun nameInputDialog(
        title: String,
        initial: String,
        positive: String,
        onOk: (String) -> Unit
    ) {
        val input = EditText(this).apply {
            setText(initial)
            setSelection(text.length)
            hint = s("Nama", "Name")
        }
        val pad = dp(20)
        val container = LinearLayout(this).apply {
            setPadding(pad, dp(8), pad, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(positive) { _, _ -> onOk(sanitizeName(input.text.toString())) }
            .setNegativeButton(s("Batal", "Cancel"), null)
            .show()
    }

    private fun addAccountDialog() {
        if (!multiProfileSupported) {
            toast(
                s(
                    "HP ini tidak mendukung profil terpisah; akun tambahan " +
                        "tidak aman di sini.",
                    "This phone does not support separate profiles; extra " +
                        "accounts are not safe here."
                )
            )
            return
        }
        // Slot Multi AI: Muse/Claude/ChatGPT/Gemini/URL sendiri,
        // tiap slot sesi WebView terpisah (maks 20 per provider).
        val labels = AiProviders.ALL.map { provider ->
            val count = accounts.count { it.provider == provider.id }
            provider.label + "  ($count/" +
                "${AiProviders.MAX_SLOTS_PER_PROVIDER})"
        }
        AlertDialog.Builder(this)
            .setTitle(s("Tambah slot AI", "Add AI slot"))
            .setItems(labels.toTypedArray()) { _, which ->
                val provider = AiProviders.ALL[which]
                val count = accounts.count { it.provider == provider.id }
                if (count >= AiProviders.MAX_SLOTS_PER_PROVIDER) {
                    toast(s(
                        "Slot ${provider.label} sudah 20, batas tercapai.",
                        "${provider.label} slots already at 20."))
                    return@setItems
                }
                val layout = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20), dp(8), dp(20), dp(8))
                }
                val nameInput = EditText(this).apply {
                    setText(provider.label + " " + (count + 1))
                    setSelection(text.length)
                    hint = s("Nama slot", "Slot name")
                }
                layout.addView(nameInput)
                val urlInput = EditText(this).apply {
                    hint = s(
                        "URL target (kosong = ${provider.defaultUrl})",
                        "Target URL (empty = ${provider.defaultUrl})")
                    setSingleLine(true)
                }
                layout.addView(urlInput)
                AlertDialog.Builder(this)
                    .setTitle(s(
                        "Slot ${provider.label} baru",
                        "New ${provider.label} slot"))
                    .setView(layout)
                    .setPositiveButton(s("Tambah", "Add")) { _, _ ->
                        val name = nameInput.text.toString().trim()
                            .ifBlank { provider.label }
                        val account = Account(
                            UUID.randomUUID().toString(), name,
                            provider = provider.id,
                            targetUrl = urlInput.text.toString().trim())
                        accounts.add(account)
                        store.saveAccounts(accounts)
                        switchAccount(account.id)
                        renderAccounts()
                    }
                    .setNegativeButton(s("Batal", "Cancel"), null)
                    .show()
            }
            .setNegativeButton(s("Batal", "Cancel"), null)
            .show()
    }

    private fun accountMenuDialog(account: Account? = accounts.firstOrNull { it.id == activeAccountId }) {
        if (account == null) return
        // Edit tidak pindah akun dan tidak menutup dashboard.
        val index = accounts.indexOfFirst { it.id == account.id }
        val items = mutableListOf(
            s("Info akun", "Account info"),
            s("Ganti nama akun", "Rename account"),
            s("Email login", "Login email"),
            s("Cookie sesi", "Session cookies"),
            if (account.sleeping) {
                s("Bangunkan akun", "Wake account")
            } else {
                s("Tidurkan akun (hemat RAM)", "Sleep account (save RAM)")
            }
        )
        if (index > 0) items.add(s("Pindah lebih awal", "Move earlier"))
        if (index in 0 until accounts.size - 1) {
            items.add(s("Pindah lebih akhir", "Move later"))
        }
        items.add(s("Hapus akun", "Delete account"))
        val title = if (account.email.isEmpty()) {
            account.name
        } else {
            "${account.name} — ${account.email}"
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(items.toTypedArray()) { _, which ->
                when (items[which]) {
                    s("Ganti nama akun", "Rename account") ->
                        nameInputDialog(
                            s("Ganti nama akun", "Rename account"),
                            account.name, s("Simpan", "Save")
                        ) { name ->
                            account.name = name
                            store.saveAccounts(accounts)
                            renderAccounts()
                        }
                    s("Info akun", "Account info") -> accountInfoDialog(account)
                    s("Email login", "Login email") -> emailDialog(account)
                    s("Cookie sesi", "Session cookies") -> cookieDialog(account)
                    s("Tidurkan akun (hemat RAM)", "Sleep account (save RAM)") ->
                        sleepAccount(account)
                    s("Bangunkan akun", "Wake account") -> wakeAccount(account)
                    s("Pindah lebih awal", "Move earlier") ->
                        moveAccount(account, -1)
                    s("Pindah lebih akhir", "Move later") ->
                        moveAccount(account, +1)
                    else -> confirmDeleteAccount(account)
                }
            }
            .setNegativeButton(s("Batal", "Cancel"), null)
            .show()
    }

    /** Urutkan ulang akun (perapian daftar); urutan tersimpan. */
    private fun moveAccount(account: Account, delta: Int) {
        val from = accounts.indexOfFirst { it.id == account.id }
        val to = from + delta
        if (from < 0 || to !in accounts.indices) return
        accounts.removeAt(from)
        accounts.add(to, account)
        store.saveAccounts(accounts)
        renderAccounts()
    }

    /**
     * Email login per akun: hanya email, tidak pernah password.
     * Autofill mengisi field email kosong di muse.ai untuk akun ini;
     * bisa dimatikan atau emailnya dihapus kapan saja di sini.
     */
    private fun emailDialog(account: Account) {
        val input = EditText(this).apply {
            setText(account.email)
            setSelection(text.length)
            hint = s("email@contoh.com", "email@example.com")
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            isSingleLine = true
        }
        val autofillSwitch = SwitchCompat(this).apply {
            setText(
                s(
                    "Isi otomatis field email di muse.ai",
                    "Auto-fill the email field on muse.ai"
                )
            )
            isChecked = account.emailAutofill
            setPadding(0, dp(12), 0, 0)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(
                label(
                    s(
                        "Email ini hanya dipakai mengisi field email " +
                            "login muse.ai untuk akun ${account.name} " +
                            "bila field-nya kosong. Password tidak pernah " +
                            "disimpan atau diisi aplikasi.",
                        "This email is only used to fill the muse.ai " +
                            "login email field for account " +
                            "${account.name} when the field is empty. " +
                            "Passwords are never stored or filled by " +
                            "the app."
                    ),
                    14f, color = inkSecondary
                )
            )
            addView(input.apply {
                (layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(10)
            })
            addView(autofillSwitch)
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(s("Email login", "Login email"))
            .setView(container)
            .setPositiveButton(s("Simpan", "Save"), null)
            .setNegativeButton(s("Batal", "Cancel"), null)
        if (account.email.isNotEmpty()) {
            builder.setNeutralButton(s("Hapus email", "Delete email")) { _, _ ->
                account.email = ""
                store.saveAccounts(accounts)
                renderAccounts()
                toast(
                    s(
                        "Email login dihapus untuk akun ini.",
                        "Login email removed for this account."
                    )
                )
            }
        }
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener {
                    // Invalid: dialog tetap terbuka, ketikan tidak hilang.
                    if (saveEmail(account, input, autofillSwitch)) {
                        dialog.dismiss()
                    }
                }
        }
        dialog.show()
    }


    /** Simpan email akun; false bila invalid (dialog tetap terbuka). */
    private fun saveEmail(
        account: Account,
        input: EditText,
        autofillSwitch: SwitchCompat
    ): Boolean {
        val raw = input.text.toString().trim()
        val normalized = normalizeEmail(raw)
        when {
            raw.isEmpty() -> {
                account.email = ""
                account.emailAutofill = autofillSwitch.isChecked
                store.saveAccounts(accounts)
                renderAccounts()
                toast(
                    s(
                        "Email login dihapus untuk akun ini.",
                        "Login email removed for this account."
                    )
                )
            }
            normalized == null -> {
                toast(
                    s(
                        "Email tidak valid, tidak disimpan.",
                        "That email is not valid, so it was not saved."
                    )
                )
                return false
            }
            else -> {
                account.email = normalized
                account.emailAutofill = autofillSwitch.isChecked
                store.saveAccounts(accounts)
                renderAccounts()
                toast(
                    s(
                        "Email login tersimpan untuk akun ini.",
                        "Login email saved for this account."
                    )
                )
                if (account.id == activeAccountId) {
                    activeWebView()?.let { maybeAutofillEmail(it, account.id) }
                }
            }
        }
        return true
    }

    /**
     * Coba isi field email login akun ini. Form login SPA bisa muncul
     * sesudah onPageFinished, jadi dicoba beberapa kali dengan jeda;
     * berhenti begitu terisi/sudah ada isinya. Syarat ketat ada di
     * shouldAutofillEmail (host muse.ai, opt-in, tidak diblokir).
     */
    private fun maybeAutofillEmail(web: WebView, accountId: String) {
        val account = accounts.firstOrNull { it.id == accountId } ?: return
        val host = web.url?.let { Uri.parse(it).host }
        if (!shouldAutofillEmail(
                host, account.email, account.emailAutofill, vpnState.blocked
            )
        ) {
            return
        }
        for (delayMs in longArrayOf(400, 1_200, 2_500, 4_500)) {
            mainHandler.postDelayed({
                val current = accounts.firstOrNull { it.id == accountId }
                    ?: return@postDelayed
                val currentHost = web.url?.let { Uri.parse(it).host }
                if (!shouldAutofillEmail(
                        currentHost, current.email, current.emailAutofill,
                        vpnState.blocked
                    )
                ) {
                    return@postDelayed
                }
                web.evaluateJavascript(
                    emailAutofillScript(current.email)
                ) { result ->
                    if (result?.contains("filled") == true) {
                        AppLog.log("email_autofilled")
                    }
                }
            }, delayMs)
        }
    }

    /**
     * Halaman artifact-like emulator (debug saja, origin muse.ai):
     * render HTML/JS, tombol, storage per akun, link download +
     * link keluar, permission query, RTC/geolocation diblokir.
     * Hasil dilaporkan via console MUSEDECK_TEST.
     */
    private fun debugArtifactTestPage(): String = """
        <!doctype html><html><head><meta charset="utf-8">
        <style>body{font-family:sans-serif}.card{border:1px solid #888;
        border-radius:12px;padding:16px}</style></head><body>
        <div class="card">
          <h1 id="title">Artifact uji</h1>
          <p id="rendered">belum render</p>
          <button id="counterBtn" type="button">Hitung</button>
          <span id="count">0</span>
          <p><a id="downloadLink" href="/artifact-download.txt"
            download>Unduh file uji</a></p>
          <p><a id="externalLink" href="https://example.com/"
            target="_blank" rel="noopener">Link keluar</a></p>
          <p id="mediaLinks"></p>
        </div>
        <script>
          var results = [];
          document.getElementById('rendered').textContent = 'render-ok';
          results.push('artifact=' +
            (document.getElementById('rendered').textContent === 'render-ok'
              ? 'render-ok' : 'render-gagal'));
          var count = 0;
          document.getElementById('counterBtn')
            .addEventListener('click', function() {
              count++;
              document.getElementById('count').textContent = count;
            });
          document.getElementById('counterBtn').click();
          document.getElementById('counterBtn').click();
          results.push('button=' + (count === 2 ? 'clicked' : 'gagal'));
          try {
            var existing = localStorage.getItem('artifact_marker');
            if (existing) {
              results.push('storage=existing');
            } else {
              localStorage.setItem('artifact_marker', 'ada');
              results.push('storage=fresh');
            }
          } catch (e) {
            results.push('storage=error');
          }
          results.push('download-link=' +
            (document.getElementById('downloadLink') ? 'present' : 'missing'));
          results.push('external-link=' +
            (document.getElementById('externalLink') ? 'present' : 'missing'));
          var rtc = 'unknown';
          try {
            new RTCPeerConnection();
            rtc = 'allowed';
          } catch (e) {
            rtc = 'blocked';
          }
          results.push('rtc=' + rtc);
          function report(extra) {
            console.log('MUSEDECK_TEST ' + results.join(' ') + extra);
          }
          var reported = false;
          function reportOnce(extra) {
            if (reported) return;
            reported = true;
            report(extra);
            document.getElementById('downloadLink').click();
            // Media downloads: PNG blob (named + generic + duplicate),
            // JPG data URL, MP4 blob. The emulator test verifies the
            // saved files (name, size, magic bytes) in Downloads.
            var pngBytes = new Uint8Array([
              0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a,0,0,0,0x0d,
              0x49,0x48,0x44,0x52,0,0,0,1,0,0,0,1,8,6,0,0,0,0x1f,
              0x15,0xc4,0x89,0,0,0,0x0a,0x49,0x44,0x41,0x54,0x78,
              0x9c,0x63,0,1,0,0,0,5,0,1,0x0d,0x0a,0x2d,0xb4,0,0,
              0,0,0x49,0x45,0x4e,0x44,0xae,0x42,0x60,0x82]);
            var jpgB64 = '/9j/4AAQSkZJRgABAQEASABIAAD/2wBDAP//////' +
              '////////////////////////////////////////////////////////////////////' +
              '////////////////2wBDAf//////////////////////////////////////////////////' +
              '////////////////////////////////////////////////////////////wAARCAABAAEDASIA' +
              'AhEBAxEB/8QAFAABAAAAAAAAAAAAAAAAAAAACf/EABQQAQAAAAAAAAAAAAAAAAAAAAD/' +
              'xAAUAQEAAAAAAAAAAAAAAAAAAAAA/8QAFBEBAAAAAAAAAAAAAAAAAAAAAP/aAAwDAQACEQMR' +
              'AD8AvwH/2Q==';
            var mp4Bytes = new Uint8Array([
              0,0,0,0x18,0x66,0x74,0x79,0x70,0x69,0x73,0x6f,0x6d,
              0,0,0,0,0x69,0x73,0x6f,0x6d,0x69,0x73,0x6f,0x32,
              0,0,0,0x08,0x66,0x72,0x65,0x65,0,0,0,0x08,0x6d,
              0x64,0x61,0x74]);
            function mediaLink(id, href, name) {
              var a = document.createElement('a');
              a.id = id; a.href = href; a.download = name;
              a.textContent = name;
              document.getElementById('mediaLinks').appendChild(a);
              return a;
            }
            var pngUrl = URL.createObjectURL(
              new Blob([pngBytes], {type: 'image/png'}));
            var mp4Url = URL.createObjectURL(
              new Blob([mp4Bytes], {type: 'video/mp4'}));
            var links = [
              mediaLink('dlPng', pngUrl, 'muse-test-photo.png'),
              mediaLink('dlPngDup', pngUrl, 'muse-test-photo.png'),
              mediaLink('dlGeneric', pngUrl, 'download'),
              mediaLink('dlJpg', 'data:image/jpeg;base64,' + jpgB64,
                'muse-test-photo.jpg'),
              mediaLink('dlMp4', mp4Url, 'muse-test-video.mp4'),
              mediaLink('dlPdf', URL.createObjectURL(new Blob(
                ['%PDF-1.4\n1 0 obj<</Type/Catalog>>endobj\n%%EOF'],
                {type: 'application/pdf'})), 'muse-test-doc.pdf'),
              mediaLink('dlZip', URL.createObjectURL(new Blob(
                [new Uint8Array([0x50,0x4b,0x03,0x04,20,0,0,0,0,0])],
                {type: 'application/zip'})), 'muse-test-archive.zip'),
              mediaLink('dlWav', URL.createObjectURL(new Blob(
                [new Uint8Array([0x52,0x49,0x46,0x46,36,0,0,0,0x57,
                  0x41,0x56,0x45,0x66,0x6d,0x74,0x20])],
                {type: 'audio/wav'})), 'muse-test-audio.wav'),
              mediaLink('dlTxt', URL.createObjectURL(new Blob(
                ['catatan uji muse deck\n'],
                {type: 'text/plain'})), 'muse-test-notes.txt'),
              mediaLink('dlJson', URL.createObjectURL(new Blob(
                ['{"muse":"deck","ok":true}'],
                {type: 'application/json'})), 'muse-test-data.json'),
              mediaLink('dlCsv', URL.createObjectURL(new Blob(
                ['nama,nilai\ndeck,100\n'],
                {type: 'text/csv'})), 'muse-test-table.csv'),
              mediaLink('dlHtml', URL.createObjectURL(new Blob(
                ['<!doctype html><html><body>artifact</body></html>'],
                {type: 'text/html'})), 'muse-test-artifact.html')
            ];
            links.forEach(function(a, i) {
              setTimeout(function() { a.click(); }, 700 * (i + 1));
            });
          }
          if (navigator.permissions && navigator.permissions.query) {
            navigator.permissions.query({name: 'microphone'})
              .then(function(status) {
                reportOnce(' perm=' + status.state);
              })
              .catch(function() { reportOnce(' perm=error'); });
          } else {
            reportOnce(' perm=unsupported');
          }
          setTimeout(function() { reportOnce(' perm=timeout'); }, 5000);
        </script>
        </body></html>
    """.trimIndent()

    /** Halaman uji autofill emulator (debug saja, origin muse.ai). */
    private fun debugAutofillTestPage(): String = """
        <!doctype html><html><body>
        <input type="email" name="email" autocomplete="email">
        <input type="password" name="password" autocomplete="current-password">
        <script>
          var tries = 0;
          var timer = setInterval(function() {
            tries++;
            var email = document.querySelector('input[type=email]').value;
            var pass = document.querySelector('input[type=password]').value;
            if (email || tries > 40) {
              clearInterval(timer);
              console.log('MUSEDECK_TEST autofill=' +
                (email ? 'email-filled' : 'email-empty') +
                ' password=' + (pass ? 'filled' : 'empty'));
            }
          }, 250);
        </script>
        </body></html>
    """.trimIndent()

    private fun confirmDeleteAccount(account: Account) {
        AlertDialog.Builder(this)
            .setTitle(s("Hapus akun \"${account.name}\"?", "Delete account \"${account.name}\"?"))
            .setMessage(
                s(
                    "Data login akun ini di Muse Deck ikut hilang. " +
                        "Akun Muse-nya sendiri tidak terhapus.",
                    "This account's login data in Muse Deck will be removed. " +
                        "The Muse account itself is not deleted."
                )
            )
            .setPositiveButton(s("Hapus", "Delete")) { _, _ -> deleteAccount(account) }
            .setNegativeButton(s("Batal", "Cancel"), null)
            .show()
    }

    private fun deleteAccount(account: Account) {
        hideSleepingPlaceholder()
        webViews.remove(account.id)?.let { web ->
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            try {
                ProfileStore.getInstance().deleteProfile(profileName(account.id))
            } catch (e: Exception) {
                // Profil mungkin belum pernah dibuat; lanjut.
            }
        } else {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }
        store.clearMediaDecisionsForAccount(account.id)
        store.deleteAccountCookies(account.id)
        store.deleteProfileCache(account.id)
        usageByAccount.remove(account.id)
        avatarByAccount.remove(account.id)
        profileUpdatedAtMs.remove(account.id)
        if (bgRefreshAccountId == account.id) finishBackgroundRefresh(account.id)
        bgRefreshQueue.removeAll { it == account.id }
        accounts.removeAll { it.id == account.id }
        if (accounts.isEmpty()) {
            accounts.add(Account(UUID.randomUUID().toString(), s("Akun 1", "Account 1")))
        }
        store.saveAccounts(accounts)
        if (accounts.none { it.id == activeAccountId }) {
            // Yang dihapus akun aktif: pindah ke akun pertama.
            activeAccountId = accounts.first().id
            store.activeAccountId = activeAccountId
            renderAccounts()
            showAccount(activeAccountId!!, loadHome = !vpnState.blocked)
        } else {
            renderAccounts()
        }
        toast(s("Akun dihapus.", "Account deleted."))
    }

    private fun manageProfilesDialog() {
        if (profiles.isEmpty()) {
            toast(s("Belum ada profil. Import file .conf dulu.",
                "No profile yet. Import a .conf file first."))
            return
        }
        // Profil terpilih di atas + bertanda ✓, sisanya urut nama:
        // daftar rapi dan pilihan aktif langsung kelihatan.
        val ordered = profiles.sortedWith(
            compareByDescending<VpnProfile> { it.id == store.selectedProfileId }
                .thenBy { it.name.lowercase() }
        )
        val selected = profiles.firstOrNull { it.id == store.selectedProfileId }
        choiceDialog(
            title = s("Profil VPN", "VPN profiles"),
            message = s(
                "Terpilih: ${selected?.name ?: "belum ada"}. " +
                    "Ketuk profil untuk memakai, mengganti nama, atau menghapus.",
                "Selected: ${selected?.name ?: "none yet"}. " +
                    "Tap a profile to use, rename, or delete it."
            ),
            choices = ordered.map { profile ->
                val mark = if (profile.id == store.selectedProfileId) "✓ " else ""
                "$mark${profile.name}  (${profile.endpoint})"
            },
            negativeLabel = s("Tutup", "Close")
        ) { which ->
            val profile = ordered[which]
            AlertDialog.Builder(this)
                .setTitle(profile.name)
                .setItems(arrayOf(s("Pakai profil ini", "Use this profile"), s("Ganti nama", "Rename"), s("Hapus profil", "Delete profile"))) { _, action ->
                    when (action) {
                        0 -> {
                            store.selectedProfileId = profile.id
                            updateManageProfilesLabel()
                            if (vpnState.vpnDesired) requestConnect(profile)
                        }
                        1 -> nameInputDialog(s("Ganti nama profil", "Rename profile"), profile.name, s("Simpan", "Save")) { name ->
                            store.renameProfile(profile.id, name)
                            profiles = store.loadProfiles()
                            updateManageProfilesLabel()
                                            }
                        2 -> confirmDeleteProfile(profile)
                    }
                }
                .setNegativeButton(s("Batal", "Cancel"), null)
                .show()
        }
    }

    private fun confirmDeleteProfile(profile: VpnProfile) {
        if (vpnState.vpnDesired && vpnState.profileId == profile.id) {
            toast(
                s(
                    "Profil ini sedang dipakai. Matikan VPN dulu sebelum menghapus.",
                    "This profile is in use. Turn the VPN off before deleting it."
                )
            )
            return
        }
        AlertDialog.Builder(this)
            .setTitle(s("Hapus profil \"${profile.name}\"?", "Delete profile \"${profile.name}\"?"))
            .setMessage(
                s(
                    "Config terenkripsi profil ini dihapus dari HP. " +
                        "File .conf aslinya tidak berubah.",
                    "This profile's encrypted config will be removed from the " +
                        "phone. The original .conf file is unchanged."
                )
            )
            .setPositiveButton(s("Hapus", "Delete")) { _, _ ->
                store.deleteProfile(profile.id)
                profiles = store.loadProfiles()
                updateManageProfilesLabel()
                        toast(s("Profil dihapus.", "Profile deleted."))
            }
            .setNegativeButton(s("Batal", "Cancel"), null)
            .show()
    }

    private fun importConf(uri: Uri) {
        io.execute {
            try {
                val text = contentResolver.openInputStream(uri)?.use { input ->
                    val bytes = input.readBytes()
                    if (bytes.size > 64 * 1024) {
                        throw WgConfException("File config terlalu besar (maks 64 KB).")
                    }
                    String(bytes, Charsets.UTF_8)
                } ?: throw WgConfException("File tidak bisa dibuka.")
                val parsed = WgConfParser.parse(text)
                val suggested = sanitizeName(
                    queryDisplayName(uri)?.removeSuffix(".conf"),
                    "Windscribe ${parsed.peer.endpoint.host}"
                )
                runOnUiThread {
                    nameInputDialog(s("Nama profil VPN", "VPN profile name"), suggested, s("Simpan", "Save")) { name ->
                        io.execute {
                            try {
                                val profile = store.addProfile(name, text, parsed.summary())
                                runOnUiThread {
                                    profiles = store.loadProfiles()
                                    if (!vpnState.vpnDesired) {
                                        store.selectedProfileId = profile.id
                                    }
                                    updateManageProfilesLabel()
                                                                toast(
                                        s(
                                            "Profil \"${profile.name}\" tersimpan " +
                                                "terenkripsi. Nyalakan tombol VPN " +
                                                "untuk memakai.",
                                            "Profile \"${profile.name}\" saved " +
                                                "encrypted. Turn on the VPN switch " +
                                                "to use it."
                                        )
                                    )
                                }
                            } catch (e: Exception) {
                                runOnUiThread {
                                    errorDialog(
                                        s("Gagal menyimpan profil", "Failed to save profile"),
                                        localizeErrorMessage(e.message, uiLang)
                                    )
                                }
                            }
                        }
                    }
                }
            } catch (e: WgConfException) {
                runOnUiThread {
                    toast(
                        if (e.message != null) {
                            localizeErrorMessage(e.message, uiLang)
                        } else {
                            s("File config tidak valid.", "The config file is not valid.")
                        }
                    )
                }
            } catch (e: Exception) {
                runOnUiThread {
                    toast(
                        s(
                            "Import gagal: ${e.message ?: "alasan tidak dikenal"}",
                            "Import failed: " + localizeErrorMessage(e.message, uiLang)
                        )
                    )
                }
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    } catch (e: Exception) {
        null
    }

    // ---------------- Alur VPN (fail-closed) ----------------

    private fun dispatch(event: VpnEvent) {
        vpnState = transition(vpnState, event)
    }

    private fun onToggleOn() {
        if (allAccountsOff()) {
            // Semua akun OFF: VPN + deteksi IP tidak dinyalakan.
            vpnSwitch.isChecked = false
            toast(s(
                "Semua akun OFF. Nyalakan satu akun dulu, baru VPN.",
                "All accounts are OFF. Turn one account on first, " +
                    "then the VPN."))
            return
        }
        val selected = profiles.firstOrNull { it.id == store.selectedProfileId }
            ?: profiles.firstOrNull()
        if (selected == null) {
            vpnSwitch.isChecked = false
            toast(
                s(
                    "Import file .conf Windscribe dulu, baru nyalakan VPN.",
                    "Import a Windscribe .conf file first, then turn on the VPN."
                )
            )
            importLauncher.launch(arrayOf("*/*"))
            return
        }
        store.selectedProfileId = selected.id
        cancelVpnReconnect(resetAttempt = true)
        requestConnect(selected)
    }

    private fun onToggleOff() {
        cancelVpnReconnect(resetAttempt = true)
        vpnWasFailed = false
        store.vpnDesiredOn = false
        val generation = vpnState.generation + 1
        dispatch(VpnEvent.GoDirect(lastDirectIp))
        stopMonitor()
        renderState()
        io.execute {
            intentionalStop = true
            tunnelManager.stop()
            intentionalStop = false
            // Semua akun OFF: tanpa probe IP, tanpa reload.
            val ip = if (anyAccountOn()) IpProbe.fetchPublicIp() else null
            if (ip != null) lastDirectIp = ip
            runOnUiThread {
                if (!isCurrent(vpnState, generation)) return@runOnUiThread
                dispatch(VpnEvent.IpRefresh(ip))
                renderState()
                if (anyAccountOn()) activeWebView()?.reload()
            }
        }
    }

    private fun requestConnect(profile: VpnProfile) {
        // Gerbang pusat: semua akun OFF = VPN tidak disambung dari
        // jalur mana pun (toggle, Coba lagi, ganti profil, startup).
        if (allAccountsOff()) {
            toast(s(
                "Semua akun OFF. Nyalakan satu akun dulu, baru VPN.",
                "All accounts are OFF. Turn one account on first, " +
                    "then the VPN."))
            renderState()
            return
        }
        val consent = tunnelManager.prepareIntent()
        if (consent != null) {
            // Blokir dulu selama menunggu izin: jangan muat Muse direct.
            dispatch(VpnEvent.ConnectStart(profile.id, profile.name, lastDirectIp))
            stopAllLoading()
            renderState()
            pendingConnectProfile = profile
            vpnConsentLauncher.launch(consent)
            return
        }
        connectVpn(profile)
    }

    private fun connectVpn(profile: VpnProfile) {
        store.vpnDesiredOn = true
        dispatch(VpnEvent.ConnectStart(profile.id, profile.name, lastDirectIp))
        val generation = vpnState.generation
        stopAllLoading()
        renderState()

        io.execute {
            try {
                // IP asli dicatat selagi tunnel mati (untuk bukti berganti).
                if (!tunnelManager.isUp() && anyAccountOn()) {
                    IpProbe.fetchPublicIp()?.let { lastDirectIp = it }
                }
                if (!isCurrent(vpnState, generation)) return@execute

                val confText = store.readConfText(profile.id)
                val parsed = WgConfParser.parse(confText)
                val runtimeConf = WgConfParser.buildRuntimeConf(parsed, packageName)

                intentionalStop = true
                tunnelManager.stop()
                intentionalStop = false
                if (!isCurrent(vpnState, generation)) return@execute
                tunnelManager.start(runtimeConf)

                // Probe IP lewat tunnel sampai terbukti berganti.
                val deadline = System.currentTimeMillis() + CONNECT_TIMEOUT_MS
                var verifiedIp: String? = null
                var lastSeenIp: String? = null
                while (System.currentTimeMillis() < deadline) {
                    if (!isCurrent(vpnState, generation)) return@execute
                    if (!anyAccountOn()) return@execute
                    val ip = IpProbe.fetchPublicIp(timeoutMs = 5_000)
                    if (ip != null) {
                        lastSeenIp = ip
                        if (lastDirectIp == null || ip != lastDirectIp) {
                            verifiedIp = ip
                            break
                        }
                    }
                    Thread.sleep(1_500)
                }
                runOnUiThread {
                    if (!isCurrent(vpnState, generation)) return@runOnUiThread
                    if (verifiedIp != null) {
                        if (vpnWasFailed) {
                            vpnWasFailed = false
                            EventNotifications.notifyVpnReconnected(
                                this@MainActivity, store
                            )
                        }
                        cancelVpnReconnect(resetAttempt = true)
                        vpnProbeFailStreak = 0
                        dispatch(VpnEvent.ConnectOk(verifiedIp))
                        renderState()
                        startMonitor(generation)
                        val web = activeWebView()
                        if (web?.url == null) web?.loadUrl(homeUrlFor(activeAccountId)) else web.reload()
                    } else {
                        val reason = when {
                            lastSeenIp != null && lastSeenIp == lastDirectIp -> s(
                                "IP tidak berubah setelah tunnel naik ($lastSeenIp). " +
                                    "Trafik tetap diblokir. Periksa lokasi/port .conf, " +
                                    "lalu Coba lagi atau matikan VPN.",
                                "The IP did not change after the tunnel came up " +
                                    "($lastSeenIp). Traffic stays blocked. Check the " +
                                    ".conf location/port, then Try again or turn the VPN off."
                            )
                            else -> s(
                                "Tunnel naik tapi IP publik tidak terverifikasi " +
                                    "(jaringan mungkin memblokir UDP). Trafik tetap " +
                                    "diblokir. Coba jaringan lain, Coba lagi, " +
                                    "atau matikan VPN.",
                                "The tunnel came up but the public IP could not be " +
                                    "verified (the network may block UDP). Traffic " +
                                    "stays blocked. Try another network, Try again, " +
                                    "or turn the VPN off."
                            )
                        }
                        AppLog.log("vpn_failed ip_not_verified")
                        vpnWasFailed = true
                        EventNotifications.notifyVpnDropped(
                            this@MainActivity, store
                        )
                        dispatch(VpnEvent.ConnectFail(reason))
                        renderState()
                        scheduleVpnReconnect(s(
                            "IP publik tidak terverifikasi",
                            "public IP not verified"))
                    }
                }
            } catch (e: WgConfException) {
                AppLog.log("vpn_failed config: ${e.message}")
                runOnUiThread {
                    if (!isCurrent(vpnState, generation)) return@runOnUiThread
                    dispatch(VpnEvent.ConnectFail(localizeErrorMessage(e.message, uiLang)))
                    renderState()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (!isCurrent(vpnState, generation)) return@runOnUiThread
                    dispatch(
                        VpnEvent.ConnectFail(
                            s(
                                "Gagal menyambung: ${e.message ?: "alasan tidak dikenal"}. " +
                                    "Trafik tetap diblokir.",
                                "Failed to connect: " +
                                    localizeErrorMessage(e.message, uiLang) +
                                    " Traffic stays blocked."
                            )
                        )
                    )
                    renderState()
                }
            }
        }
    }

    private var monitorGeneration: Long = -1

    // Auto-reconnect VPN: percobaan terjadwal + hitungan probe
    // gagal beruntun. Maks 5x, backoff 10/30/60/120/240 detik,
    // fail-closed selama reconnect, hanya bila ada akun ON.
    private var vpnReconnectAttempt = 0
    private var vpnReconnectRunnable: Runnable? = null
    private var vpnProbeFailStreak = 0

    private fun startMonitor(generation: Long) {
        monitorGeneration = generation
        mainHandler.postDelayed(object : Runnable {
            override fun run() {
                if (monitorGeneration != generation ||
                    vpnState.status != VpnStatus.CONNECTED ||
                    !isCurrent(vpnState, generation) ||
                    !anyAccountOn()
                ) {
                    // Semua akun OFF: monitor berhenti, tanpa
                    // probe IP dan tanpa jadwal ulang.
                    return
                }
                io.execute {
                    val up = tunnelManager.isUp()
                    val ip = if (up) IpProbe.fetchPublicIp(timeoutMs = 5_000) else null
                    runOnUiThread {
                        if (monitorGeneration != generation ||
                            vpnState.status != VpnStatus.CONNECTED
                        ) {
                            return@runOnUiThread
                        }
                        when {
                            !up -> {
                                vpnProbeFailStreak = 0
                                vpnWasFailed = true
                                EventNotifications.notifyVpnDropped(
                                    this@MainActivity, store
                                )
                                dispatch(
                                    VpnEvent.ConnectFail(
                                        s(
                                            "Tunnel VPN putus. Trafik diblokir supaya IP " +
                                                "asli tidak bocor. Klik Coba lagi, atau matikan VPN.",
                                            "The VPN tunnel dropped. Traffic is blocked so " +
                                                "your real IP does not leak. Tap Try again, " +
                                                "or turn the VPN off."
                                        )
                                    )
                                )
                                stopAllLoading()
                                renderState()
                                scheduleVpnReconnect(s(
                                    "tunnel putus", "tunnel dropped"))
                            }
                            ip != null && lastDirectIp != null && ip == lastDirectIp -> {
                                vpnWasFailed = true
                                EventNotifications.notifyVpnDropped(
                                    this@MainActivity, store
                                )
                                dispatch(
                                    VpnEvent.ConnectFail(
                                        s(
                                            "IP kembali ke IP asli ($ip) padahal VPN " +
                                                "seharusnya nyala. Trafik diblokir. " +
                                                "Klik Coba lagi, atau matikan VPN.",
                                            "The IP returned to your real IP ($ip) even " +
                                                "though the VPN should be on. Traffic is " +
                                                "blocked. Tap Try again, or turn the VPN off."
                                        )
                                    )
                                )
                                stopAllLoading()
                                renderState()
                                scheduleVpnReconnect(s(
                                    "IP kembali ke IP asli",
                                    "IP returned to the real IP"))
                            }
                            ip != null -> {
                                vpnProbeFailStreak = 0
                                dispatch(VpnEvent.IpRefresh(ip))
                                renderState()
                            }
                            else -> {
                                // Probe IP gagal: 3x beruntun
                                // (±60 dtk) = trouble, reconnect.
                                vpnProbeFailStreak++
                                if (vpnProbeFailStreak >= 3) {
                                    vpnProbeFailStreak = 0
                                    scheduleVpnReconnect(s(
                                        "probe IP gagal 3x beruntun",
                                        "IP probe failed 3 times"))
                                }
                            }
                        }
                    }
                }
                mainHandler.postDelayed(this, MONITOR_INTERVAL_MS)
            }
        }, MONITOR_INTERVAL_MS)
    }

    private fun stopMonitor() {
        monitorGeneration = -1
    }

    private fun cancelVpnReconnect(resetAttempt: Boolean = false) {
        vpnReconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        vpnReconnectRunnable = null
        if (resetAttempt) vpnReconnectAttempt = 0
    }

    /**
     * VPN/proxy trouble: jadwalkan auto-reconnect tunnel dengan
     * backoff anti-spam. Hanya bila ada akun ON yang memakai
     * tunnel dan VPN memang diinginkan; semua akun OFF = tidak
     * reconnect, tidak deteksi apa pun. Status tetap FAILED
     * (fail-closed, IP asli tidak bocor) selama menunggu +
     * menyambung ulang. Batas 5 percobaan, sesudah itu berhenti
     * dan pengguna bisa Coba lagi manual.
     */
    private fun scheduleVpnReconnect(reason: String) {
        if (!anyAccountOn() || !store.vpnDesiredOn) return
        if (vpnReconnectRunnable != null) return
        if (vpnReconnectAttempt >= VPN_RECONNECT_MAX) {
            AppLog.log("vpn_reconnect_gave_up")
            return
        }
        val delays = longArrayOf(10_000, 30_000, 60_000, 120_000, 240_000)
        val delay = delays[vpnReconnectAttempt]
        vpnReconnectAttempt++
        val attempt = vpnReconnectAttempt
        val reconnectMessage = s(
            "VPN trouble ($reason). Auto-reconnect percobaan " +
                "$attempt/$VPN_RECONNECT_MAX dalam ${delay / 1000} " +
                "detik. Trafik tetap diblokir supaya IP asli tidak bocor.",
            "VPN trouble ($reason). Auto-reconnect attempt " +
                "$attempt/$VPN_RECONNECT_MAX in ${delay / 1000} " +
                "seconds. Traffic stays blocked so your real IP " +
                "does not leak.")
        // Transisi ConnectFail hanya dari CONNECTING/CONNECTED;
        // bila sudah FAILED, perbarui pesan status langsung
        // supaya hitungan mundur reconnect kelihatan di UI.
        if (vpnState.status == VpnStatus.FAILED) {
            vpnState = vpnState.copy(message = reconnectMessage)
        } else {
            dispatch(VpnEvent.ConnectFail(reconnectMessage))
        }
        stopAllLoading()
        renderState()
        AppLog.log("vpn_reconnect_scheduled attempt=$attempt")
        val runnable = Runnable {
            vpnReconnectRunnable = null
            if (!anyAccountOn() || !store.vpnDesiredOn) return@Runnable
            if (vpnState.status != VpnStatus.FAILED) return@Runnable
            val selected = profiles.firstOrNull {
                it.id == store.selectedProfileId
            } ?: profiles.firstOrNull() ?: return@Runnable
            AppLog.log("vpn_reconnect_attempt attempt=$attempt")
            requestConnect(selected)
        }
        vpnReconnectRunnable = runnable
        mainHandler.postDelayed(runnable, delay)
    }

    private fun refreshDirectIp() {
        // Deteksi IP hanya bila ada akun ON yang memakainya.
        if (!anyAccountOn()) return
        io.execute {
            val ip = IpProbe.fetchPublicIp()
            if (ip != null) lastDirectIp = ip
            runOnUiThread {
                if (vpnState.status == VpnStatus.DIRECT) {
                    dispatch(VpnEvent.IpRefresh(ip))
                    renderState()
                }
            }
        }
    }

    // ---------------- Info akun, cookie, unduhan, notifikasi ----------------

    private fun accountInfoDialog(account: Account) {
        val cookieCount = store.loadAccountCookies(account.id).size
        val message = buildString {
            appendLine(
                s("Email login: ", "Login email: ") +
                    account.email.ifEmpty {
                        s("belum diatur", "not set")
                    }
            )
            appendLine(
                s("Status login: ", "Sign-in status: ") +
                    sessionStatusLabel(account.sessionStatus, uiLang) +
                    when (account.sessionStatus) {
                        SessionStatus.MUSE_LOADED -> s(
                            " (halaman chat termuat)",
                            " (chat page loaded)"
                        )
                        SessionStatus.LOGIN_PAGE -> s(
                            " (halaman login tampil)",
                            " (login page is showing)"
                        )
                        else -> s(
                            " (belum ada bukti halaman chat/login)",
                            " (no chat/login page proof yet)"
                        )
                    }
            )
            appendLine(
                s("Keadaan: ", "State: ") + if (account.sleeping) {
                    s("tidur (WebView mati, hemat RAM)",
                        "sleeping (WebView off, saving RAM)")
                } else {
                    s("bangun", "awake")
                }
            )
            appendLine(
                relativeTimeLabel(
                    account.lastActiveMs, System.currentTimeMillis(), uiLang
                )
            )
            appendLine(
                s(
                    "Cookie sesi impor: $cookieCount tersimpan terenkripsi",
                    "Imported session cookies: $cookieCount stored encrypted"
                )
            )
            appendLine()
            append(
                s(
                    "Kuota/kredit: tidak ditampilkan. Tidak ada jalur " +
                        "resmi/stabil untuk membacanya dari aplikasi " +
                        "pihak ketiga, dan Muse Deck tidak mengarang " +
                        "angka. Cek kuota di halaman akun Muse itu " +
                        "sendiri.",
                    "Quota/credits: not shown. There is no official, " +
                        "stable way for a third-party app to read them, " +
                        "and Muse Deck does not invent numbers. Check " +
                        "quota on the Muse account page itself."
                )
            )
        }
        AlertDialog.Builder(this)
            .setTitle(account.name)
            .setMessage(message)
            .setPositiveButton(s("Tutup", "Close"), null)
            .show()
    }

    private fun cookieDialog(account: Account) {
        val count = store.loadAccountCookies(account.id).size
        val choices = mutableListOf(
            s("Impor / perbarui cookie", "Import / replace cookies")
        )
        if (count > 0) {
            choices.add(s("Hapus cookie tersimpan", "Delete stored cookies"))
        }
        choiceDialog(
            title = s("Cookie sesi", "Session cookies"),
            message = s(
                "Cookie sesi setara kunci masuk akun ${account.name}. " +
                    "Hanya impor cookie akunmu sendiri. Siapa pun yang " +
                    "memegangnya bisa masuk sebagai kamu, jadi jangan " +
                    "bagikan ke siapa pun. Di HP ini cookie disimpan " +
                    "terenkripsi (Android Keystore), hanya disuntikkan " +
                    "ke WebView akun ini untuk muse.ai, tidak pernah " +
                    "ditampilkan/dilog, dan bisa dihapus kapan saja. " +
                    "Saat ini: $count cookie tersimpan.",
                "Session cookies are equivalent to a sign-in key for " +
                    "account ${account.name}. Only import your own " +
                    "account's cookies. Anyone holding them can sign " +
                    "in as you, so never share them. On this phone " +
                    "they are stored encrypted (Android Keystore), " +
                    "injected only into this account's WebView for " +
                    "muse.ai, never displayed or logged, and can be " +
                    "deleted anytime. Currently: $count cookies stored."
            ),
            choices = choices,
            negativeLabel = s("Tutup", "Close")
        ) { which ->
            when (which) {
                0 -> cookieImportDialog(account)
                else -> {
                    store.deleteAccountCookies(account.id)
                    AppLog.log("cookies_deleted")
                    toast(
                        s(
                            "Cookie tersimpan dihapus. Sesi yang sudah " +
                                "terlanjur masuk di WebView tidak otomatis " +
                                "keluar; hapus akun bila ingin bersih total.",
                            "Stored cookies deleted. A session already " +
                                "signed in inside the WebView is not " +
                                "automatically signed out; delete the " +
                                "account for a full clean."
                        )
                    )
                }
            }
        }
    }

    private fun cookieImportDialog(account: Account) {
        val input = EditText(this).apply {
            hint = s(
                "nama=nilai; nama2=nilai2  — atau JSON cookie",
                "name=value; name2=value2  — or cookie JSON"
            )
            // Termasking seperti password: cookie setara kunci masuk.
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            minLines = 3
            maxLines = 6
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(
                label(
                    s(
                        "Tempel cookie sesi muse.ai akunmu sendiri " +
                            "(format header nama=nilai; … atau JSON). " +
                            "Domain selain muse.ai ditolak. Mengimpor " +
                            "menggantikan cookie tersimpan sebelumnya " +
                            "untuk akun ini.",
                        "Paste your own muse.ai session cookies " +
                            "(name=value; … header format or JSON). " +
                            "Domains other than muse.ai are rejected. " +
                            "Importing replaces this account's " +
                            "previously stored cookies."
                    ),
                    14f, color = inkSecondary
                )
            )
            addView(input)
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(s("Impor cookie sesi", "Import session cookies"))
            .setView(container)
            .setPositiveButton(s("Simpan terenkripsi", "Save encrypted"), null)
            .setNegativeButton(s("Batal", "Cancel"), null)
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener {
                    // Parse gagal: dialog tetap terbuka, tempelan
                    // cookie tidak hilang.
                    if (importCookies(account, input.text.toString())) {
                        input.text.clear()
                        dialog.dismiss()
                    }
                }
        }
        dialog.show()
    }


    /** Impor cookie; false bila ditolak parser (dialog tetap terbuka). */
    private fun importCookies(account: Account, rawText: String): Boolean {
        val cookies = try {
            parseCookieImport(rawText)
        } catch (e: CookieImportException) {
            errorDialog(
                s("Cookie ditolak", "Cookies rejected"),
                localizeErrorMessage(e.message, uiLang)
            )
            return false
        }
        io.execute {
            try {
                store.saveAccountCookies(account.id, cookies)
                runOnUiThread {
                    injectStoredCookies(account.id)
                    AppLog.log("cookies_imported")
                    toast(
                        s(
                            "${cookies.size} cookie tersimpan " +
                                "terenkripsi untuk akun ini.",
                            "${cookies.size} cookies stored " +
                                "encrypted for this account."
                        )
                    )
                    if (account.id == activeAccountId && !vpnState.blocked) {
                        activeWebView()?.reload()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    errorDialog(
                        s("Gagal menyimpan cookie", "Could not save cookies"),
                        localizeErrorMessage(e.message, uiLang)
                    )
                }
            }
        }
        return true
    }

    private fun downloadFolderLabel(): String {
        val tree = store.downloadTreeUri ?: return s(
            "Folder bawaan: Downloads", "Default folder: Downloads"
        )
        val name = try {
            DocumentsContract.getTreeDocumentId(Uri.parse(tree))
                .substringAfterLast(':').substringAfterLast('/')
        } catch (e: Exception) {
            ""
        }
        return s(
            "Folder custom: ${name.ifEmpty { "terpilih" }}",
            "Custom folder: ${name.ifEmpty { "selected" }}"
        )
    }

    private fun downloadsDialog() {
        val recent = store.recentDownloads()
        val choices = mutableListOf<String>()
        for (item in recent.take(10)) {
            choices.add("⬇ ${item.fileName}")
        }
        choices.add(s("Pilih folder download", "Choose download folder"))
        if (store.downloadTreeUri != null) {
            choices.add(
                s("Kembali ke folder Downloads", "Use the Downloads folder")
            )
        }
        val message = StringBuilder()
        message.append(downloadFolderLabel()).append("\n")
        message.append(s(
            "Foto/video ada di Galeri, file lain di Downloads. " +
                "Tekan lama foto/video di halaman Muse untuk " +
                "Simpan/Bagikan. Ketuk file di bawah untuk " +
                "Buka/Bagikan. Sulit download? Minta Muse kirim " +
                "link download atau share ke Google Drive.",
            "Photos/videos are in the Gallery, other files in " +
                "Downloads. Long-press a photo/video on the Muse " +
                "page to Save/Share. Tap a file below to " +
                "Open/Share. Download hard? Ask Muse for a " +
                "download link or a Google Drive share."
        ))
        if (recent.isEmpty()) {
            message.append("\n").append(s(
                "Belum ada unduhan dari aplikasi ini.",
                "No downloads from this app yet."
            ))
        }
        choiceDialog(
            title = s("Unduhan", "Downloads"),
            message = message.toString(),
            choices = choices,
            negativeLabel = s("Tutup", "Close")
        ) { which ->
            val recentCount = minOf(recent.size, 10)
            when {
                which < recentCount -> {
                    val item = recent[which]
                    choiceDialog(
                        title = item.fileName,
                        message = item.location,
                        choices = listOf(
                            s("Buka", "Open"),
                            s("Bagikan…", "Share…")
                        ),
                        negativeLabel = s("Batal", "Cancel")
                    ) { action ->
                        if (action == 0) {
                            openDownload(item.uri, item.mime)
                        } else {
                            shareDownload(
                                item.uri, item.mime, item.fileName
                            )
                        }
                    }
                }
                which == recentCount ->
                    downloadTreeLauncher.launch(null)
                else -> {
                    store.downloadTreeUri?.let { old ->
                        try {
                            contentResolver.releasePersistableUriPermission(
                                Uri.parse(old),
                                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            )
                        } catch (e: Exception) {
                            // Izin mungkin sudah dicabut sistem; lanjut.
                        }
                    }
                    store.downloadTreeUri = null
                    toast(
                        s(
                            "Download kembali ke folder Downloads.",
                            "Downloads go to the Downloads folder again."
                        )
                    )
                    downloadsDialog()
                }
            }
        }
    }

    /**
     * Save one download stream to the chosen folder. The first
     * bytes decide the real extension (magic bytes), the name never
     * overwrites an existing file, and a failure deletes the
     * partial file so no mystery `.bin` is left behind.
     */
    private fun saveDownloadStream(
        suggested: String?,
        mime: String?,
        totalBytes: Long = -1L,
        openInput: () -> InputStream
    ): SavedDownload {
        openInput().use { input ->
            val head = ByteArray(8192)
            var headLen = 0
            while (headLen < head.size) {
                val read = input.read(head, headLen, head.size - headLen)
                if (read < 0) break
                headLen += read
            }
            val headBytes = head.copyOf(headLen)
            val kind = sniffDownload(headBytes)
            val finalName = finalDownloadName(
                suggested, mime, headBytes, downloadTimestamp()
            )
            val finalMime = kind?.mime ?: mime?.substringBefore(';')
                ?.trim()?.takeIf { it.contains('/') }
                ?: extToMime(
                    splitDownloadName(finalName).second ?: ""
                ) ?: "application/octet-stream"
            val customTree = store.downloadTreeUri
            val onProgress: (Long) -> Unit = { done ->
                notifyDownloadProgress(finalName, done, totalBytes)
            }
            return when {
                customTree != null -> saveToCustomFolder(
                    customTree, finalName, finalMime, headBytes, input,
                    onProgress
                )
                Build.VERSION.SDK_INT >= 29 -> saveToMediaStoreDownloads(
                    finalName, finalMime, headBytes, input, onProgress
                )
                else -> saveToLegacyDownloads(
                    finalName, finalMime, headBytes, input, onProgress
                )
            }
        }
    }

    private fun writeDownloadBody(
        out: OutputStream,
        headBytes: ByteArray,
        input: InputStream,
        onProgress: (Long) -> Unit = {}
    ) {
        out.write(headBytes)
        var total = headBytes.size.toLong()
        onProgress(total)
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_DOWNLOAD_BYTES) {
                throw IllegalStateException("too-large")
            }
            out.write(buffer, 0, read)
            onProgress(total)
        }
        out.flush()
    }

    /** Progress notifikasi file besar; dibatasi 1x/detik. */
    private fun notifyDownloadProgress(
        fileName: String, done: Long, total: Long
    ) {
        if (total < 2L * 1024 * 1024) return
        val now = System.currentTimeMillis()
        if (now - lastProgressNotifyMs < 1_000L && done < total) return
        lastProgressNotifyMs = now
        EventNotifications.notifyDownloadProgress(
            this, store, fileName, done, total
        )
    }

    @androidx.annotation.RequiresApi(29)
    private fun saveToMediaStoreDownloads(
        finalName: String,
        finalMime: String,
        headBytes: ByteArray,
        input: InputStream,
        onProgress: (Long) -> Unit = {}
    ): SavedDownload {
        // Foto/video masuk Galeri (Pictures/Movies), file lain ke
        // Downloads. User awam mencari foto di Galeri, bukan folder.
        val isImage = finalMime.startsWith("image/")
        val isVideo = finalMime.startsWith("video/")
        val collection = when {
            isImage -> MediaStore.Images.Media.getContentUri(
                MediaStore.VOLUME_EXTERNAL_PRIMARY)
            isVideo -> MediaStore.Video.Media.getContentUri(
                MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else -> MediaStore.Downloads.getContentUri(
                MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val relativePath = when {
            isImage -> Environment.DIRECTORY_PICTURES + "/Muse Deck"
            isVideo -> Environment.DIRECTORY_MOVIES + "/Muse Deck"
            else -> Environment.DIRECTORY_DOWNLOADS
        }
        fun exists(name: String): Boolean {
            contentResolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf(name, "%${relativePath.substringBefore('/')}%"),
                null
            )?.use { return it.moveToFirst() }
            return false
        }
        val uniqueName = uniqueDownloadName(finalName) { exists(it) }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, uniqueName)
            put(MediaStore.MediaColumns.MIME_TYPE, finalMime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(collection, values)
            ?: throw IllegalStateException("MediaStore insert")
        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                writeDownloadBody(out, headBytes, input, onProgress)
            } ?: throw IllegalStateException("openOutputStream null")
            val done = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            contentResolver.update(uri, done, null, null)
        } catch (e: Exception) {
            try {
                contentResolver.delete(uri, null, null)
            } catch (ignored: Exception) {
                // Partial cleanup is best-effort.
            }
            throw e
        }
        val actualName = downloadDisplayName(uri) ?: uniqueName
        val location = when {
            isImage -> s("Galeri (Pictures/Muse Deck)",
                "the Gallery (Pictures/Muse Deck)")
            isVideo -> s("Galeri (Movies/Muse Deck)",
                "the Gallery (Movies/Muse Deck)")
            else -> s("folder Downloads", "the Downloads folder")
        }
        return SavedDownload(actualName, location, uri.toString(),
            finalMime)
    }

    private fun saveToCustomFolder(
        treeUri: String,
        finalName: String,
        finalMime: String,
        headBytes: ByteArray,
        input: InputStream,
        onProgress: (Long) -> Unit = {}
    ): SavedDownload {
        val tree = Uri.parse(treeUri)
        val parentDoc = DocumentsContract.buildDocumentUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree)
        )
        fun exists(name: String): Boolean {
            val childrenUri = DocumentsContract
                .buildChildDocumentsUriUsingTree(
                    tree, DocumentsContract.getTreeDocumentId(tree)
                )
            contentResolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(0) == name) return true
                }
            }
            return false
        }
        val uniqueName = uniqueDownloadName(finalName) { exists(it) }
        val target = DocumentsContract.createDocument(
            contentResolver, parentDoc, finalMime, uniqueName
        ) ?: throw IllegalStateException("createDocument null")
        try {
            contentResolver.openOutputStream(target)?.use { out ->
                writeDownloadBody(out, headBytes, input, onProgress)
            } ?: throw IllegalStateException("openOutputStream null")
        } catch (e: Exception) {
            try {
                DocumentsContract.deleteDocument(contentResolver, target)
            } catch (ignored: Exception) {
                // Partial cleanup is best-effort.
            }
            throw e
        }
        val actualName = downloadDisplayName(target) ?: uniqueName
        return SavedDownload(
            actualName,
            s("folder custom pilihanmu", "your custom folder"),
            target.toString(), finalMime
        )
    }

    /** Android 8/9: no MediaStore Downloads; app external folder. */
    private fun saveToLegacyDownloads(
        finalName: String,
        finalMime: String,
        headBytes: ByteArray,
        input: InputStream,
        onProgress: (Long) -> Unit = {}
    ): SavedDownload {
        val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: filesDir
        dir.mkdirs()
        val uniqueName = uniqueDownloadName(finalName) {
            File(dir, it).exists()
        }
        val file = File(dir, uniqueName)
        try {
            FileOutputStream(file).use { out ->
                writeDownloadBody(out, headBytes, input, onProgress)
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        return SavedDownload(
            uniqueName, dir.absolutePath,
            Uri.fromFile(file).toString(), finalMime
        )
    }

    private fun downloadDisplayName(uri: Uri): String? = try {
        contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }

    /**
     * HTTP download inside the app, so traffic follows the app VPN
     * tunnel (fail-closed included) instead of escaping through
     * DownloadManager. Redirects are followed manually (max 5) and
     * the session cookie only goes to the original host or muse.ai,
     * never to a redirect CDN.
     */
    private fun downloadHttpToFolder(
        accountId: String,
        url: String,
        userAgent: String?,
        suggested: String?,
        mime: String?
    ): SavedDownload {
        var currentUrl = url
        var redirects = 0
        while (true) {
            val connection = (java.net.URL(currentUrl).openConnection()
                as java.net.HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 120_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", userAgent ?: "")
                setRequestProperty("Accept", "*/*")
                // Signed Muse file URLs sometimes check the
                // referer; the cookie below stays host-scoped.
                setRequestProperty("Referer", "https://muse.ai/")
                val host = java.net.URL(currentUrl).host
                val originalHost = java.net.URL(url).host
                if (host == originalHost || isAutofillHost(host)) {
                    val cookies = cookieHeader(accountId, currentUrl)
                    if (cookies != null) {
                        setRequestProperty("Cookie", cookies)
                    }
                }
            }
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrEmpty() || redirects >= 5) {
                        throw IllegalStateException("HTTP $code")
                    }
                    currentUrl = java.net.URL(
                        java.net.URL(currentUrl), location
                    ).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code")
                }
                val headerName = contentDispositionFileName(
                    connection.getHeaderField("Content-Disposition")
                )
                val headerMime = connection.contentType ?: mime
                return saveDownloadStream(
                    headerName ?: suggested, headerMime,
                    totalBytes = connection.contentLengthLong
                ) { connection.inputStream }
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun notificationsDialog() {
        fun mark(enabled: Boolean): String = if (enabled) " ✓" else ""
        choiceDialog(
            title = s("Notifikasi", "Notifications"),
            message = s(
                "Notifikasi sistem untuk peristiwa aplikasi. Suara " +
                    "bawaan mati. Notifikasi pembaruan berkala diatur " +
                    "di Akun, lalu Pengaturan, lalu Pembaruan. Semua butuh izin notifikasi " +
                    "Android; menyalakan pilihan di sini akan " +
                    "memintanya bila belum diberikan. Supaya notif " +
                    "latar tidak dibunuh sistem, izinkan notifikasi " +
                    "Deck dan set baterai Deck ke tanpa batasan di " +
                    "Pengaturan HP, Aplikasi, Muse Deck Switcher.",
                "System notifications for app events. Sound is off " +
                    "by default. Periodic update notifications are " +
                    "set in Home, then Settings, then Updates. All of these need Android's " +
                    "notification permission; turning an option on " +
                    "here will ask for it if not yet granted."
            ),
            choices = listOf(
                s(
                    "VPN putus / terhubung kembali",
                    "VPN dropped / reconnected"
                ) + mark(store.notifyVpnEvents),
                s("Download selesai (folder custom)",
                    "Download finished (custom folder)") +
                    mark(store.notifyDownloads),
                s("Suara notifikasi", "Notification sound") +
                    mark(store.notifySound),
                s(
                    "Pesan & approval saat di belakang layar",
                    "Messages & approvals while in background"
                ) + mark(store.notifyMessages),
                s("Kirim notifikasi tes", "Send a test notification")
            ),
            negativeLabel = s("Tutup", "Close")
        ) { which ->
            val turningOn = when (which) {
                0 -> {
                    store.notifyVpnEvents = !store.notifyVpnEvents
                    store.notifyVpnEvents
                }
                1 -> {
                    store.notifyDownloads = !store.notifyDownloads
                    store.notifyDownloads
                }
                2 -> {
                    store.notifySound = !store.notifySound
                    store.notifySound
                }
                3 -> {
                    store.notifyMessages = !store.notifyMessages
                    if (!store.notifyMessages) WatchService.stop(this)
                    store.notifyMessages
                }
                else -> {
                    // Tes izin + channel langsung dari dialog.
                    if (Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(
                            this,
                            android.Manifest.permission.POST_NOTIFICATIONS
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        eventNotificationPermissionLauncher.launch(
                            android.Manifest.permission.POST_NOTIFICATIONS
                        )
                    } else {
                        EventNotifications.notifyTest(this, store)
                        toast(s(
                            "Notifikasi tes dikirim, cek panel notifikasi.",
                            "Test notification sent, check the shade."
                        ))
                    }
                    false
                }
            }
            if (turningOn && Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(
                    this, android.Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                eventNotificationPermissionLauncher.launch(
                    android.Manifest.permission.POST_NOTIFICATIONS
                )
            } else {
                notificationsDialog()
            }
        }
    }

    // ---------------- Pembaruan + diagnostik ----------------

    private fun updatesDialog() {
        val known = store.lastKnownUpdateVersion
        val skipped = store.skippedUpdateVersion
        val choices = mutableListOf(
            s("Periksa sekarang", "Check now"),
            s("Cek otomatis saat aplikasi dibuka", "Check automatically on open") +
                if (store.updateAutoCheck) " ✓" else "",
            s(
                "Notifikasi berkala (±sehari sekali)",
                "Periodic notifications (about once a day)"
            ) + if (store.updateNotifyEnabled) " ✓" else ""
        )
        if (known != null && known != skipped &&
            compareVersions(known, BuildConfig.VERSION_NAME) > 0
        ) {
            choices.add(s("Lewati versi $known", "Skip version $known"))
        }
        if (skipped != null) {
            choices.add(
                s(
                    "Berhenti melewati versi $skipped",
                    "Stop skipping version $skipped"
                )
            )
        }
        choiceDialog(
            title = s("Pembaruan", "Updates"),
            message = s(
                "Versi saat ini: ${BuildConfig.VERSION_NAME}. " +
                    "Cek pembaruan membaca daftar rilis proyek; unduh & " +
                    "pasang hanya berjalan bila kamu menekan tombolnya " +
                    "dan checksum cocok. " +
                    "Rilis ada di repo publik moccalatte/muse-deck, " +
                    "satu pintu dengan desktop — aplikasi tidak " +
                    "menanam token siapa pun.",
                "Current version: ${BuildConfig.VERSION_NAME}. " +
                    "Update checks read the project's release list; " +
                    "download & install only runs when you tap it and " +
                    "the checksum matches. " +
                    "Releases live in the public moccalatte/muse-deck " +
                    "repo, the same door as desktop — the app embeds " +
                    "nobody's token."
            ),
            choices = choices,
            negativeLabel = s("Tutup", "Close")
        ) { which ->
            when (which) {
                0 -> checkForUpdates(manual = true)
                1 -> {
                    store.updateAutoCheck = !store.updateAutoCheck
                    updatesDialog()
                }
                2 -> toggleUpdateNotifications()
                else -> {
                    val label = choices[which]
                    if (label.startsWith(s("Lewati versi", "Skip version"))) {
                        store.skippedUpdateVersion = known
                        toast(
                            s(
                                "Versi $known dilewati. Versi yang lebih " +
                                    "baru tetap diberitahukan.",
                                "Version $known skipped. Newer versions " +
                                    "will still be announced."
                            )
                        )
                    } else {
                        store.skippedUpdateVersion = null
                    }
                    updatesDialog()
                }
            }
        }
    }

    private fun toggleUpdateNotifications() {
        if (store.updateNotifyEnabled) {
            store.updateNotifyEnabled = false
            UpdateWorker.cancel(this)
            toast(
                s(
                    "Notifikasi pembaruan berkala mati.",
                    "Periodic update notifications are off."
                )
            )
            updatesDialog()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(
                android.Manifest.permission.POST_NOTIFICATIONS
            )
            return
        }
        store.updateNotifyEnabled = true
        // Semua akun OFF: jadwal tidak dipasang sampai ada akun ON.
        if (anyAccountOn()) UpdateWorker.schedule(this)
        toast(
            s(
                "Notifikasi pembaruan berkala nyala.",
                "Periodic update notifications are on."
            )
        )
        updatesDialog()
    }

    private fun maybeAutoUpdateCheck() {
        // Semua akun OFF: cek pembaruan otomatis tidak jalan.
        // Cek manual dari dialog Pembaruan tetap bisa (tindakan
        // pengguna sendiri).
        if (!anyAccountOn()) return
        if (!store.updateAutoCheck) return
        if (!updateCheckDue(
                store.lastUpdateCheckMs, System.currentTimeMillis(),
                UPDATE_CHECK_INTERVAL_MS
            )
        ) {
            return
        }
        checkForUpdates(manual = false)
    }

    private fun checkForUpdates(manual: Boolean) {
        val checking = if (manual) {
            AlertDialog.Builder(this)
                .setTitle(s("Pembaruan", "Updates"))
                .setMessage(s("Memeriksa…", "Checking…"))
                .setNegativeButton(s("Tutup", "Close"), null)
                .show()
        } else {
            null
        }
        io.execute {
            try {
                val latest = fetchLatestAndroidRelease(BuildConfig.VERSION_NAME)
                store.lastUpdateCheckMs = System.currentTimeMillis()
                if (latest != null) {
                    store.lastKnownUpdateVersion = latest.version
                }
                runOnUiThread {
                    checking?.dismiss()
                    when {
                        shouldNotifyUpdate(
                            BuildConfig.VERSION_NAME, latest,
                            store.skippedUpdateVersion
                        ) && latest != null -> updateFoundDialog(latest)
                        manual -> errorDialog(
                            s("Pembaruan", "Updates"),
                            if (latest == null) {
                                s(
                                    "Belum ada rilis Android di daftar rilis.",
                                    "No Android release in the release list yet."
                                )
                            } else if (
                                compareVersions(
                                    latest.version, BuildConfig.VERSION_NAME
                                ) > 0
                            ) {
                                s(
                                    "Versi ${latest.version} tersedia, tapi " +
                                        "kamu melewati versi ini. Berhenti " +
                                        "melewati di Akun, lalu Pengaturan, lalu Pembaruan, " +
                                        "untuk diberitahu lagi.",
                                    "Version ${latest.version} is " +
                                        "available, but you skipped this " +
                                        "version. Stop skipping it in " +
                                        "Home, then Settings, then Updates, to be " +
                                        "notified again."
                                )
                            } else {
                                s(
                                    "Sudah versi terbaru yang terdaftar " +
                                        "(${latest.version}).",
                                    "Already on the latest listed version " +
                                        "(${latest.version})."
                                )
                            }
                        )
                        else -> Unit
                    }
                }
            } catch (e: UpdateFetchException) {
                AppLog.log("update_check_failed ${e.kind.name.lowercase()}")
                if (e.kind != UpdateFetchError.NETWORK) {
                    // Jangan cek otomatis berulang-ulang saat daftar
                    // rilis tidak terjangkau; cek manual selalu bisa.
                    store.lastUpdateCheckMs = System.currentTimeMillis()
                }
                runOnUiThread {
                    checking?.dismiss()
                    if (manual) {
                        errorDialog(
                            s("Pembaruan", "Updates"),
                            when (e.kind) {
                                UpdateFetchError.NOT_ACCESSIBLE -> s(
                                    "Daftar rilis tidak bisa diakses " +
                                        "saat ini. Ini bukan berarti " +
                                        "sudah versi terbaru.",
                                    "The release list is not accessible " +
                                        "right now. This does not mean " +
                                        "you are on the latest version."
                                )
                                UpdateFetchError.NETWORK -> s(
                                    "Cek pembaruan gagal karena jaringan. " +
                                        "Coba lagi nanti.",
                                    "The update check failed because of " +
                                        "the network. Try again later."
                                )
                                UpdateFetchError.BAD_RESPONSE -> s(
                                    "Jawaban daftar rilis tidak terbaca.",
                                    "The release list response could " +
                                        "not be read."
                                )
                            }
                        )
                    }
                }
            }
        }
    }

    private fun updateFoundDialog(latest: ReleaseInfo) {
        choiceDialog(
            title = s(
                "Muse Deck ${latest.version} tersedia",
                "Muse Deck ${latest.version} is available"
            ),
            message = s(
                "Versi saat ini ${BuildConfig.VERSION_NAME}. Unduh & pasang " +
                    "mencocokkan checksum resmi lalu Android meminta " +
                    "konfirmasi pasang. Atau buka halaman rilis, atau " +
                    "lewati versi ini.",
                "Current version ${BuildConfig.VERSION_NAME}. Download & " +
                    "install verifies the official checksum, then Android " +
                    "asks you to confirm the install. Or open the release " +
                    "page, or skip this version."
            ),
            choices = listOf(
                s("Unduh & pasang", "Download & install"),
                s("Buka halaman rilis", "Open release page"),
                s("Lewati versi ini", "Skip this version")
            ),
            negativeLabel = s("Nanti", "Later")
        ) { which ->
            when (which) {
                0 -> downloadInstallUpdate(latest)
                1 -> {
                    if (latest.url.isNotEmpty()) {
                        openExternal(latest.url.toUri())
                    }
                }
                2 -> {
                    store.skippedUpdateVersion = latest.version
                    toast(
                        s(
                            "Versi ${latest.version} dilewati.",
                            "Version ${latest.version} skipped."
                        )
                    )
                }
            }
        }
    }


    /**
     * Unduh APK rilis, cocokkan SHA-256 dengan SHA256SUMS.txt resmi,
     * lalu serahkan ke pemasang sistem (konfirmasi Android). Checksum
     * tidak cocok = file dibuang, tidak ada yang dipasang.
     */
    private fun downloadInstallUpdate(latest: ReleaseInfo) {
        if (latest.apkUrl.isEmpty() || latest.sumsUrl.isEmpty()) {
            errorDialog(
                s("Pembaruan", "Updates"),
                s(
                    "Rilis ini tidak punya paket Android yang bisa " +
                        "diverifikasi. Buka halaman rilis untuk unduh manual.",
                    "This release has no verifiable Android package. " +
                        "Open the release page to download manually."
                )
            )
            return
        }
        if (!packageManager.canRequestPackageInstalls()) {
            toast(
                s(
                    "Izinkan Muse Deck memasang aplikasi, lalu coba lagi.",
                    "Allow Muse Deck to install apps, then try again."
                )
            )
            try {
                startActivity(
                    Intent(
                        android.provider.Settings
                            .ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: Exception) {
                // Pengaturan tidak tersedia; toast di atas sudah jelas.
            }
            return
        }
        val progress = AlertDialog.Builder(this)
            .setTitle(s("Pembaruan", "Updates"))
            .setMessage(
                s(
                    "Mengunduh dan memverifikasi…",
                    "Downloading and verifying…"
                )
            )
            .setCancelable(false)
            .show()
        io.execute {
            try {
                fun fetch(url: String): ByteArray {
                    val connection =
                        (java.net.URL(url).openConnection()
                            as java.net.HttpURLConnection).apply {
                            connectTimeout = 15_000
                            readTimeout = 120_000
                            setRequestProperty(
                                "User-Agent",
                                "MuseDeck/${BuildConfig.VERSION_NAME} (Android)"
                            )
                        }
                    return connection.inputStream.use { it.readBytes() }
                }
                val sums = String(fetch(latest.sumsUrl), Charsets.UTF_8)
                val expected = expectedChecksum(sums, latest.apkName)
                    ?: throw IllegalStateException("checksum-missing")
                val bytes = fetch(latest.apkUrl)
                if (sha256Hex(bytes) != expected) {
                    throw IllegalStateException("checksum-mismatch")
                }
                val dir = java.io.File(cacheDir, "updates").apply { mkdirs() }
                val file = java.io.File(dir, latest.apkName)
                file.writeBytes(bytes)
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    this, "$packageName.fileprovider", file
                )
                runOnUiThread {
                    progress.dismiss()
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(
                            uri,
                            "application/vnd.android.package-archive"
                        )
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try {
                        startActivity(intent)
                    } catch (e: Exception) {
                        errorDialog(
                            s("Pembaruan", "Updates"),
                            s(
                                "Pemasang sistem tidak bisa dibuka. " +
                                    "Unduh manual dari halaman rilis.",
                                "The system installer could not be " +
                                    "opened. Download manually from " +
                                    "the release page."
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    progress.dismiss()
                    errorDialog(
                        s("Pembaruan", "Updates"),
                        if (e.message?.startsWith("checksum") == true) {
                            s(
                                "Checksum tidak cocok — unduhan dibuang, " +
                                    "tidak ada yang dipasang.",
                                "Checksum mismatch — download discarded, " +
                                    "nothing installed."
                            )
                        } else {
                            s(
                                "Unduh pembaruan gagal. Coba lagi nanti " +
                                    "atau unduh manual dari halaman rilis.",
                                "Update download failed. Try again later " +
                                    "or download manually from the " +
                                    "release page."
                            )
                        }
                    )
                }
            }
        }
    }

    private fun diagnosticsReport(): String {
        val eff = currentEffectiveIsolation()
        val selected = profiles.firstOrNull { it.id == store.selectedProfileId }
        val webViewVersion = try {
            WebViewCompat.getCurrentWebViewPackage(this)?.versionName
        } catch (e: Exception) {
            null
        }
        return buildDiagnosticsReport(
            DiagnosticsInfo(
                appVersion = BuildConfig.VERSION_NAME,
                versionCode = BuildConfig.VERSION_CODE,
                androidRelease = Build.VERSION.RELEASE ?: "?",
                sdkInt = Build.VERSION.SDK_INT,
                device = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                webViewVersion = webViewVersion ?: "?",
                multiProfileSupported = multiProfileSupported,
                accountCount = accounts.size,
                profileCount = profiles.size,
                selectedProfile = selected?.let { "${it.name} (${it.endpoint})" },
                vpnStatus = vpnState.status.name,
                uiLanguage = uiLang.name,
                isolationSummary = "tz=${store.isolation.tzMode.name.lowercase()}" +
                    "→${eff.timeZone ?: "system"}" +
                    " lang=${store.isolation.langMode.name.lowercase()}" +
                    "→${eff.language ?: "system"}",
                updateAutoCheck = store.updateAutoCheck,
                updateNotify = store.updateNotifyEnabled,
                skippedUpdateVersion = store.skippedUpdateVersion,
                previousCrash = AppLog.hasUnseenCrash(),
                customDownloadFolder = store.downloadTreeUri != null,
                notifyVpnEvents = store.notifyVpnEvents,
                notifyDownloads = store.notifyDownloads,
                notifySound = store.notifySound,
                logTail = AppLog.readTail()
            ),
            uiLang
        )
    }

    private fun diagnosticsDialog() {
        AlertDialog.Builder(this)
            .setTitle(s("Diagnostik", "Diagnostics"))
            .setMessage(diagnosticsReport())
            .setPositiveButton(s("Bagikan", "Share")) { _, _ ->
                shareDiagnostics()
            }
            .setNeutralButton(s("Simpan file", "Save file")) { _, _ ->
                saveDiagnosticsLauncher.launch(
                    "musedeck-diagnostics-${BuildConfig.VERSION_NAME}.txt"
                )
            }
            .setNegativeButton(s("Tutup", "Close"), null)
            .show()
    }

    private fun shareDiagnostics() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(
                Intent.EXTRA_SUBJECT,
                s(
                    "Laporan diagnostik Muse Deck",
                    "Muse Deck diagnostics report"
                )
            )
            putExtra(Intent.EXTRA_TEXT, diagnosticsReport())
        }
        try {
            startActivity(
                Intent.createChooser(
                    intent,
                    s("Bagikan laporan diagnostik", "Share diagnostics report")
                )
            )
        } catch (e: Exception) {
            toast(
                s(
                    "Tidak ada aplikasi untuk membagikan laporan.",
                    "No app available to share the report."
                )
            )
        }
    }

    /** Crash proses sebelumnya: tawarkan laporan, lalu tandai dilihat. */
    private fun previousCrashDialog() {
        if (!AppLog.hasUnseenCrash() || isFinishing) return
        choiceDialog(
            title = s(
                "Aplikasi sebelumnya berhenti tidak normal",
                "The app previously stopped unexpectedly"
            ),
            message = s(
                "Muse Deck mencatat log error startup/crash di perangkat " +
                    "ini. Kamu bisa membagikan laporan diagnostik " +
                    "(tanpa nama akun, email, kunci, atau password) " +
                    "untuk membantu perbaikan.",
                "Muse Deck kept a startup/crash error log on this " +
                    "device. You can share a diagnostics report " +
                    "(no account names, emails, keys, or passwords) " +
                    "to help get it fixed."
            ),
            choices = listOf(
                s("Bagikan laporan diagnostik", "Share diagnostics report"),
                s("Lihat diagnostik", "View diagnostics")
            ),
            negativeLabel = s("Abaikan", "Dismiss"),
            onCancel = { AppLog.consumeCrash() }
        ) { which ->
            when (which) {
                0 -> shareDiagnostics()
                else -> diagnosticsDialog()
            }
            AppLog.consumeCrash()
        }
    }

    // ---------------- Render status ----------------

    private fun renderState() {
        refreshIsolation()
        val state = vpnState
        statusText.text = when (state.status) {
            VpnStatus.DIRECT -> s("VPN mati", "VPN off")
            VpnStatus.CONNECTING -> s("Menyambung VPN…", "Connecting VPN…")
            VpnStatus.CONNECTED -> s("VPN terhubung", "VPN connected")
            VpnStatus.FAILED -> s("VPN gagal — trafik diblokir", "VPN failed — traffic blocked") +
                if (vpnReconnectRunnable != null)
                    s("\nAuto-reconnect $vpnReconnectAttempt/$VPN_RECONNECT_MAX terjadwal…",
                        "\nAuto-reconnect $vpnReconnectAttempt/$VPN_RECONNECT_MAX scheduled…")
                else ""
        }
        if (::topVpnText.isInitialized) {
            topVpnText.text = when (state.status) {
                VpnStatus.DIRECT -> s("● VPN mati", "● VPN off")
                VpnStatus.CONNECTING -> s("● VPN menyambung…", "● VPN connecting…")
                VpnStatus.CONNECTED -> s("● VPN terhubung", "● VPN connected")
                VpnStatus.FAILED -> s("● VPN gagal", "● VPN failed")
            }
            topVpnText.setTextColor(
                when (state.status) {
                    VpnStatus.DIRECT -> inkSecondary
                    VpnStatus.CONNECTING -> warning
                    VpnStatus.CONNECTED -> success
                    VpnStatus.FAILED -> danger
                }
            )
        }
        updateManageProfilesLabel()
        statusText.setTextColor(
            when (state.status) {
                VpnStatus.DIRECT -> ink
                VpnStatus.CONNECTING -> warning
                VpnStatus.CONNECTED -> success
                VpnStatus.FAILED -> danger
            }
        )
        ipText.text = when {
            // Singkat saja supaya tidak menimpa switch VPN di bar
            // sempit: status di atasnya sudah bilang mati/terhubung.
            state.ipNow != null && state.status == VpnStatus.CONNECTED ->
                "IP: ${state.ipNow}" +
                    (state.profileName?.let { "\n$it" } ?: "")
            state.ipNow != null -> "IP: ${state.ipNow}"
            state.status == VpnStatus.CONNECTING -> s("IP: memeriksa…", "IP: checking…")
            else -> "IP: —"
        }
        if (vpnSwitch.isChecked != state.vpnDesired) {
            vpnSwitch.isChecked = state.vpnDesired
        }
        retryButton.visibility =
            if (state.status == VpnStatus.FAILED) View.VISIBLE else View.GONE

        if (state.blocked) {
            blockedTitle.text = if (state.status == VpnStatus.CONNECTING) {
                s("Menyambung VPN…", "Connecting VPN…")
            } else {
                s("VPN gagal", "VPN failed")
            }
            // Pesan CONNECTING bawaan state machine masih Bahasa
            // Indonesia; tampilkan versi bahasa UI. Pesan FAILED sudah
            // dibuat dalam bahasa UI saat dispatch, tapi tetap dilewatkan
            // penerjemah error untuk jaga-jaga.
            blockedMessage.text = if (state.status == VpnStatus.CONNECTING) {
                s(
                    "Menyambung… muatan diblokir sementara supaya IP asli tidak bocor.",
                    "Connecting… loading is blocked for now so your real IP does not leak."
                )
            } else {
                localizeErrorMessage(state.message, uiLang)
            }
            blockedOverlay.visibility = View.VISIBLE
            blockedOverlay.bringToFront()
        } else {
            blockedOverlay.visibility = View.GONE
        }
    }

    private fun errorDialog(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(s("Tutup", "Close"), null)
            .show()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val EXTRA_OPEN_ACCOUNT_ID = "openAccountId"
        // Sentinel filter kategori tetap Off (bukan nama kategori
        // pengguna; nama "Off" dicadangkan, tidak bisa dibuat).
        private const val OFF_FILTER = "\u0000OFF"
        private const val MAX_DOWNLOAD_BYTES = 1024L * 1024 * 1024

        // Document-start, every frame: (1) remember Blob objects
        // behind createObjectURL so a revoked blob URL can still
        // be streamed, (2) record the `download` filename, and
        // (3) stream blob downloads at click time, while the
        // blob is alive — fetching the URL again after the
        // native listener fires is what failed in v1.0.9
        // ("TypeError: Failed to fetch"). Native only saves the
        // temp file once the download listener confirms the URL.
        private const val DOWNLOAD_NAME_CAPTURE_SCRIPT = """
            (function() {
              if (window.__museDeckDownloadCapture) return;
              window.__museDeckDownloadCapture = true;
              var registry = new Map();
              var registryBytes = 0;
              function evictRegistry() {
                while (registry.size > 1 &&
                    (registry.size > 12 ||
                     registryBytes > 512 * 1024 * 1024)) {
                  var key = registry.keys().next().value;
                  if (key === undefined) break;
                  registryBytes -= registry.get(key).size;
                  registry.delete(key);
                }
              }
              var origCreate = URL.createObjectURL.bind(URL);
              URL.createObjectURL = function(obj) {
                var url = origCreate(obj);
                try {
                  if (obj && typeof obj.size === 'number' &&
                      typeof obj.slice === 'function') {
                    if (registry.has(url)) {
                      registryBytes -= registry.get(url).size;
                    }
                    registry.set(url, obj);
                    registryBytes += obj.size;
                    evictRegistry();
                  }
                } catch (err) {}
                return url;
              };
              var origRevoke = URL.revokeObjectURL.bind(URL);
              URL.revokeObjectURL = function(url) {
                try { origRevoke(url); } catch (err) {}
                // Keep our copy a while: pages revoke right
                // after the click, before native can fetch.
                setTimeout(function() {
                  var held = registry.get(url);
                  if (held) {
                    registryBytes -= held.size;
                    registry.delete(url);
                  }
                }, 5 * 60 * 1000);
              };
              function streamBlob(blob, id) {
                var CH = 256 * 1024, seq = 0, off = 0;
                function step() {
                  if (off >= blob.size) {
                    MuseDeckDownload.done(id, seq);
                    return;
                  }
                  var slice = blob.slice(
                    off, Math.min(off + CH, blob.size));
                  off += slice.size;
                  slice.arrayBuffer().then(function(buf) {
                    var bytes = new Uint8Array(buf), bin = '';
                    for (var i = 0; i < bytes.length; i += 8192) {
                      bin += String.fromCharCode.apply(null,
                        bytes.subarray(i, i + 8192));
                    }
                    MuseDeckDownload.chunk(id, seq++, btoa(bin));
                    step();
                  }).catch(function(e) {
                    MuseDeckDownload.fail(id, String(e));
                  });
                }
                if (blob.size === 0) {
                  MuseDeckDownload.done(id, 0);
                } else {
                  step();
                }
              }
              function fetchBlob(url) {
                return fetch(url).then(function(r) {
                  if (!r.ok) throw new Error('HTTP ' + r.status);
                  return r.blob();
                }).catch(function(firstError) {
                  return new Promise(function(resolve, reject) {
                    var x = new XMLHttpRequest();
                    x.open('GET', url, true);
                    x.responseType = 'blob';
                    x.onload = function() {
                      if (x.response) resolve(x.response);
                      else reject(firstError);
                    };
                    x.onerror = function() { reject(firstError); };
                    x.send();
                  });
                });
              }
              window.__museDeckStreamBlob = function(url, id) {
                var held = registry.get(url);
                if (held) {
                  streamBlob(held, id);
                  return;
                }
                fetchBlob(url).then(function(blob) {
                  streamBlob(blob, id);
                }).catch(function(e) {
                  MuseDeckDownload.fail(id, String(e));
                });
              };
              var lastClickUrl = '', lastClickAt = 0;
              document.addEventListener('click', function(e) {
                var a = e.target && e.target.closest
                  ? e.target.closest('a[download]') : null;
                if (!a || !a.href) return;
                if (a.download) {
                  try {
                    MuseDeckDownload.name(a.href, a.download);
                  } catch (err) {}
                }
                if (a.href.indexOf('blob:') !== 0) return;
                var now = Date.now();
                if (lastClickUrl === a.href &&
                    now - lastClickAt < 2000) return;
                lastClickUrl = a.href;
                lastClickAt = now;
                var held = registry.get(a.href);
                var id = '';
                try {
                  id = MuseDeckDownload.beginBlob(
                    a.href, a.download || '',
                    held ? (held.type || '') : '');
                } catch (err) {}
                if (id) window.__museDeckStreamBlob(a.href, id);
              }, true);
            })();
        """

        private const val HOME_URL = "https://muse.ai"
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val MONITOR_INTERVAL_MS = 20_000L
        private const val VPN_RECONNECT_MAX = 5
        private const val UPDATE_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

        // Domain yang boleh navigasi di dalam WebView akun: Muse + login.
        // Sisanya dibuka di browser sistem.
        private val IN_APP_HOST_SUFFIXES = listOf(
            "muse.ai",
            "accounts.google.com",
            "www.google.com",
            "www.facebook.com",
            "m.facebook.com",
            "appleid.apple.com",
            "login.microsoftonline.com",
            "www.meta.com",
            "accountscenter.meta.com"
        )
    }
}
