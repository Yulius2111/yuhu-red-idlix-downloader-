package com.maglev.browser

/** Player Yuhu Red memberi tahu posisinya ke player Webtor yang tetap jalan di belakang. */
object WebtorSync {
    private var run: ((String) -> Unit)? = null
    val active get() = run != null

    fun start(eval: (String) -> Unit) { run = eval }
    fun stop() { run = null }

    fun pause() {
        run?.invoke("document.querySelectorAll('video').forEach(function(v){v.muted = true; v.pause()})")
    }

    fun follow(seconds: Long, playing: Boolean) {
        run?.invoke("""(function(t, play){
            var v = document.querySelector('video.player') || document.querySelector('video');
            if (!v) return;
            v.muted = true;
            if (Math.abs(v.currentTime - t) > 30) v.currentTime = t;
            if (play && v.paused) v.play();
            if (!play && !v.paused) v.pause();
        })($seconds, $playing)""")
    }
}
