package com.maglev.engine.browser

import android.content.Context
import android.content.SharedPreferences

/** Daftar blokir buatan pengguna: domain (termasuk subdomain) atau potongan alamat yang berisi "/". */
object UserBlock {
    private var prefs: SharedPreferences? = null
    /** Yang sedang aktif (sakelar on). */
    @Volatile var entries: Set<String> = emptySet()
        private set
    var all: Set<String> = emptySet()
        private set
    private var paused: Set<String> = emptySet()

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences("userblock", Context.MODE_PRIVATE)
        all = prefs?.getStringSet("list", emptySet())?.toSet() ?: emptySet()
        paused = prefs?.getStringSet("paused", emptySet())?.toSet() ?: emptySet()
        entries = all - paused
    }

    fun add(text: String) {
        val e = text.trim().lowercase().substringAfter("://").removePrefix("*.").removePrefix("www.").trimEnd('/')
        if (e.contains('.')) save(all + e, paused - e)
    }

    fun remove(e: String) = save(all - e, paused - e)

    fun setOn(e: String, on: Boolean) = save(all, if (on) paused - e else paused + e)

    private fun save(next: Set<String>, off: Set<String>) {
        all = next; paused = off
        entries = next - off
        prefs?.edit()?.putStringSet("list", next)?.putStringSet("paused", off)?.apply()
    }

    fun matches(url: String): Boolean {
        val set = entries
        if (set.isEmpty()) return false
        val rest = url.lowercase().substringAfter("://")
        val host = rest.takeWhile { it != '/' && it != '?' && it != '#' }.substringAfter('@').substringBefore(':')
        return set.any { if ('/' in it) rest.contains(it) else host == it || host.endsWith(".$it") }
    }
}
