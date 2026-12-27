package com.maglev.browser

import android.app.Activity
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Sesi transcoder Webtor. Playlist hanya berisi bagian yang sudah diproses, mulai dari "offset".
 * Waktu film = offset + posisi player. Lompat jauh: POST .../seek?t=detik, lalu muat ulang playlist.
 */
object SessionSeek {
    fun isSession(url: String) = url.toHttpUrlOrNull()?.let { "session" in it.pathSegments } == true

    private val OFFSET = Regex("#EXT-X-SESSION-OFFSET:([0-9.]+)")

    private fun fetch(client: OkHttpClient, req: Request) = client.newCall(req).execute().use {
        if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
        it.body?.string().orEmpty()
    }

    private fun builder(url: String, headers: Map<String, String>) =
        Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }

    /** Waktu film (ms) untuk potongan pertama di playlist. Jangan dipanggil di thread utama. */
    fun offset(client: OkHttpClient, master: String, headers: Map<String, String>): Long? =
        OFFSET.find(fetch(client, builder(master, headers).build()))
            ?.groupValues?.get(1)?.toDoubleOrNull()?.let { (it * 1000).toLong() }

    /** Minta server mulai dari [seconds]; hasilnya offset baru (ms). Jangan dipanggil di thread utama. */
    fun seek(client: OkHttpClient, master: String, headers: Map<String, String>, seconds: Long): Long {
        val url = master.toHttpUrlOrNull() ?: throw IOException("alamat sesi tidak dikenal")
        val seekUrl = url.newBuilder()
            .setPathSegment(url.pathSize - 1, "seek")
            .addQueryParameter("t", seconds.toString())
            .build().toString()
        val body = fetch(client, builder(seekUrl, headers).post(ByteArray(0).toRequestBody()).build())
        val answered = runCatching { JSONObject(body).optDouble("offset", -1.0) }.getOrDefault(-1.0)
        if (answered >= 0) return (answered * 1000).toLong()
        // jawaban tanpa offset: baca dari playlist, atau pakai pembulatan 30 detik milik server
        return runCatching { offset(client, master, headers) }.getOrNull() ?: (seconds / 30 * 30 * 1000)
    }

    private val TIME = Regex("(?:(\\d+):)?(\\d{1,2}):(\\d{2})[.,](\\d{3})")

    /** Salinan subtitle dengan semua waktu dimundurkan [offsetMs], supaya cocok dengan posisi player. */
    fun shift(file: File, offsetMs: Long): File {
        if (offsetMs <= 0) return file
        val vtt = file.name.endsWith(".vtt")
        fun ms(m: MatchResult): Long {
            val (h, min, s, f) = m.destructured
            return ((h.toLongOrNull() ?: 0L) * 3600 + min.toLong() * 60 + s.toLong()) * 1000 + f.toLong()
        }
        fun stamp(t: Long) = "%02d:%02d:%02d%s%03d".format(java.util.Locale.ROOT,
            t / 3_600_000, t / 60_000 % 60, t / 1000 % 60, if (vtt) "." else ",", t % 1000)
        val blocks = file.readText().replace("\r\n", "\n").split(Regex("\n{2,}")).mapNotNull { block ->
            val lines = block.lines().toMutableList()
            val i = lines.indexOfFirst { "-->" in it }
            if (i < 0) return@mapNotNull block
            val times = TIME.findAll(lines[i]).take(2).toList()
            if (times.size < 2) return@mapNotNull block
            val end = ms(times[1]) - offsetMs
            if (end <= 0) return@mapNotNull null
            val start = (ms(times[0]) - offsetMs).coerceAtLeast(0)
            val rest = lines[i].substring(times[1].range.last + 1)   // pengaturan posisi VTT
            lines[i] = stamp(start) + " --> " + stamp(end) + rest
            lines.joinToString("\n")
        }
        return File(file.parentFile, "geser_${offsetMs}_${file.name}").apply { writeText(blocks.joinToString("\n\n")) }
    }
}

/** Seek bar dengan durasi film penuh, menggantikan bar bawaan yang hanya tahu bagian yang sudah diproses. */
class FullSeekBar(ctx: Activity, root: FrameLayout, private val durationMs: Long, onSeek: (Long) -> Unit) {
    private val label = TextView(ctx).apply { setTextColor(Color.WHITE); textSize = 14f }
    private val bar = SeekBar(ctx).apply { max = (durationMs / 1000).toInt() }
    private val box = LinearLayout(ctx)
    private var dragging = false

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
        else "%02d:%02d".format(s / 60, s % 60)
    }

    private fun text(ms: Long) { label.text = "${clock(ms)}  ·  ${clock(durationMs)}" }

    init {
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        box.orientation = LinearLayout.VERTICAL
        box.setBackgroundColor(Color.argb(210, 0, 0, 0))
        box.setPadding(dp(8), dp(8), dp(8), dp(10))
        box.addView(bar, LinearLayout.LayoutParams(-1, dp(36)))
        label.setPadding(dp(14), 0, 0, 0)
        box.addView(label)
        box.visibility = View.GONE
        root.addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) text(value * 1000L)
            }
            override fun onStartTrackingTouch(s: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(s: SeekBar) { dragging = false; onSeek(s.progress * 1000L) }
        })
        text(0)
    }

    fun show(visible: Boolean) { box.visibility = if (visible) View.VISIBLE else View.GONE }

    fun update(positionMs: Long, bufferedMs: Long) {
        if (dragging) return
        bar.progress = (positionMs / 1000).toInt()
        bar.secondaryProgress = (bufferedMs / 1000).toInt()
        text(positionMs)
    }
}
