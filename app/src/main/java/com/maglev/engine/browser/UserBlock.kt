package com.maglev.engine.browser

import android.content.Context
import android.content.SharedPreferences

/** Daftar blokir buatan pengguna: domain (termasuk subdomain) atau potongan alamat yang berisi "/". */
object UserBlock {
    private var prefs: SharedPreferences? = null
    @Volatile var entries: Set<String> = emptySet()
        private set

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences("userblock", Context.MODE_PRIVATE)
        entries = prefs?.getStringSet("list", emptySet())?.toSet() ?: emptySet()
    }

    fun add(text: String) {
        val e = text.trim().lowercase().substringAfter("://").removePrefix("*.").removePrefix("www.").trimEnd('/')
        if (e.contains('.')) save(entries + e)
    }

    fun remove(e: String) = save(entries - e)

    private fun save(next: Set<String>) {
        entries = next
        prefs?.edit()?.putStringSet("list", next)?.apply()
    }

    fun matches(url: String): Boolean {
        val set = entries
        if (set.isEmpty()) return false
        val rest = url.lowercase().substringAfter("://")
        val host = rest.takeWhile { it != '/' && it != '?' && it != '#' }.substringAfter('@').substringBefore(':')
        return set.any { if ('/' in it) rest.contains(it) else host == it || host.endsWith(".$it") }
    }
}
