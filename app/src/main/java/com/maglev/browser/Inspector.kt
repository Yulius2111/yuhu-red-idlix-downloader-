package com.maglev.browser

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.*
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.maglev.engine.browser.UserBlock
import com.maglev.engine.browser.filters.FilterCatalog
import com.maglev.engine.browser.filters.FilterStore
import org.json.JSONArray
import org.json.JSONObject

/** Scanner HTML: geser assistant ke elemen, lepas = salin kode. Panel bawah: kode live dan daftar blokir. */
class Inspector(
    private val act: Activity,
    private val prefs: SharedPreferences,
    private val browser: ViewGroup,
    private val column: LinearLayout,
) {
    private val d = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private var rules = JSONArray(prefs.getString("kwRules", "[]"))
    private var hovered: JSONObject? = null
    private var picked: JSONObject? = null
    private var overWeb = false
    private var last = 0L
    private var seq = 0
    private var tab = 0
    private var panel: LinearLayout? = null
    private val content = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(act).apply { addView(content) }
    private var handler: ScriptHandler? = null
    private var handlerWeb: WebView? = null

    var extra: (Int, LinearLayout) -> Unit = { _, _ -> }

    var enabled: Boolean
        get() = prefs.getBoolean("kwScan", false)
        set(v) {
            prefs.edit().putBoolean("kwScan", v).apply()
            if (!v) closePanel()
            sync()
        }

    private fun findWeb(v: View): WebView? = when (v) {
        is WebView -> v
        is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findWeb(v.getChildAt(it)) }
        else -> null
    }
    private val web get() = findWeb(browser)

    /** Pasang aturan ke halaman sekarang dan ke setiap halaman sesudah refresh. */
    fun sync() {
        val w = web ?: return
        // Aturan blokir berlaku terus, tidak tergantung mode dev. Sakelar on = semua web, off = web asalnya saja.
        val js = AGENT + ";window.__kw.set(" + rules + ");"
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            if (handlerWeb === w) handler?.remove()
            handler = if (rules.length() > 0) WebViewCompat.addDocumentStartJavaScript(w, js, setOf("*")) else null
            handlerWeb = w
        }
        w.evaluateJavascript(js, null)
    }

    fun hover(rawX: Float, rawY: Float) {
        if (!enabled) return
        picked = null
        val w = web ?: return
        val now = SystemClock.uptimeMillis()
        if (now - last < 80) return
        last = now
        val at = IntArray(2).also { w.getLocationOnScreen(it) }
        val x = rawX - at[0]
        val y = rawY - at[1] - dp(45)          // sedikit di atas jari supaya kelihatan
        overWeb = x >= 0 && y >= 0 && x <= w.width && y <= w.height
        @Suppress("DEPRECATION") val s = w.scale
        val mine = ++seq
        val call = if (overWeb) "window.__kw.at(${x / s},${y / s})" else "window.__kw.clear()"
        w.evaluateJavascript("$AGENT;$call") { r ->
            if (mine != seq || r == null || !r.startsWith("{")) return@evaluateJavascript
            hovered = JSONObject(r)
            if (tab == 0) render()
        }
    }

    fun drop() {
        if (!enabled) return
        seq++
        web?.evaluateJavascript("window.__kw&&window.__kw.clear()", null)
        val h = hovered ?: return
        if (!overWeb) return
        overWeb = false
        picked = h
        copy(h.getString("html"))
        tab = 0
        if (panel == null) togglePanel() else render()
    }

    private fun copy(s: String) {
        act.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("html", s.take(100_000)))
        Toast.makeText(act, "Kode disalin", Toast.LENGTH_SHORT).show()
    }

    private fun add(o: JSONObject) {
        for (i in 0 until rules.length()) rules.getJSONObject(i).let {
            if (it.optString("host") == o.optString("host") && it.optString("html") == o.optString("html")) {
                it.put("off", true); it.remove("local"); save(); return
            }
        }
        rules.put(o.put("off", true))
        save()
    }

    private fun save() { prefs.edit().putString("kwRules", rules.toString()).apply(); sync() }

    fun togglePanel() {
        if (panel != null) return closePanel()
        val bar = LinearLayout(act)
        fun btn(label: String, click: () -> Unit) = bar.addView(Button(act).apply {
            text = label; textSize = 11f; isAllCaps = false; minWidth = 0; minimumWidth = 0; setPadding(0, 0, 0, 0)
            setOnClickListener { click() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        listOf("Elemen", "Blokir", "List", "Lain").forEachIndexed { i, label -> btn(label) { tab = i; render() } }
        btn("⟳") { sync(); web?.reload() }
        btn("✕") { closePanel() }
        panel = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF1B1B1F.toInt())
            addView(bar)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        column.addView(panel, LinearLayout.LayoutParams(-1, 0, 1f))
        render()
    }

    private fun closePanel() {
        panel?.let { it.removeView(scroll); column.removeView(it) }
        panel = null
    }

    private fun code(s: CharSequence) = TextView(act).apply {
        text = s; setTextColor(0xFFDDDDDD.toInt()); textSize = 11f; typeface = Typeface.MONOSPACE
        setPadding(dp(8), dp(4), dp(8), dp(4))
    }

    private fun render() {
        if (panel == null) return
        content.removeAllViews()
        if (tab >= 3) return extra(tab, content)
        if (tab == 2) {
            val on = FilterStore.enabledIds(act).toMutableSet()
            var syncing = false
            val switches = FilterCatalog.builtIn.associate { list ->
                list.id to Switch(act).apply {
                    text = list.id; setTextColor(Color.WHITE); textSize = 13f
                    minHeight = dp(52); setPadding(dp(8), 0, dp(8), 0)
                    isChecked = list.id in on
                    setOnCheckedChangeListener { _, v ->
                        if (syncing) return@setOnCheckedChangeListener
                        if (v) on.add(list.id) else on.remove(list.id)
                        FilterStore.configure(act, on, emptyMap())
                    }
                    content.addView(this)
                }
            }
            val first = switches.values.first()
            fun refresh() {
                if (panel == null || tab != 2 || first.parent !== content) return
                // Unduhan gagal mematikan list lagi: tampilkan keadaan sebenarnya beserta alasannya.
                on.clear(); on.addAll(FilterStore.enabledIds(act))
                syncing = true
                (FilterStore.status()["lists"] as? List<*>)?.forEach { row ->
                    val m = row as? Map<*, *> ?: return@forEach
                    val id = m["id"] as? String ?: return@forEach
                    val sw = switches[id] ?: return@forEach
                    val info = when {
                        m["downloading"] == true -> "mengunduh…"
                        m["failed"] == "refused" -> "file ditolak"
                        m["failed"] == "waiting" -> "menunggu jaringan"
                        m["failed"] != null -> "gagal diunduh"
                        m["onPhone"] == true -> "${(m["rules"] as? Double)?.toInt() ?: 0} aturan"
                        else -> "belum diunduh"
                    }
                    sw.text = "$id\n$info"
                    sw.isChecked = id in on
                }
                syncing = false
                content.postDelayed({ refresh() }, 1500)
            }
            refresh()
            return
        }
        if (tab == 0) {
            val h = picked ?: hovered ?: return content.addView(code("Geser tombol assistant ke elemen di web."))
            val html = h.getString("html")
            val around = h.optString("parent")
            val start = around.indexOf(html)
            val full = if (start < 0) html else around
            val s = SpannableString(full)
            val from = maxOf(start, 0)
            s.setSpan(BackgroundColorSpan(0xFF1565C0.toInt()), from, from + html.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val t = code(s)
            content.addView(code(h.optString("sel")).apply { setTextColor(Color.CYAN) })
            picked?.let { p ->
                content.addView(Button(act).apply { text = "Salin kode"; setOnClickListener { copy(html) } })
                content.addView(Button(act).apply {
                    text = "⛔ Blokir elemen ini"
                    setOnClickListener {
                        add(JSONObject(p.toString()).also { it.remove("parent") })
                        Toast.makeText(act, "Elemen diblokir", Toast.LENGTH_SHORT).show()
                        picked = null
                    }
                })
            }
            content.addView(t)
            t.post { t.layout?.let { scroll.scrollTo(0, t.top + it.getLineTop(it.getLineForOffset(from))) } }
            return
        }
        val input = EditText(act).apply { hint = "contoh: fkfj.com"; setSingleLine(); setTextColor(Color.WHITE); setHintTextColor(Color.GRAY) }
        content.addView(input)
        content.addView(Button(act).apply { text = "＋ Tambah"; setOnClickListener { UserBlock.add(input.text.toString()); render() } })
        // Tiap entri punya sakelar on/off (default on) dan tombol Hapus
        fun row(label: String, on: Boolean, toggle: (Boolean) -> Unit, delete: () -> Unit) {
            val r = LinearLayout(act)
            r.addView(Switch(act).apply {
                text = label; setTextColor(0xFFDDDDDD.toInt()); textSize = 11f; typeface = Typeface.MONOSPACE
                setPadding(dp(8), dp(8), dp(8), dp(8)); isChecked = on
                setOnCheckedChangeListener { _, v -> toggle(v) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(Button(act).apply { text = "Hapus"; setOnClickListener { delete(); render() } })
            content.addView(r)
        }
        UserBlock.all.sorted().forEach { e ->
            row("Alamat diblokir:\n$e", e in UserBlock.entries, { UserBlock.setOn(e, it) }) { UserBlock.remove(e) }
        }
        for (i in rules.length() - 1 downTo 0) {
            val o = rules.getJSONObject(i)
            if (!o.optBoolean("off")) continue
            val what = if (!o.optBoolean("script")) "Elemen: " + o.optString("html").take(120)
                else o.optString("src").let { if (it.isNotEmpty()) "Script: $it" else "Script inline: " + o.optString("text").trim().take(120) }
            val where = if (o.optBoolean("local")) "Hanya di ${o.optString("host")}" else "Semua web (diambil dari ${o.optString("host")})"
            row("$where\n$what", !o.optBoolean("local"), { on ->
                o.put("local", !on); save(); web?.reload(); render()
            }) { rules.remove(i); save(); web?.reload() }
        }
    }

    private companion object {
        val AGENT = """
(function(){
if(window.__kw)return;
var rules=[],box=null,style=null,off=[];
function path(e){var p=[];while(e&&e.nodeType===1&&e!==document.documentElement){
 if(e.id){p.unshift('#'+CSS.escape(e.id));break;}
 var n=1,s=e;while((s=s.previousElementSibling))if(s.tagName===e.tagName)n++;
 p.unshift(e.tagName.toLowerCase()+':nth-of-type('+n+')');e=e.parentElement;}return p.join('>');}
function info(e){var sc=e.tagName==='SCRIPT';return{host:location.host,sel:path(e),script:sc,
 src:sc?(e.getAttribute('src')||''):'',text:sc?e.textContent.slice(0,20000):'',
 html:e.outerHTML.slice(0,20000),parent:e.parentElement?e.parentElement.outerHTML.slice(0,40000):''};}
function blocked(s){return off.some(function(r){if(!r.script)return false;
 if(!r.src)return !s.getAttribute('src')&&s.textContent.slice(0,20000)===r.text;
 var u='';try{u=new URL(r.src,'https://'+r.host+'/').href;}catch(e){}
 return s.src===u||(r.host===location.host&&s.getAttribute('src')===r.src);});}
function kill(n){if(n.tagName==='SCRIPT'&&blocked(n)){n.type='javascript/blocked';n.remove();}}
function paint(){
 if(!style){style=document.createElement('style');}
 style.textContent=off.filter(function(r){return !r.script;}).map(function(r){return r.sel+'{display:none!important}';}).join('\n');
 if(!style.isConnected&&document.documentElement)document.documentElement.appendChild(style);}
new MutationObserver(function(m){m.forEach(function(x){x.addedNodes.forEach(kill);});
 if(off.length&&style&&!style.isConnected)paint();}).observe(document,{childList:true,subtree:true});
function clear(){if(box){box.remove();box=null;}}
window.__kw={
 set:function(a){rules=a;off=rules.filter(function(r){return r.off&&(!r.local||r.host===location.host);});
  document.querySelectorAll('script').forEach(kill);paint();},
 at:function(x,y){clear();var v=window.visualViewport;if(v){x+=v.offsetLeft;y+=v.offsetTop;}
  var e=document.elementFromPoint(x,y);if(!e)return null;var r=e.getBoundingClientRect();
  box=document.createElement('div');
  box.style.cssText='position:fixed;pointer-events:none;z-index:2147483647;background:rgba(41,182,246,.35);border:2px solid #29b6f6;left:'+r.left+'px;top:'+r.top+'px;width:'+r.width+'px;height:'+r.height+'px';
  document.documentElement.appendChild(box);return info(e);},
 clear:clear,
 scripts:function(){return Array.prototype.map.call(document.scripts,function(s){var o=info(s);delete o.parent;return o;});},
 run:function(r){if(r.script){var s=document.createElement('script');if(r.src)s.src=r.src;else s.textContent=r.text;
   document.documentElement.appendChild(s);return;}
  var e=document.querySelector(r.sel);if(e){e.scrollIntoView({block:'center'});e.click();}}
};
})()
"""
    }
}
