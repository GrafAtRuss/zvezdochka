@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.zvezdochka.kids

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import org.json.JSONObject
import android.os.Handler
import android.os.Looper

@UnstableApi
class FilmStage(
    private val activity: MainActivity,
    private val root: FrameLayout,
    private val web: WebView
) {
    private val handler = Handler(Looper.getMainLooper())
    private var playerView: PlayerView? = null
    private var player: ExoPlayer? = null
    private var chrome: FrameLayout? = null
    private var titleView: TextView? = null
    private var timeView: TextView? = null
    private var playBtn: Button? = null
    private var seek: SeekBar? = null
    private var tracking = false
    private var acceptError = false
    private var pendingSeek = -1L
    private var playingUrl = ""
    private val hideChrome = Runnable {
        if (player?.isPlaying == true) chrome?.visibility = View.GONE
    }
    private val tick = object : Runnable {
        override fun run() {
            val current = player ?: return
            val durMs = current.duration
            val posMs = current.currentPosition
            if (!tracking) {
                val bar = seek
                if (bar != null && durMs > 0) bar.progress = ((posMs * 1000L) / durMs).toInt().coerceIn(0, 1000)
                timeView?.text = clock(posMs / 1000.0) + " / " + if (durMs > 0) clock(durMs / 1000.0) else "0:00"
            }
            emit("time", posMs / 1000.0, if (durMs > 0) durMs / 1000.0 else 0.0)
            handler.postDelayed(this, 500)
        }
    }

    fun attach() {
        val view = activity.layoutInflater.inflate(R.layout.film_player, root, false) as PlayerView
        view.visibility = View.GONE
        view.setOnClickListener { poke() }
        root.addView(view)
        playerView = view
        val overlay = FrameLayout(activity)
        overlay.visibility = View.GONE
        overlay.isClickable = false
        overlay.isFocusable = false
        root.addView(
            overlay,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )
        val top = LinearLayout(activity)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dp(12), dp(12), dp(12), dp(28))
        top.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xF0120C0A.toInt(), 0x00120C0A)
        )
        val back = button("Назад")
        (back.layoutParams as LinearLayout.LayoutParams).width = dp(108)
        back.setOnClickListener { deck("back") }
        val title = TextView(activity)
        title.setTextColor(Color.WHITE)
        title.typeface = Typeface.SERIF
        title.textSize = 18f
        title.maxLines = 2
        val titleLp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        titleLp.marginStart = dp(12)
        top.addView(back)
        top.addView(title, titleLp)
        overlay.addView(top, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))

        val bottom = LinearLayout(activity)
        bottom.orientation = LinearLayout.HORIZONTAL
        bottom.gravity = Gravity.CENTER_VERTICAL
        bottom.setPadding(dp(8), dp(24), dp(8), dp(12))
        bottom.background = GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(0xF0120C0A.toInt(), 0x00120C0A)
        )
        val prev = button("◀")
        prev.contentDescription = "Предыдущий"
        prev.setOnClickListener { deck("prev") }
        val play = button("▶")
        play.contentDescription = "Пауза"
        play.setOnClickListener {
            val current = player
            if (current == null) return@setOnClickListener
            if (current.isPlaying) command("pause", 0.0) else command("play", 0.0)
        }
        val bar = SeekBar(activity)
        bar.max = 1000
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val durMs = player?.duration ?: 0L
                if (durMs > 0) timeView?.text = clock(durMs * progress / 1000.0 / 1000.0) + " / " + clock(durMs / 1000.0)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                tracking = true
                poke()
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                tracking = false
                val durMs = player?.duration ?: 0L
                val progress = seekBar?.progress ?: return
                if (durMs > 0) deck("seek", (durMs * progress / 1000.0) / 1000.0)
                poke()
            }
        })
        val time = TextView(activity)
        time.setTextColor(Color.WHITE)
        time.text = "0:00"
        time.textSize = 14f
        time.typeface = Typeface.DEFAULT_BOLD
        val next = button("▶|")
        next.contentDescription = "Следующий"
        next.setOnClickListener { deck("next") }
        bottom.addView(prev)
        bottom.addView(play)
        bottom.addView(bar, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        bottom.addView(time)
        bottom.addView(next)
        val bottomLp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
        bottomLp.gravity = Gravity.BOTTOM
        overlay.addView(bottom, bottomLp)
        chrome = overlay
        titleView = title
        timeView = time
        playBtn = play
        seek = bar
    }

    fun open(spec: String) {
        val json = try {
            JSONObject(spec)
        } catch (_: Exception) {
            emit("error")
            return
        }
        val url = json.optString("url")
        if (!url.startsWith("https://")) {
            emit("error")
            return
        }
        val start = json.optDouble("start", 0.0)
        val kind = json.optString("kind")
        val referer = json.optString("referer").ifBlank { "https://vk.com/" }
        val title = json.optString("title")
        val source = json.optString("source")
        val color = parseColor(json.optString("color"))
        activity.runOnUiThread {
            ensure(color)
            titleView?.text = listOf(source, title).filter { it.isNotBlank() }.joinToString("\n")
            pendingSeek = if (start > 1) (start * 1000).toLong() else -1L
            acceptError = true
            val mime = if (kind == "hls" || url.contains(".m3u8", ignoreCase = true)) {
                MimeTypes.APPLICATION_M3U8
            } else {
                MimeTypes.VIDEO_MP4
            }
            val origin = referer.trimEnd('/')
            val http = DefaultHttpDataSource.Factory()
                .setUserAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                .setDefaultRequestProperties(
                    mapOf(
                        "Referer" to if (referer.endsWith("/")) referer else "$referer/",
                        "Origin" to origin,
                        "Accept" to "*/*",
                        "Accept-Encoding" to "identity"
                    )
                )
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(60000)
            val current = player ?: return@runOnUiThread
            playingUrl = url
            current.setMediaSource(
                DefaultMediaSourceFactory(http).createMediaSource(
                    MediaItem.Builder().setUri(url).setMimeType(mime).build()
                )
            )
            current.prepare()
            current.playWhenReady = true
            playerView?.visibility = View.VISIBLE
            poke()
            handler.removeCallbacks(tick)
            handler.post(tick)
        }
    }

    fun command(cmd: String, sec: Double) {
        activity.runOnUiThread {
            val current = player ?: return@runOnUiThread
            when (cmd) {
                "play" -> {
                    current.playWhenReady = true
                    current.play()
                }
                "pause" -> {
                    current.playWhenReady = false
                    current.pause()
                }
                "seek" -> current.seekTo((sec * 1000).toLong().coerceAtLeast(0))
            }
            poke()
        }
    }

    fun stop() {
        activity.runOnUiThread { hide() }
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
    }

    private fun ensure(color: Int) {
        if (player == null) {
            val created = ExoPlayer.Builder(activity).build()
            created.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY && pendingSeek >= 0) {
                        created.seekTo(pendingSeek)
                        pendingSeek = -1
                    }
                    if (state == Player.STATE_ENDED) emit("ended")
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    playBtn?.text = if (isPlaying) "❚❚" else "▶"
                    if (isPlaying) {
                        emit("play")
                        poke()
                    } else if (created.playWhenReady.not() && created.playbackState != Player.STATE_ENDED) {
                        emit("pause")
                        chrome?.visibility = View.VISIBLE
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    val failed = playingUrl
                    handler.post {
                        if (failed.isEmpty() || failed != playingUrl || !acceptError) return@post
                        acceptError = false
                        emit("error")
                    }
                }
            })
            player = created
            playerView?.player = created
        }
        playBtn?.setBackgroundColor(color)
        chrome?.findPlayButtons(color)
    }

    private fun hide() {
        acceptError = false
        playingUrl = ""
        handler.removeCallbacks(tick)
        handler.removeCallbacks(hideChrome)
        player?.playWhenReady = false
        player?.stop()
        player?.clearMediaItems()
        playerView?.visibility = View.GONE
        chrome?.visibility = View.GONE
    }

    private fun poke() {
        chrome?.visibility = View.VISIBLE
        playBtn?.requestFocus()
        handler.removeCallbacks(hideChrome)
        if (player?.isPlaying == true) handler.postDelayed(hideChrome, 3500)
    }

    private fun deck(cmd: String, sec: Double = 0.0) {
        val js = "window.zvezdaDeck&&window.zvezdaDeck(" + JSONObject.quote(cmd) + "," + sec + ")"
        web.evaluateJavascript(js, null)
    }

    private fun emit(ev: String, a: Double? = null, b: Double? = null) {
        val js = if (a == null) {
            "window.zvezdaFilm&&window.zvezdaFilm(" + JSONObject.quote(ev) + ")"
        } else {
            "window.zvezdaFilm&&window.zvezdaFilm(" + JSONObject.quote(ev) + "," + a + "," + (b ?: 0.0) + ")"
        }
        web.post { web.evaluateJavascript(js, null) }
    }

    private fun button(label: String): Button {
        val btn = Button(activity)
        btn.text = label
        btn.isAllCaps = false
        btn.setTextColor(Color.WHITE)
        btn.textSize = 16f
        btn.typeface = Typeface.DEFAULT_BOLD
        btn.setBackgroundColor(0xFFC4552A.toInt())
        val lp = LinearLayout.LayoutParams(dp(64), dp(48))
        lp.marginEnd = dp(8)
        btn.layoutParams = lp
        return btn
    }

    private fun FrameLayout.findPlayButtons(color: Int) {
        fun paint(view: View) {
            if (view is Button) view.setBackgroundColor(color)
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) paint(view.getChildAt(i))
            }
        }
        paint(this)
    }

    private fun parseColor(raw: String): Int {
        return try {
            Color.parseColor(if (raw.startsWith("#")) raw else "#c4552a")
        } catch (_: Exception) {
            0xFFC4552A.toInt()
        }
    }

    private fun dp(n: Int): Int = (n * activity.resources.displayMetrics.density).toInt()

    private fun clock(sec: Double): String {
        val s = sec.toInt().coerceAtLeast(0)
        return (s / 60).toString() + ":" + (s % 60).toString().padStart(2, '0')
    }
}
