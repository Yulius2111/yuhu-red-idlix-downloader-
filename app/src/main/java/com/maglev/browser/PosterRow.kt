package com.maglev.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.SharedPreferences
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.min

/**
 * Tiga poster tetap di bawah daftar bookmark.
 * Ketuk: buka web. Tombol rumah: jadikan Home (emas). Tahan 5 detik: ubah alamat.
 */
class PosterRow(
    private val act: Activity,
    private val prefs: SharedPreferences,
    private val home: () -> String,
    private val toUrl: (String) -> String,
    private val open: (String) -> Unit,
) {
    private class Site(val key: String, val name: String, val image: Int, val fallback: String)

    private val sites = listOf(
        Site("poster_idlix", "IDLIX", R.drawable.poster_idlix, "https://z4.idlixku.com/"),
        Site("poster_lk21", "LK21", R.drawable.poster_lk21, "https://tv14.lk21official.cc/"),
        Site("poster_stremio", "Stremio", R.drawable.poster_stremio, "https://web.strem.io/"),
    )
    private val buttons = ArrayList<Pair<Site, ImageView>>()

    private fun dp(v: Int) = (v * act.resources.displayMetrics.density).toInt()
    private fun url(s: Site) = prefs.getString(s.key, null) ?: s.fallback
    private fun same(a: String, b: String) = a.trimEnd('/').equals(b.trimEnd('/'), ignoreCase = true)

    fun view(): View {
        val screen = act.resources.displayMetrics
        // ukuran dibatasi supaya tidak kebesaran saat layar mendatar
        val width = min(dp(104), (min(screen.widthPixels, screen.heightPixels) * 0.82f - dp(56)).toInt() / 3)
        val height = width * 297 / 187
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(14))
            clipChildren = false
            clipToPadding = false
        }
        buttons.clear()
        for (site in sites) row.addView(card(site, width, height), LinearLayout.LayoutParams(width, height).apply {
            leftMargin = dp(6); rightMargin = dp(6)
        })
        paint()
        return row
    }

    private fun card(site: Site, w: Int, h: Int): View {
        val box = FrameLayout(act)
        val image = ImageView(act).apply {
            setImageResource(site.image)
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = site.name
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, view.width * 0.09f)
                }
            }
            clipToOutline = true
        }
        box.addView(image, FrameLayout.LayoutParams(-1, -1))
        val size = w * 60 / 187
        val button = ImageView(act).apply {
            val pad = size / 5
            setPadding(pad, pad, pad, pad)
            contentDescription = "Jadikan ${site.name} Home"
            setOnClickListener {
                prefs.edit().putString("home", url(site)).apply()
                paint()
                it.scaleX = 0.6f; it.scaleY = 0.6f
                it.animate().scaleX(1f).scaleY(1f).setDuration(350).setInterpolator(OvershootInterpolator(4f)).start()
                Toast.makeText(act, "${site.name} jadi Home", Toast.LENGTH_SHORT).show()
            }
        }
        box.addView(button, FrameLayout.LayoutParams(size, size).apply {
            leftMargin = w * 150 / 187 - size / 2
            topMargin = h * 37 / 297 - size / 2
        })
        buttons.add(site to button)
        touch(box, site)
        return box
    }

    private fun paint() {
        for ((site, button) in buttons) {
            val gold = same(url(site), home())
            button.setImageResource(if (gold) R.drawable.home_fill else R.drawable.home_line)
            button.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (gold) 0xF0453718.toInt() else 0xD916161C.toInt())
            }
        }
    }

    private fun touch(card: View, site: Site) {
        val slop = ViewConfiguration.get(act).scaledTouchSlop
        var x = 0f
        var y = 0f
        var down = 0L
        var waiting = false
        fun rest() = card.animate().scaleX(1f).scaleY(1f).setDuration(280)
            .setInterpolator(OvershootInterpolator(3f)).start()
        val long = Runnable {
            waiting = false
            card.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            rest()
            edit(site)
        }
        fun cancel() { waiting = false; card.removeCallbacks(long); rest() }
        card.isClickable = true
        card.setOnClickListener {
            card.animate().scaleX(1.06f).scaleY(1.06f).setDuration(140).withEndAction { open(url(site)) }.start()
        }
        card.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x = e.x; y = e.y; down = e.eventTime; waiting = true
                    // mengecil pelan selama ditahan, supaya terasa sedang dihitung
                    v.animate().scaleX(0.88f).scaleY(0.88f).setDuration(5000)
                        .setInterpolator(DecelerateInterpolator(2.5f)).start()
                    v.postDelayed(long, 5000)
                }
                MotionEvent.ACTION_MOVE -> if (waiting && (abs(e.x - x) > slop * 2 || abs(e.y - y) > slop * 2)) cancel()
                MotionEvent.ACTION_UP -> if (waiting) {
                    val tap = e.eventTime - down < 800
                    cancel()
                    if (tap) v.performClick()
                }
                MotionEvent.ACTION_CANCEL -> cancel()
            }
            true
        }
    }

    private fun edit(site: Site) {
        val input = EditText(act).apply {
            setText(url(site)); setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        val col = FrameLayout(act).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input, -1, -2) }
        fun save(new: String?) {
            val wasHome = same(url(site), home())
            prefs.edit().apply { if (new == null) remove(site.key) else putString(site.key, new) }.apply()
            if (wasHome) prefs.edit().putString("home", url(site)).apply()
            paint()
        }
        val dialog = AlertDialog.Builder(act).setTitle("Alamat ${site.name}").setView(col)
            .setPositiveButton("Simpan", null)
            .setNeutralButton("Bawaan") { _, _ -> save(null) }
            .setNegativeButton("Batal", null).create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val t = input.text.toString().trim()
            if ('.' !in t || t.any { it.isWhitespace() }) { input.error = "Link tidak valid"; return@setOnClickListener }
            save(toUrl(t))
            dialog.dismiss()
        }
    }
}
