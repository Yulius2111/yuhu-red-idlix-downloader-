package com.maglev.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.File

/** Pustaka Offline (salinan tab Offline Stremio v4): UI di assets/offline, putar lewat PlayerActivity. */
class OfflineActivity : Activity() {
    private lateinit var web: WebView
    private var loaded = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        web = WebView(this)
        web.setBackgroundColor(0xFF0C0B11.toInt())
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        web.addJavascriptInterface(Bridge(), "StremioNative")
        web.webViewClient = object : WebViewClient() {
            // Trailer / IMDb dibuka di luar
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, r.url)) }
                return true
            }
            override fun onPageFinished(v: WebView, url: String) {
                loaded = true
                intent.getStringExtra("profile")?.let { js("importProfile($it)") }
            }
        }
        setContentView(web)
        val html = assets.open("offline/index.html").bufferedReader().use { it.readText() }
        web.loadDataWithBaseURL("file:///android_asset/offline/", html, "text/html", "utf-8", null)
    }

    private fun js(code: String) = runOnUiThread { if (!isDestroyed) web.evaluateJavascript(code, null) }
    private fun emit(name: String, detail: JSONObject) = js("window.dispatchEvent(new CustomEvent('$name',{detail:$detail}))")

    override fun onResume() {
        super.onResume()
        if (!loaded) return
        // posisi terakhir dari pemutar
        val p = getSharedPreferences("offline_play", MODE_PRIVATE)
        if (p.contains("pos")) {
            js("window.__stremioNative&&window.__stremioNative.event({type:'closed',time:${p.getLong("pos", 0)},duration:${p.getLong("dur", 0)}})")
            p.edit().clear().apply()
        }
        js("window.__resume&&window.__resume()")
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("!!(window.__back&&window.__back())") { if (it != "true") finish() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != PICK || resultCode != RESULT_OK) return
        val path = OfflineScan.treeUriToPath(uri)
        if (path != null) OfflineScan.addCustomFolder(applicationContext, path)
        emit("offlinefolders", JSONObject().apply { if (path != null) put("added", true) else put("error", "Folder tidak dikenali.") })
    }

    override fun onDestroy() { web.destroy(); super.onDestroy() }

    private inner class Bridge {
        @JavascriptInterface fun offlineAccess() = OfflineScan.hasAccess(this@OfflineActivity)
        @JavascriptInterface fun offlineRequest() = runOnUiThread { OfflineScan.request(this@OfflineActivity) }
        @JavascriptInterface fun offlineFolders() = OfflineScan.foldersJson(applicationContext).toString()
        @JavascriptInterface fun offlineResetFolders() = OfflineScan.resetDefaults(applicationContext)
        @JavascriptInterface fun offlineRemoveFolder(path: String) = OfflineScan.removeCustomFolder(applicationContext, path)
        @JavascriptInterface fun offlineAddFolder() = runOnUiThread {
            try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK) }
            catch (_: Throwable) { emit("offlinefolders", JSONObject().put("error", "Pemilih folder tidak tersedia.")) }
        }
        @JavascriptInterface fun offlineScan() {
            Thread {
                val out = try { JSONObject().put("files", OfflineScan.scan(applicationContext)) }
                catch (e: Throwable) { JSONObject().put("error", e.message ?: "Gagal memindai") }
                emit("offlinescan", out)
            }.start()
        }
        @JavascriptInterface fun play(json: String) {
            val o = JSONObject(json)
            val path = Uri.parse(o.getString("url")).getQueryParameter("p") ?: return
            val title = o.optString("title")
            val ep = Regex(" S(\\d+)E(\\d+)$").find(title)
            val i = Intent(this@OfflineActivity, PlayerActivity::class.java)
                .putExtra("url", Uri.fromFile(File(path)).toString())
                .putExtra("title", if (ep != null) title.substring(0, ep.range.first) else title)
                .putExtra("startMs", o.optLong("startMs"))
                .putExtra("offline", true)
            ep?.let { i.putExtra("season", it.groupValues[1].toInt()).putExtra("episode", it.groupValues[2].toInt()) }
            runOnUiThread { startActivity(i) }
        }
    }

    private companion object { const val PICK = 41 }
}
