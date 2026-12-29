package com.maglev.browser

import com.maglev.engine.lists.ListsUpdater
import com.maglev.engine.browser.filters.FilterStore
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.view.View
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.widget.FrameLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import com.maglev.engine.browser.FoundItem
import com.maglev.hls.HlsDownloadManager
import com.maglev.hls.HlsDownloadService
import com.maglev.hls.Probe
import com.maglev.hls.Variant
import com.maglev.hls.isActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.content.Intent
import android.net.Uri
import android.webkit.ValueCallback
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.maglev.engine.browser.MaglevBrowserView
import expo.modules.kotlin.AppContext
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var browser: MaglevBrowserView
    private lateinit var address: EditText
    private lateinit var menu: AssistantMenu
    private val probed = HashSet<String>()
    private val masterUrls = HashSet<String>()
    private val probeFails = HashMap<String, Int>()
    private lateinit var star: TextView
    private val prefs by lazy { getSharedPreferences("shell", MODE_PRIVATE) }
    private var canBack = false
    private var curUrl = ""
    private var curTitle = ""
    private val home get() = prefs.getString("home", null) ?: "https://z4.idlixku.com/"
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val fileRequest = 4711
    private var keepCallback = false
    private var lastMultiple = false
    private var chooserDialog: AlertDialog? = null
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var hls: HlsDownloadManager
    private lateinit var inspector: Inspector
    private var downloadsSheet: DownloadsSheet? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private var splash: LoadingSplash? = null
    private var waiting: kotlinx.coroutines.Job? = null
    private var wanted = ""   // judul film yang sedang ditunggu

    /** Tombol Play di halaman diketuk: tampilkan loading, tunggu link master, lalu putar. */
    private fun awaitLink(title: String, logo: String, back: String, url: String, thumb: String) {
        if (splash != null || !prefs.getBoolean("autoplay", false)) return
        val tappedAt = System.currentTimeMillis()
        wanted = guessSubtitle("", url.ifBlank { curUrl }).title
        Art.load(title.ifBlank { wanted.split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } } }, logo, back, thumb)
        Art.begin(this)
        val s = LoadingSplash(this)
        splash = s
        addContentView(s, FrameLayout.LayoutParams(-1, -1))
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        fullscreen(true)
        browser.setMuted(true)   // suara player web tidak boleh terdengar di balik loading
        waiting = uiScope.launch {
            while (true) {
                kotlinx.coroutines.delay(500)
                refreshFound()
                val age = System.currentTimeMillis() - tappedAt
                fun sameFilm(it: FoundItem) =
                    guessSubtitle(it.pageTitle.ifBlank { curTitle }, it.pageUrl.ifBlank { curUrl }).title.equals(wanted, true)
                val masters = browser.foundItems().filter { it.url in masterUrls }
                val fresh = browser.foundSince(tappedAt).filter { it.url in masterUrls }
                // urutan: link baru berjudul sama; 8 dtk: link halaman ini yang sudah ada; 12 dtk: link baru apa pun
                val item = fresh.lastOrNull(::sameFilm)
                    ?: (if (age > 8_000) masters.lastOrNull(::sameFilm) else null)
                    ?: (if (age > 12_000) fresh.lastOrNull() else null)
                if (item != null) { play(item); break }
                if (age > 45_000) {
                    closeSplash()
                    Toast.makeText(this@MainActivity, "Link video tidak terdeteksi, coba ketuk Play lagi", Toast.LENGTH_LONG).show()
                    break
                }
            }
        }
    }

    // suara web dibuka lagi begitu halaman disentuh
    override fun onUserInteraction() {
        super.onUserInteraction()
        if (splash == null) browser.setMuted(false)
    }

    private var torrentAt = 0L

    /** Link magnet yang dikirim aplikasi lain (browser, pengelola file, chat). */
    private fun openMagnet(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW || intent.data?.scheme != "magnet") return
        val t = TorrentLink.parse(intent.dataString ?: return)
        if (t != null) playTorrent(t)
        else Toast.makeText(this, "Link magnet tidak bisa dibaca", Toast.LENGTH_LONG).show()
    }

    /** Kirim magnet yang baru disalin ke aplikasi Maglev; kalau tidak ketemu, tampilkan pilihan aplikasi. */
    private fun shareToMaglev() {
        val clip = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val magnet = clip.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (!magnet.startsWith("magnet:")) {
            Toast.makeText(this, "Magnet tidak terbaca, coba lagi", Toast.LENGTH_LONG).show()
            return
        }
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(magnet))
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, magnet)
        for (i in listOf(view, send)) {
            val app = packageManager.queryIntentActivities(i, 0).firstOrNull {
                it.activityInfo.packageName != packageName &&
                    it.loadLabel(packageManager).toString().contains("maglev", ignoreCase = true)
            } ?: continue
            startActivity(Intent(i).setClassName(app.activityInfo.packageName, app.activityInfo.name))
            return
        }
        startActivity(Intent.createChooser(send, "Share magnet"))
    }

    private lateinit var root: FrameLayout
    private var webtorTry = 0

    /** WebView khusus Webtor di belakang halaman utama, jadi Stremio tidak pernah ditinggalkan. */
    private var web: MaglevBrowserView? = null
    private var webShown = false

    private fun webtorView(): MaglevBrowserView = web ?: MaglevBrowserView(this, AppContext(this)).also { v ->
        web = v
        v.orientation = LinearLayout.VERTICAL
        v.setTabId("webtor")
        v.setAdBlock(prefs.getBoolean("ads", true))
        v.setPopupPolicy("block")
        v.setBlockThirdPartyCookies(true)
        v.setHttpsFirst(true)
        root.addView(v, 0, FrameLayout.LayoutParams(-1, -1))
        v.setActive(true)
        v.applyProps()
        v.post { v.setNetLog(true) }
    }

    private fun showWebtor(show: Boolean) {
        val v = web ?: return
        if (show == webShown) return
        webShown = show
        if (show) v.bringToFront() else { root.removeView(v); root.addView(v, 0) }
        v.setMuted(!show)
    }

    private fun pauseWebtor() {
        web?.eval("document.querySelectorAll('video').forEach(function(v){v.pause()})") {}
    }

    private val onWebtor get() = Uri.parse(curUrl).host.orEmpty().let { it == "webtor.io" || it.endsWith(".webtor.io") }

    /** Magnet terdeteksi: buka webtor.io, isi kolomnya, lalu kirim (sama dengan menekan Enter). */
    private fun playTorrent(t: TorrentLink) {
        val now = System.currentTimeMillis()
        if (now - torrentAt < 1500) return
        torrentAt = now
        closeSplash()
        showWebtor(false)
        WebtorSync.stop()
        browser.setMuted(true)
        webtorView().setMuted(true)
        val mine = ++webtorTry
        coverWebtor(t, mine)
        if (t.fromStremio) browser.goBack()   // halaman Stremio kembali ke daftar stream
        window.decorView.postDelayed({
            if (mine != webtorTry) return@postDelayed
            webtorView().loadTyped("https://webtor.io/")
            sendToWebtor(t, mine, 60)
        }, if (t.fromStremio) 500L else 0L)
    }

    /** Coba tiap 0,5 detik sampai form webtor siap (halaman dan skripnya selesai dimuat). */
    private fun sendToWebtor(t: TorrentLink, mine: Int, left: Int) {
        val magnet = t.magnet
        if (mine != webtorTry || isDestroyed) return
        if (left == 0) {
            reveal()
            (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                .setPrimaryClip(android.content.ClipData.newPlainText("magnet", magnet))
            Toast.makeText(this, "Webtor belum siap. Magnet sudah disalin, tempel manual.", Toast.LENGTH_LONG).show()
            return
        }
        val js = """(function(m){
            if (location.hostname !== 'webtor.io' || location.pathname !== '/' || document.readyState !== 'complete') return 'tunggu';
            var i = document.querySelector('input[type=text][name=resource]');
            if (!i || !i.form) return 'tunggu';
            if (!window.__yrAt) { window.__yrAt = Date.now(); return 'tunggu'; }
            if (Date.now() - window.__yrAt < 400) return 'tunggu';
            i.value = m;
            i.dispatchEvent(new Event('input', {bubbles: true}));
            i.form.requestSubmit();
            return 'ok';
        })(${org.json.JSONObject.quote(magnet)})"""
        web?.eval(js) { r ->
            if (r?.trim('"') != "ok") window.decorView.postDelayed({ sendToWebtor(t, mine, left - 1) }, 500)
            else pickOnWebtor(t, mine, 240)
        }
    }

    /** Di halaman hasil webtor: pilih file yang sama dengan di Stremio, lalu tekan Stream. */
    private fun pickOnWebtor(t: TorrentLink, mine: Int, left: Int) {
        if (mine != webtorTry || isDestroyed) return
        if (left == 0) {
            reveal()
            Toast.makeText(this, "File tidak terpilih otomatis, pilih manual.", Toast.LENGTH_LONG).show()
            return
        }
        val hash = t.magnet.substringAfter("btih:").substringBefore('&').lowercase()
        val args = org.json.JSONObject().put("hash", hash).put("name", t.name.trim())
            .put("season", t.season).put("episode", t.episode)
        web?.eval(WebtorPick.script(args.toString())) { r ->
            if (r?.trim('"') != "ok") window.decorView.postDelayed({ pickOnWebtor(t, mine, left - 1) }, 500)
        }
    }

    /** Tutup Webtor dengan layar loading, tunggu link stream, lalu putar di player Yuhu Red. */
    private fun coverWebtor(t: TorrentLink, mine: Int) {
        val started = System.currentTimeMillis()
        val art = "https://images.metahub.space"
        Art.load(t.name,
            if (t.imdb.isEmpty()) "" else "$art/logo/medium/${t.imdb}/img",
            if (t.imdb.isEmpty()) "" else "$art/background/medium/${t.imdb}/img")
        Art.begin(this, torrent = true)
        val s = LoadingSplash(this)
        splash = s
        addContentView(s, FrameLayout.LayoutParams(-1, -1))
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        fullscreen(true)
        browser.setMuted(true)
        waiting = uiScope.launch {
            var seen = 0L
            while (mine == webtorTry) {
                kotlinx.coroutines.delay(500)
                val w = web ?: break
                refreshFound(w)
                val now = System.currentTimeMillis()
                val fresh = w.foundSince(started).filter { it.stream == "hls" }
                if (fresh.isNotEmpty() && seen == 0L) seen = now
                // utamakan playlist master; kalau 6 detik tidak ada, pakai playlist pertama yang muncul
                val item = fresh.lastOrNull { it.url in masterUrls }
                    ?: if (seen > 0L && now - seen > 6_000) fresh.firstOrNull() else null
                if (item != null) {
                    val meta = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { TorrentLink.meta(t.type, t.imdb) }
                    play(item, t, meta, w)
                    break
                }
                if (splash != null) {
                    if (now - started > 45_000) reveal()
                    else w.eval(CHALLENGE) { r -> if (mine == webtorTry && r?.trim('"') == "cf") reveal() }
                }
                if (now - started > 300_000) break
            }
        }
    }

    /** Buka layar loading tanpa berhenti menunggu link, supaya verifikasi bisa diketuk manual. */
    private fun reveal() {
        val s = splash ?: return
        (s.parent as? android.view.ViewGroup)?.removeView(s)
        splash = null
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        fullscreen()
        showWebtor(true)
    }

    private fun closeSplash() {
        waiting?.cancel()
        val s = splash ?: return
        (s.parent as? android.view.ViewGroup)?.removeView(s)
        splash = null
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        fullscreen()
    }

    /** Sembunyikan status bar dan navigasi, termasuk area kamera. [force] untuk layar loading. */
    @Suppress("DEPRECATION")
    private fun fullscreen(force: Boolean = false) {
        val on = true   // layar penuh selalu aktif
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = when {
                !on -> android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                Build.VERSION.SDK_INT >= 30 -> android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else -> android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            rotationAnimation = android.view.WindowManager.LayoutParams.ROTATION_ANIMATION_CROSSFADE
        }
        if (on) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(!on)
        window.decorView.systemUiVisibility = if (on) View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE else 0
    }

    // bar sistem muncul lagi setelah dialog atau keyboard, jadi disembunyikan ulang
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) fullscreen(splash != null)
    }

    override fun onResume() {
        super.onResume(); browser.setActive(true); browser.holdMedia()
        if (WebtorSync.active) { WebtorSync.stop(); pauseWebtor() }   // selesai menonton
    }

    override fun onStop() {
        if (splash != null && waiting?.isActive != true) closeSplash()
        super.onStop()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        com.maglev.engine.browser.UserBlock.init(this)
        ListsUpdater.dailyCheck(this)
        browser = MaglevBrowserView(this, AppContext(this))
        window.decorView.post { browser.setNetLog(true) }
        browser.orientation = LinearLayout.VERTICAL
        fullscreen()
        browser.onMagnetLink = { u -> if (!onWebtor) TorrentLink.parse(u)?.let { playTorrent(it) } }
        browser.onPlayTap = { t, l, b, tap, u, th ->
            val torrent = if (tap) TorrentLink.parse(u) else null
            if (u == "yr-share:") window.decorView.postDelayed({ shareToMaglev() }, 400)
            else if (onWebtor) Unit   // di webtor, player web dibiarkan jalan sendiri
            else if (torrent != null) playTorrent(torrent)
            else if (tap && (u.startsWith("magnet:") || "#/player/" in u)) Unit   // trailer dan link biasa: biarkan web
            else if (tap) awaitLink(t, l, b, u, th)
            else if (prefs.getBoolean("autoplay", false)) {
                Art.prefetch(l, b)
                // loading dari "lanjutkan menonton" belum punya gambar: pakai gambar halaman begitu ada
                if (splash != null && l.isNotBlank() && guessSubtitle("", u).title.equals(wanted, true)) Art.load(t, l, b, keep = true)
            }
        }
        browser.onEvent = { name, data -> runOnUiThread { event(name, data as? Map<*, *>) } }

        address = EditText(this).apply {
            hint = "Cari atau ketik alamat"
            setSingleLine()
            setSelectAllOnFocus(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setPadding(dp(14), 0, dp(14), 0)
            background = GradientDrawable().apply { setColor(0xFF2B2B2B.toInt()); cornerRadius = dp(20).toFloat() }
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ -> browser.loadTyped(toUrl(text.toString())); menu.close(); true }
        }
        fun icon(label: String, click: () -> Unit, long: (() -> Unit)? = null) = TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setOnClickListener { click() }
            if (long != null) setOnLongClickListener { long(); true }
        }
        star = icon("☆", { bookmarkMenu() })

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            addView(browser, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        menu = AssistantMenu(this, prefs, address,
            { browser.loadTyped(home) }, { bookmarkMenu() }, { showFound() }, { openDownloads() }, { settings() }, { play() })
        root = FrameLayout(this)
        column.setBackgroundColor(Color.BLACK)
        setContentView(root.apply {
            addView(column, FrameLayout.LayoutParams(-1, -1))
            addView(menu, FrameLayout.LayoutParams(-1, -1))
            // layar penuh: keyboard tetap tidak menutupi isi
            androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
                v.setPadding(0, 0, 0, insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom)
                insets
            }
        })

        inspector = Inspector(this, prefs, browser, column)
        inspector.extra = { t, box -> devTab(t, box) }
        menu.onDrag = { x, y -> inspector.hover(x, y) }
        menu.onDrop = { inspector.drop() }
        menu.onWebDev = { inspector.togglePanel() }
        menu.onOffline = {
            // bila sedang di Stremio web, add-on yang terpasang di sana ikut dibawa
            browser.eval("location.hostname.endsWith('strem.io')?JSON.parse(localStorage.getItem('profile')||'null'):null") { p ->
                val i = Intent(this, OfflineActivity::class.java)
                if (p != null && p != "null" && p.length < 400_000) i.putExtra("profile", p)
                startActivity(i)
            }
        }
        menu.post { menu.setScanner(inspector.enabled); inspector.sync() }
        hls = HlsDownloadManager.get(this)
        val app = applicationContext
        hls.tokens.refresher = { old, page, headers -> PageRefresher.fresh(app, old, page, headers) }
        uiScope.launch {
            hls.items.collect { list ->
                menu.setDownloads(list.count { it.isActive })
            }
        }
        if (intent?.getBooleanExtra(HlsDownloadService.EXTRA_OPEN_DOWNLOADS, false) == true) openDownloads()

        browser.onFileChooser = { cb, multiple ->
            finishChooser(null)
            fileCallback = cb
            keepCallback = false
            lastMultiple = multiple
            val picker = SubtitlePicker(this, prefs, { guessSubtitle() }, { pickLocalFile() }, { uri ->
                keepCallback = true
                finishChooser(arrayOf(uri))
                chooserDialog?.dismiss()
            })
            chooserDialog = picker.build().also { d ->
                d.setOnDismissListener { if (!keepCallback) finishChooser(null) }
                d.show()
            }
        }
        browser.setTabId("main")
        apply()
        browser.setActive(true)
        browser.setUrlSource("link")
        browser.setUrl(intent?.dataString?.takeUnless { it.startsWith("magnet:") } ?: home)
        browser.applyProps()
        // hanya saat dibuka baru, bukan saat activity dibuat ulang atau dari daftar aplikasi terbaru
        if (state == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0)
            window.decorView.post { openMagnet(intent) }
    }

    private fun apply() {
        browser.setAdBlock(prefs.getBoolean("ads", true))
        browser.setPopupPolicy("block")
        browser.setBlockThirdPartyCookies(true)
        browser.setHttpsFirst(true)
    }

    private fun event(name: String, data: Map<*, *>?) {
        if (name == "onFound") { refreshFound(); return }
        val url = data?.get("url") as? String ?: return
        if (name == "onPage") {
            canBack = data["canGoBack"] == true
            curUrl = url
            curTitle = (data["title"] as? String)?.takeIf { it.isNotBlank() } ?: url
            if (!address.hasFocus()) address.setText(url)
            refreshStar()
            refreshFound()
        }
        if (name == "onBlockedPage") AlertDialog.Builder(this).setTitle("Halaman diblokir").setMessage(url)
            .setPositiveButton("Tetap buka") { _, _ -> browser.openAnyway(url) }
            .setNegativeButton("Tutup", null).show()
    }

    // ---- File terdeteksi + unduhan HLS ----
    private fun refreshFound(view: MaglevBrowserView = browser) {
        val hlsItems = view.foundItems().filter { it.stream == "hls" }.takeLast(12)   // yang terbaru
        menu.setMaster(hlsItems.any { it.url in masterUrls })
        for (item in hlsItems) {
            if (!probed.add(item.url)) continue
            uiScope.launch {
                try {
                    if (hls.probe(item.url, headerCandidates(item)).variants.isNotEmpty()) {
                        masterUrls.add(item.url)
                        menu.setMaster(view.foundItems().any { it.url in masterUrls })
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // gagal dibaca: coba lagi nanti, paling banyak 3 kali
                    val n = (probeFails[item.url] ?: 0) + 1
                    probeFails[item.url] = n
                    if (n < 3) { kotlinx.coroutines.delay(1500); probed.remove(item.url) }
                }
            }
        }
    }

    /** Putar master yang paling baru ditemukan. */
    private fun play(chosen: FoundItem? = null, torrent: TorrentLink? = null, meta: Pair<String, Int?>? = null, source: MaglevBrowserView = browser) {
        val item = chosen ?: source.foundItems().lastOrNull { it.url in masterUrls } ?: return
        val subs = (source.foundItems() + source.hiddenItems())
            .filter { it.ext?.lowercase() in setOf("vtt", "srt") }.map { it.url }
        uiScope.launch {
            try {
                hls.tokens.register(item.url, item.pageUrl.ifBlank { curUrl }, emptyMap())
                val headers = hls.probe(item.url, headerCandidates(item)).headers
                hls.tokens.register(item.url, item.pageUrl.ifBlank { curUrl }, headers)
                val g = guessSubtitle(item.pageTitle.ifBlank { curTitle }, item.pageUrl.ifBlank { curUrl })
                browser.setMuted(true)
                browser.holdMedia()
                if (torrent == null) {
                    browser.setActive(false)   // suara player web dimatikan
                    WebtorSync.stop()
                } else {
                    // Webtor tetap jalan normal (bisu) di belakang dan mengikuti posisi player kita
                    showWebtor(false)
                    source.setMuted(true)
                    WebtorSync.start { js -> source.eval(js) {} }
                }
                // durasi film penuh ada di elemen video Webtor; playlist sesi hanya berisi bagian yang sudah diproses
                var durationMs = 0L
                if (SessionSeek.isSession(item.url)) {
                    val answer = kotlinx.coroutines.CompletableDeferred<String?>()
                    source.eval("(function(){var v=document.querySelector('video[data-duration]');return v?v.getAttribute('data-duration'):''})()") { answer.complete(it) }
                    val text = kotlinx.coroutines.withTimeoutOrNull(2000) { answer.await() }
                    durationMs = text?.trim('"')?.toDoubleOrNull()?.let { (it * 1000).toLong() } ?: 0L
                }
                startActivity(Intent(this@MainActivity, PlayerActivity::class.java)
                    .putExtra("durationMs", durationMs)
                    .putExtra("art", chosen != null)
                    .addFlags(if (chosen != null) Intent.FLAG_ACTIVITY_NO_ANIMATION else 0)
                    .putExtra("url", item.url)
                    .putExtra("webtor", torrent != null)
                    .putExtra("title", meta?.first ?: g.title)
                    .putExtra("season", torrent?.season?.takeIf { it >= 0 } ?: g.season ?: -1)
                    .putExtra("episode", torrent?.episode?.takeIf { it >= 0 } ?: g.episode ?: -1)
                    .putExtra("year", meta?.second ?: g.year ?: -1)
                    .putExtra("headers", HashMap(headers))
                    .putStringArrayListExtra("subs", ArrayList(subs.distinct())))
                if (chosen != null) @Suppress("DEPRECATION") overridePendingTransition(0, 0)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                closeSplash()
                Toast.makeText(this@MainActivity, "Link tidak bisa dibuka, muat ulang halaman", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showFound() {
        val list = browser.foundItems()
        val hidden = browser.hiddenItems()
        if (list.isEmpty() && hidden.isEmpty()) { Toast.makeText(this, "Belum ada file terdeteksi di halaman ini", Toast.LENGTH_SHORT).show(); return }
        val streams = list.filter { it.stream != null }
        Toast.makeText(this, "Membaca playlist…", Toast.LENGTH_SHORT).show()
        uiScope.launch {
            // Jenis, resolusi, dan durasi dibaca dari isi playlist, bukan dari nama berkas.
            val infos = kotlinx.coroutines.coroutineScope {
                streams.filter { it.stream == "hls" }.take(12).map { item ->
                    async {
                        kotlinx.coroutines.withTimeoutOrNull(12000) {
                            try {
                                val h = hls.probe(item.url, headerCandidates(item)).headers
                                item.url to hls.describeStream(item.url, h)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                }.mapNotNull { it.await() }.toMap()
            }
            val masters = infos.filterValues { it.master }.keys
            if (!isFinishing) FoundSheet(this@MainActivity, streams.filter { it.url in masters }.ifEmpty { streams }, emptyList(), masters, infos.mapValues { it.value.text }) { pickFound(it) }.show()
        }
    }

    private fun pickFound(item: FoundItem) {
        when {
            item.stream == "hls" -> startHls(item)
            item.stream == "dash" -> Toast.makeText(this, "Stream DASH (.mpd) belum didukung. Cari yang .m3u8 di daftar.", Toast.LENGTH_LONG).show()
            else -> downloadDirect(item)
        }
    }

    private fun openDownloads() {
        if (downloadsSheet?.isShowing == true) return
        downloadsSheet = DownloadsSheet(
            this, hls, uiScope,
        ) { manualCandidates(it) }.also { it.show() }
    }

    private fun ensureNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 77)
    }

    private fun originOf(u: String): String? {
        val x = Uri.parse(u)
        val scheme = x.scheme ?: return null
        val auth = x.authority ?: return null
        return "$scheme://$auth"
    }

    /** Header yang dicoba berurutan: tiap User-Agent yang dilihat browser, dengan dan tanpa Origin. */
    private fun headerCandidates(item: FoundItem): List<Map<String, String>> {
        val uas = (item.userAgents + listOfNotNull(item.userAgent, browser.pageUserAgent().takeIf { it.isNotBlank() }))
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct().ifEmpty { listOf(DEFAULT_UA) }
        val ref = (item.referer ?: item.pageUrl).takeIf { it.startsWith("http", ignoreCase = true) }
        val origin = ref?.let { originOf(it) }
        val out = ArrayList<Map<String, String>>()
        for (ua in uas) {
            if (ref != null && origin != null) out.add(mapOf("User-Agent" to ua, "Referer" to ref, "Origin" to origin))
            if (ref != null) out.add(mapOf("User-Agent" to ua, "Referer" to ref)) else out.add(mapOf("User-Agent" to ua))
        }
        return out.distinct()
    }

    /** Kandidat header untuk Analyst manual: UA browser dan UA bawaan, dengan Referer/Origin halaman yang sedang dibuka. */
    private fun manualCandidates(url: String): List<Map<String, String>> {
        val uas = listOf(browser.pageUserAgent(), DEFAULT_UA).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val ref = curUrl.takeIf { it.startsWith("http", ignoreCase = true) }
        val origin = ref?.let { originOf(it) }
        val out = ArrayList<Map<String, String>>()
        for (ua in uas) {
            if (ref != null && origin != null) out.add(mapOf("User-Agent" to ua, "Referer" to ref, "Origin" to origin))
            if (ref != null) out.add(mapOf("User-Agent" to ua, "Referer" to ref))
            out.add(mapOf("User-Agent" to ua))
        }
        return out.distinct()
    }

    private fun suggestName(item: FoundItem): String {
        val raw = item.pageTitle.ifBlank { curTitle }.ifBlank { item.name.substringBeforeLast('.') }
        val clean = raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trim('.').take(100)
        return clean.ifBlank { "video" }
    }

    private fun startHls(item: FoundItem) {
        ensureNotifPermission()
        val candidates = headerCandidates(item)
        Toast.makeText(this, "Memeriksa playlist…", Toast.LENGTH_SHORT).show()
        uiScope.launch {
            try {
                val probe = hls.probe(item.url, candidates)
                // Playlist tunggal bisa jadi hanya video: cari master induk atau pasangan audionya.
                val parent = if (probe.variants.isEmpty()) findMaster(item) else null
                if (parent != null) askQuality(parent.first, parent.second)
                else {
                    val audio = if (probe.variants.isNotEmpty()) null else {
                        val others = browser.foundItems().filter { it.stream == "hls" && it.url != item.url }.map { it.url }
                        try {
                            hls.audioSource(item.url, probe.headers, others.take(12)).takeIf { it != item.url }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            Toast.makeText(this@MainActivity, "⚠ Audio belum ditemukan, video bisa tanpa suara. Putar dulu videonya lalu coba lagi.", Toast.LENGTH_LONG).show()
                            null
                        }
                    }
                    askQuality(item, if (audio == null) probe else Probe(probe.headers, listOf(Variant(item.url, 0L, 0, 0, audio))))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isFinishing) return@launch
                val msg = e.message ?: e.javaClass.simpleName
                AlertDialog.Builder(this@MainActivity).setTitle("Playlist tidak bisa dibuka")
                    .setMessage("$msg\n\nCoba putar videonya sebentar lalu pilih lagi, atau tetap coba unduh.")
                    .setPositiveButton("Tetap coba") { _, _ -> askQuality(item, Probe(candidates.first(), emptyList())) }
                    .setNegativeButton("Tutup", null).show()
            }
        }
    }

    /** Cari master di daftar temuan yang memuat [item] sebagai video atau audionya; varian itu ditaruh di urutan pertama. */
    private suspend fun findMaster(item: FoundItem): Pair<FoundItem, Probe>? {
        val target = item.url.substringBefore('?')
        val others = browser.foundItems().filter { it.stream == "hls" && it.url != item.url }.take(12)
        for (other in others) {
            val probe = try {
                hls.probe(other.url, headerCandidates(other))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
            val match = probe.variants.firstOrNull {
                it.url.substringBefore('?') == target || it.audioUrl?.substringBefore('?') == target
            } ?: continue
            return other to probe
        }
        return null
    }

    private fun askQuality(item: FoundItem, probe: Probe) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(4)) }
        col.addView(TextView(this).apply { text = "Nama file (.mp4)"; setTextColor(Color.GRAY) })
        val name = EditText(this).apply {
            setText(suggestName(item)); setSingleLine(); setTextColor(Color.WHITE); setSelectAllOnFocus(true)
        }
        col.addView(name)
        val options = ArrayList<Variant?>()
        val radios = ArrayList<RadioButton>()
        if (probe.variants.isNotEmpty()) {
            col.addView(TextView(this).apply { text = "Kualitas"; setTextColor(Color.GRAY); setPadding(0, dp(12), 0, 0) })
            val group = RadioGroup(this)
            fun add(label: String, v: Variant?) {
                val r = RadioButton(this).apply { id = View.generateViewId(); text = label; setTextColor(Color.WHITE) }
                radios += r; options += v; group.addView(r)
            }
            // urutan sudah dari yang tertinggi, jadi pilihan pertama = tertinggi
            probe.variants.forEachIndexed { i, v ->
                val label = if (v.height > 0) "${v.height}p" else "Kualitas ${i + 1}"
                add(label, v)
                val button = radios.last()
                uiScope.launch {
                    val b = kotlinx.coroutines.withTimeoutOrNull(20_000) { hls.estimateSize(v, probe.headers) } ?: 0L
                    if (b <= 0) return@launch
                    val size = if (b >= 1L shl 30) String.format(java.util.Locale("id"), "%.1f GB", b / 1073741824.0)
                    else "${maxOf(1L, b shr 20)} MB"
                    button.text = "$label · ±$size"
                }
            }
            group.check(radios[0].id)
            col.addView(group)
        }
        AlertDialog.Builder(this).setTitle("Unduh video + audio + subtitle")
            .setView(ScrollView(this).apply { addView(col) })
            .setPositiveButton("Unduh") { _, _ ->
                val v = options.getOrNull(radios.indexOfFirst { it.isChecked }) ?: probe.variants.firstOrNull()
                val raw = name.text.toString().trim().ifEmpty { suggestName(item) }
                val clean = raw.removeSuffix(".mp4").replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").ifBlank { "video" }
                val subs = (browser.foundItems() + browser.hiddenItems())
                    .filter { it.ext?.lowercase() in setOf("vtt", "srt") }.map { it.url }
                hls.tokens.register(item.url, item.pageUrl.ifBlank { curUrl }, probe.headers)
                hls.enqueue(clean, item.url, probe.headers, v?.url, v?.audioUrl, 6, subtitles = subs)
                Toast.makeText(this, "Mulai mengunduh. Lihat progres di tombol ⇩", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Batal", null).show()
    }

    /** File biasa (bukan stream): diserahkan ke pengunduh bawaan Android, tersimpan di folder Download. */
    private fun downloadDirect(item: FoundItem) {
        try {
            val ua = (item.userAgent ?: browser.pageUserAgent()).trim()
            val fileName = URLUtil.guessFileName(item.url, null, item.mime)
            val req = android.app.DownloadManager.Request(Uri.parse(item.url)).apply {
                if (ua.isNotEmpty()) addRequestHeader("User-Agent", ua)
                (item.referer ?: item.pageUrl).takeIf { it.startsWith("http", ignoreCase = true) }?.let { addRequestHeader("Referer", it) }
                CookieManager.getInstance().getCookie(item.url)?.takeIf { it.isNotBlank() }?.let { addRequestHeader("Cookie", it) }
                setTitle(fileName)
                setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            }
            (getSystemService(DOWNLOAD_SERVICE) as android.app.DownloadManager).enqueue(req)
            Toast.makeText(this, "Mengunduh $fileName ke folder Download", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Gagal mulai unduh: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openMagnet(intent)
        if (intent.getBooleanExtra(HlsDownloadService.EXTRA_OPEN_DOWNLOADS, false)) openDownloads()
    }

    // ---- Bookmark ----
    private fun loadBookmarks(): JSONArray = try { JSONArray(prefs.getString("bookmarks", "[]")) } catch (_: Exception) { JSONArray() }
    private fun saveBookmarks(a: JSONArray) = prefs.edit().putString("bookmarks", a.toString()).apply()
    private fun isBookmarked(url: String): Boolean {
        val a = loadBookmarks()
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("url") == url) return true
        return false
    }
    private fun refreshStar() {}

    private fun bookmarkMenu() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        val scroll = ScrollView(this).apply { addView(col) }
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }
        val dialog = AlertDialog.Builder(this).setView(panel).create()
        // daftar bookmark bisa digulir; tiga poster tetap menempel di bawah
        panel.addView(scroll, LinearLayout.LayoutParams(-1, -2, 1f))
        panel.addView(PosterRow(this, prefs, { home }, { toUrl(it) }) { browser.loadTyped(it); dialog.dismiss() }.view(), -1, -2)
        fun rebuild() {
            col.removeAllViews()
            col.addView(TextView(this).apply {
                text = "＋  Simpan halaman ini"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(Color.WHITE)
                setPadding(dp(12), dp(14), dp(12), dp(14))
                setOnClickListener {
                    if (curUrl.isBlank()) return@setOnClickListener
                    if (isBookmarked(curUrl)) Toast.makeText(context, "Sudah tersimpan", Toast.LENGTH_SHORT).show()
                    else {
                        val a = loadBookmarks()
                        a.put(JSONObject().put("title", curTitle).put("url", curUrl))
                        saveBookmarks(a)
                        refreshStar()
                        Toast.makeText(context, "Tersimpan", Toast.LENGTH_SHORT).show()
                        rebuild()
                    }
                }
            })
            val a = loadBookmarks()
            if (a.length() == 0) col.addView(TextView(this).apply {
                text = "Belum ada bookmark"; setTextColor(Color.GRAY); setPadding(dp(12), dp(10), dp(12), dp(10))
            })
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                row.addView(TextView(this).apply {
                    text = o.optString("title").ifBlank { o.optString("url") }
                    setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(Color.WHITE)
                    setPadding(dp(12), dp(12), dp(8), dp(12))
                    setOnClickListener { browser.loadTyped(o.optString("url")); dialog.dismiss() }
                }, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(TextView(this).apply {
                    text = "🗑"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f); gravity = Gravity.CENTER
                    setOnClickListener {
                        val cur = loadBookmarks(); val out = JSONArray()
                        for (j in 0 until cur.length()) if (j != i) out.put(cur.getJSONObject(j))
                        saveBookmarks(out); refreshStar(); rebuild()
                    }
                }, LinearLayout.LayoutParams(dp(48), dp(44)))
                col.addView(row)
            }
        }
        rebuild()
        dialog.show()
    }

    /** Isi nama dan link sendiri; dialog tetap terbuka kalau link tidak valid. */
    private fun addBookmarkManual() {
        val name = EditText(this).apply { hint = "Nama (boleh kosong)"; setSingleLine() }
        val link = EditText(this).apply {
            hint = "Link, contoh: example.com"; setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0)
            addView(name, -1, -2); addView(link, -1, -2)
        }
        val dialog = AlertDialog.Builder(this).setTitle("Tambah bookmark").setView(col)
            .setPositiveButton("Simpan", null).setNegativeButton("Batal", null).create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val t = link.text.toString().trim()
            if ('.' !in t || t.any { it.isWhitespace() }) { link.error = "Link tidak valid"; return@setOnClickListener }
            val u = toUrl(t)
            if (isBookmarked(u)) { link.error = "Sudah tersimpan"; return@setOnClickListener }
            saveBookmarks(loadBookmarks().put(JSONObject().put("title", name.text.toString().trim()).put("url", u)))
            refreshStar()
            Toast.makeText(this, "Tersimpan", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }
    }

    private fun toUrl(input: String): String {
        val t = input.trim()
        return when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            '.' in t && ' ' !in t -> "https://$t"
            else -> "https://www.google.com/search?q=" + Uri.encode(t)
        }
    }

    /** Setelan: menu assistant. */
    private fun settings() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(4), dp(20), dp(4)) }
        fun shape() = GradientDrawable().apply { setColor(0xFF272C34.toInt()); cornerRadius = dp(14).toFloat() }
        fun section(title: String): LinearLayout {
            col.addView(TextView(this).apply {
                text = title; textSize = 12f; setTextColor(0xFF64B5F6.toInt())
                setPadding(dp(4), dp(14), 0, dp(6))
            })
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; background = shape(); setPadding(dp(14), dp(4), dp(14), dp(4))
                col.addView(this, -1, -2)
            }
        }
        fun toggle(box: LinearLayout, label: String, on: Boolean, change: (Boolean) -> Unit) =
            box.addView(android.widget.Switch(this).apply {
                text = label; textSize = 15f; setTextColor(Color.WHITE); isChecked = on
                minHeight = dp(48)
                setOnCheckedChangeListener { _, v -> change(v) }
            }, -1, -2)
        fun action(box: LinearLayout, label: String, click: () -> Unit) =
            box.addView(TextView(this).apply {
                text = "$label  ›"; textSize = 15f; setTextColor(Color.WHITE)
                gravity = Gravity.CENTER_VERTICAL; minHeight = dp(48)
                setOnClickListener { click() }
            }, -1, -2)

        val page = section("Halaman Home (kosong = bawaan)")
        val input = EditText(this).apply { setText(home); setSingleLine(); textSize = 14f; setTextColor(Color.WHITE) }
        page.addView(input, -1, -2)
        action(page, "Pakai halaman ini") { input.setText(curUrl) }

        toggle(section("Pemutar"), "Idlix loading", prefs.getBoolean("autoplay", false)) { prefs.edit().putBoolean("autoplay", it).apply() }

        action(section("Bookmark"), "Tambah bookmark manual") { addBookmarkManual() }

        action(section("Unduhan"), "Folder unduhan") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 4712) }

        toggle(section("Eksperimen"), "Scanner HTML", inspector.enabled) { inspector.enabled = it; menu.setScanner(it) }

        AlertDialog.Builder(this).setTitle("Setelan").setView(ScrollView(this).apply { addView(col) })
            .setPositiveButton("Terapkan") { _, _ ->
                val t = input.text.toString().trim()
                prefs.edit().apply { if (t.isEmpty()) remove("home") else putString("home", toUrl(t)) }.apply()
                apply(); browser.reload()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    @android.annotation.SuppressLint("BatteryLife")
    /** Isi tab Lain di panel dev. */
    private fun devTab(tab: Int, box: LinearLayout) {
        fun toggle(label: String, key: String, def: Boolean, after: () -> Unit) =
            box.addView(android.widget.Switch(this).apply {
                text = label; textSize = 14f; setTextColor(Color.WHITE); isChecked = prefs.getBoolean(key, def)
                minHeight = dp(48); setPadding(dp(8), 0, dp(8), 0)
                setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean(key, v).apply(); after() }
            }, -1, -2)
        fun action(label: String, click: () -> Unit) =
            box.addView(TextView(this).apply {
                text = "$label  ›"; textSize = 14f; setTextColor(Color.WHITE)
                gravity = Gravity.CENTER_VERTICAL; minHeight = dp(48); setPadding(dp(8), 0, dp(8), 0)
                setOnClickListener { click() }
            }, -1, -2)
        if (tab == 3) {
            toggle("Blokir iklan", "ads", true) { apply(); browser.reload() }
            toggle("Update filter otomatis harian di Wi-Fi", "filterAuto", true) {}
            action("Update sekarang") {
                Toast.makeText(this, "Memperbarui filter…", Toast.LENGTH_SHORT).show()
                ListsUpdater.run(this) { ok -> runOnUiThread { Toast.makeText(this, if (ok) "Filter diperbarui" else "Update gagal", Toast.LENGTH_SHORT).show() } }
            }
            action("Izin latar belakang") { allowBackground() }
        }
    }

    private fun allowBackground() {
        runCatching {
            val pm = getSystemService(android.os.PowerManager::class.java)
            if (pm.isIgnoringBatteryOptimizations(packageName)) Toast.makeText(this, "Sudah diizinkan", Toast.LENGTH_SHORT).show()
            else startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }

    private fun finishChooser(uris: Array<Uri>?) {
        val cb = fileCallback ?: return
        fileCallback = null
        cb.onReceiveValue(uris)
    }

    private fun pickLocalFile() {
        keepCallback = true
        val i = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, lastMultiple)
        }
        try {
            startActivityForResult(Intent.createChooser(i, "Pilih file"), fileRequest)
            chooserDialog?.dismiss()
        } catch (_: Exception) {
            keepCallback = false
            finishChooser(null)
            chooserDialog?.dismiss()
        }
    }

    /** Tebak judul, season, episode, tahun dari judul halaman dan alamatnya. */
    private fun guessSubtitle(t: String = curTitle, u0: String = curUrl): SubtitlePicker.Guess {
        val u = Uri.decode(u0)
        fun num(re: String): Int? =
            Regex(re, RegexOption.IGNORE_CASE).let { r -> (r.find(t) ?: r.find(u))?.groupValues?.get(1)?.toIntOrNull() }
        var season = num("season[\\s-]*(\\d+)")
        var episode = num("episode[\\s-]*(\\d+)")
        Regex("\\bS(\\d{1,2})\\s*E(\\d{1,3})\\b", RegexOption.IGNORE_CASE).find(t)?.let {
            season = season ?: it.groupValues[1].toIntOrNull()
            episode = episode ?: it.groupValues[2].toIntOrNull()
        }
        val year = Regex("\\b((?:19|20)\\d{2})\\b").let { r -> (r.find(t) ?: r.find(u))?.groupValues?.get(1)?.toIntOrNull() }
        val slug = Regex("/(?:series|movies?|tv|film|episodes?)/([^/?#]+)", RegexOption.IGNORE_CASE).find(u)?.groupValues?.get(1)
        var title = slug?.replace('-', ' ') ?: t
        title = title.replace(Regex("(?i)^(nonton|watch)\\s+(film|movie|serial|series)?\\s*"), "")
        title = title.split(Regex("(?i)\\s(season|episode|sub\\s|s\\d+e\\d+)|\\||–| - ")).first()
        val noYear = title.replace(Regex("\\s*\\(?\\b(?:19|20)\\d{2}\\b\\)?\\s*$"), "").trim()
        if (noYear.isNotBlank()) title = noYear
        return SubtitlePicker.Guess(title.trim(), season, episode, year)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == 4712) {
            val tree = data?.data
            if (resultCode == RESULT_OK && tree != null) {
                contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                prefs.edit().putString("tree", tree.toString()).apply()
                Toast.makeText(this, "Folder unduhan diganti", Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (requestCode != fileRequest) { super.onActivityResult(requestCode, resultCode, data); return }
        val uris = ArrayList<Uri>()
        if (resultCode == RESULT_OK && data != null) {
            data.data?.let { uris.add(it) }
            data.clipData?.let { c -> for (k in 0 until c.itemCount) uris.add(c.getItemAt(k).uri) }
        }
        keepCallback = false
        finishChooser(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    override fun onDestroy() {
        uiScope.cancel()
        WebtorSync.stop()
        web?.destroyBrowser()
        browser.destroyBrowser()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (splash != null || webShown) { webtorTry++; closeSplash(); showWebtor(false); pauseWebtor() } else if (menu.isOpen) menu.close() else if (!canBack || !browser.goBack()) super.onBackPressed()
    }

    private companion object {
        /** 'cf' kalau Cloudflare menampilkan verifikasi yang perlu diketuk. */
        const val CHALLENGE = """(function(){
            if (/just a moment/i.test(document.title)) return 'cf';
            var e = document.querySelectorAll('[id^="cf-chl-widget"], iframe[src*="challenges.cloudflare.com"]');
            for (var i = 0; i < e.length; i++) {
                var box = e[i].tagName === 'IFRAME' ? e[i] : e[i].parentElement;
                if (box && box.offsetHeight > 40 && box.offsetWidth > 100) return 'cf';
            }
            return '';
        })()"""
        const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    }
}
