package com.maglev.engine.lists

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.maglev.engine.browser.filters.FilterStore

/** Update filter list sekali sehari lewat Wi-Fi, diperiksa saat aplikasi dibuka. */
object ListsUpdater {
    private fun prefs(c: Context) = c.getSharedPreferences(c.packageName + "_lists", Context.MODE_PRIVATE)

    fun autoOn(context: Context): Boolean {
        // Sakelar disimpan MainActivity di preferensi aktivitasnya.
        val on = context.getSharedPreferences("shell", Context.MODE_PRIVATE).getBoolean("filterAuto", true)
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val net = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return on && net.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    fun dailyCheck(context: Context) {
        val app = context.applicationContext
        if (autoOn(app) && System.currentTimeMillis() - prefs(app).getLong("last", 0L) > 86_400_000L) run(app) {}
    }

    fun run(context: Context, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        Thread {
            val r = FilterStore.update(app)
            val kind = (r["result"] as? Map<*, *>)?.get("kind")
            val ok = r["ok"] == true && (kind == "updated" || kind == "upToDate")
            if (ok) prefs(app).edit().putLong("last", System.currentTimeMillis()).apply()
            done(ok)
        }.start()
    }
}
