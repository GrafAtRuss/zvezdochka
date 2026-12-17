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
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse
import android.webkit.WebViewClient
import android.os.Handler
import android.os.Looper
import java.io.ByteArrayInputStream
import java.util.Locale

@UnstableApi
class FilmStage(
    private val activity: MainActivity,
    private val root: FrameLayout,
    private val web: WebView,
    private val net: OkHttpClient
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
    private var embedWeb: WebView? = null
    private var embedOn = false
    @Volatile private var embedSaw = false
    private var embedUrl = ""
    private var embedStart = 0.0
    private var embedGen = 0
    private var embedProbes = 0
    private var bottomBar: LinearLayout? = null
    private var sideNav: LinearLayout? = null
    private val hideChrome = Runnable {
        if (!embedOn && player?.isPlaying == true) chrome?.visibility = View.GONE
    }
    private val embedWatch = Runnable { probeEmbed() }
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
        view.setOnClickListener { }
        root.addView(view, 0)
        playerView = view
        val overlay = FrameLayout(activity)
        overlay.visibility = View.GONE
        overlay.isClickable = false
        overlay.isFocusable = false
        val page = WebView(activity)
        page.setBackgroundColor(Color.BLACK)
        page.visibility = View.GONE
        @android.annotation.SuppressLint("SetJavaScriptEnabled")
        page.settings.javaScriptEnabled = true
        page.settings.domStorageEnabled = true
        page.settings.mediaPlaybackRequiresUserGesture = false
        page.settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        page.settings.javaScriptCanOpenWindowsAutomatically = false
        page.settings.userAgentString = MainActivity.VK_UA
        page.settings.useWideViewPort = true
        page.settings.loadWithOverviewMode = true
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(page, true)
        page.addJavascriptInterface(EmbedBridge(), "VkHost")
        page.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val host = request.url.host?.lowercase(Locale.ROOT) ?: return true
                return !(host == "vk.com" || host.endsWith(".vk.com") || host == "vkvideo.ru" || host.endsWith(".vkvideo.ru") || host == "vk.ru" || host.endsWith(".vk.ru"))
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val path = request.url.path ?: return null
                if (!request.method.equals("GET", true) || !path.contains("video_ext")) return null
                return try {
                    fetchEmbed(request.url.toString())
                } catch (_: Exception) {
                    null
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!embedOn) return
                val path = request.url.path ?: return
                if (!path.contains("video_ext")) return
                val code = error.errorCode
                val fatal = code == WebViewClient.ERROR_HOST_LOOKUP ||
                    code == WebViewClient.ERROR_CONNECT ||
                    code == WebViewClient.ERROR_TIMEOUT ||
                    code == WebViewClient.ERROR_IO
                if (fatal) emit("error")
            }
        }
        overlay.addView(page, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        embedWeb = page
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
        val side = LinearLayout(activity)
        side.orientation = LinearLayout.HORIZONTAL
        val prevTop = button("◀")
        prevTop.contentDescription = "Предыдущий"
        prevTop.setOnClickListener { deck("prev") }
        val nextTop = button("▶|")
        nextTop.contentDescription = "Следующий"
        nextTop.setOnClickListener { deck("next") }
        side.addView(prevTop)
        side.addView(nextTop)
        side.visibility = View.GONE
        top.addView(side)
        sideNav = side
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
        bottomBar = bottom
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
            val factory = OkHttpDataSource.Factory(net)
                .setUserAgent(MainActivity.VK_UA)
                .setDefaultRequestProperties(
                    mapOf(
                        "Referer" to if (referer.endsWith("/")) referer else "$referer/",
                        "Accept" to "*/*",
                        "Accept-Encoding" to "identity"
                    )
                )
            val current = player ?: return@runOnUiThread
            playingUrl = url
            embedGen++
            embedOn = false
            embedSaw = false
            handler.removeCallbacks(embedWatch)
            embedWeb?.visibility = View.GONE
            bottomBar?.visibility = View.VISIBLE
            sideNav?.visibility = View.GONE
            current.setMediaSource(
                DefaultMediaSourceFactory(factory).createMediaSource(
                    MediaItem.Builder().setUri(url).setMimeType(mime).build()
                )
            )
            current.prepare()
            current.playWhenReady = true
            showPicture()
            handler.removeCallbacks(tick)
            handler.post(tick)
        }
    }

    private fun showPicture() {
        val video = playerView ?: return
        root.removeView(video)
        root.addView(video, 0)
        video.setBackgroundColor(Color.BLACK)
        video.visibility = View.VISIBLE
        chrome?.visibility = View.GONE
        web.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        web.setBackgroundColor(Color.TRANSPARENT)
        web.bringToFront()
    }

    fun openEmbed(spec: String) {
        val json = try {
            JSONObject(spec)
        } catch (_: Exception) {
            emit("error")
            return
        }
        val embed = cleanEmbed(json.optString("embed"))
        if (!embed.contains("hash=")) {
            emit("error")
            return
        }
        val title = json.optString("title")
        val source = json.optString("source")
        val color = parseColor(json.optString("color"))
        val start = json.optDouble("start", 0.0)
        activity.runOnUiThread {
            ensure(color)
            player?.playWhenReady = false
            player?.pause()
            playerView?.visibility = View.GONE
            playingUrl = ""
            acceptError = false
            embedOn = true
            embedSaw = false
            embedGen++
            embedProbes = 0
            embedUrl = embed
            embedStart = start
            titleView?.text = listOf(source, title).filter { it.isNotBlank() }.joinToString("\n")
            bottomBar?.visibility = View.GONE
            sideNav?.visibility = View.VISIBLE
            val page = embedWeb ?: return@runOnUiThread
            page.visibility = View.VISIBLE
            chrome?.visibility = View.VISIBLE
            chrome?.bringToFront()
            page.loadDataWithBaseURL(
                "https://vk.com/",
                embedHtml(embed, start),
                "text/html",
                "utf-8",
                "https://vk.com/"
            )
            handler.removeCallbacks(embedWatch)
            handler.postDelayed(embedWatch, 1600)
            poke()
        }
    }

    fun command(cmd: String, sec: Double) {
        activity.runOnUiThread {
            if (embedOn) {
                val js = when (cmd) {
                    "play" -> "window.vkCmd&&window.vkCmd('play',0)"
                    "pause" -> "window.vkCmd&&window.vkCmd('pause',0)"
                    "seek" -> "window.vkCmd&&window.vkCmd('seek'," + sec + ")"
                    else -> return@runOnUiThread
                }
                embedWeb?.evaluateJavascript(js, null)
                poke()
                return@runOnUiThread
            }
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
        embedOn = false
        embedWeb?.destroy()
        embedWeb = null
        player?.release()
        player = null
    }

    private fun cleanEmbed(raw: String): String {
        if (!raw.startsWith("https://")) return ""
        val host = android.net.Uri.parse(raw).host?.lowercase(Locale.ROOT) ?: return ""
        val allowed = host == "vk.com" || host.endsWith(".vk.com") || host == "vkvideo.ru" || host.endsWith(".vkvideo.ru")
        if (!allowed) return ""
        var link = raw
            .replace("https://vkvideo.ru/video_ext.php", "https://vk.com/video_ext.php")
            .replace("https://m.vk.com/video_ext.php", "https://vk.com/video_ext.php")
            .replace("https://vk.ru/video_ext.php", "https://vk.com/video_ext.php")
        link = link.replace(Regex("[&?]__ref=[^&]*"), "")
        if (!link.contains("js_api=")) link += if (link.contains("?")) "&js_api=1" else "?js_api=1"
        if (!link.contains("autoplay=")) link += "&autoplay=1"
        if (!link.contains("hd=")) link += "&hd=2"
        return link
    }

    private fun embedHtml(embed: String, start: Double): String {
        val src = embed.replace("&", "\u0026amp;").replace("\"", "\u0026quot;").replace("<", "\u0026lt;")
        val seek = if (start > 1) start else 0.0
        val resume = if (seek > 1) {
            "setTimeout(function(){vkCmd('seek'," + seek + ");vkCmd('play',0);},1200);"
        } else {
            "setTimeout(function(){vkCmd('play',0);},600);"
        }
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
            "<meta name=\"referrer\" content=\"unsafe-url\">" +
            "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
            "<style>html,body{margin:0;background:#000;height:100%}" +
            "iframe{position:fixed;inset:0;width:100%;height:100%;border:0;background:#000}</style>" +
            "</head><body><iframe id=\"f\" src=\"" + src + "\" referrerpolicy=\"unsafe-url\" allow=\"autoplay; encrypted-media; fullscreen\" allowfullscreen></iframe>" +
            "<script>function vkVideo(){var frame=document.getElementById('f');try{var d=frame&&frame.contentDocument;if(d)return d.querySelector('video');}catch(e){}return null;}" +
            "function vkCmd(cmd,sec){var v=vkVideo();if(v){if(cmd==='pause')v.pause();else if(cmd==='seek'){try{v.currentTime=Number(sec)||0;}catch(e){}}if(cmd!=='pause'){var p=v.play();if(p&&p.catch)p.catch(function(){});}}var frame=document.getElementById('f');if(!frame||!frame.contentWindow)return;var msg=cmd==='seek'?{method:'seek',time:Number(sec)||0}:{method:cmd==='play'?'play':'pause'};try{frame.contentWindow.postMessage(msg,'*');}catch(e){}}" +
            "window.vkCmd=vkCmd;window.addEventListener('message',function(e){var d=e.data;" +
            "if(typeof d==='string'){try{d=JSON.parse(d);}catch(err){return;}}" +
            "if(!d||typeof d!=='object'||!window.VkHost)return;" +
            "var t=typeof d.time==='number'?d.time:(typeof d.position==='number'?d.position:(d.payload&&typeof d.payload.timestamp==='number'?d.payload.timestamp:null));" +
            "var dur=typeof d.duration==='number'?d.duration:(d.payload&&typeof d.payload.duration==='number'?d.payload.duration:0);" +
            "var ev=String(d.event||d.state||d.method||'');" +
            "if(t!=null||ev==='inited'||ev==='init'||ev==='started'||ev==='resumed'||ev==='playing'||ev==='play'||ev==='timeupdate')VkHost.state('alive');" +
            "if(t!=null)VkHost.tick(t,dur);" +
            "if(ev==='inited'||ev==='init'){if(dur>1)VkHost.tick(t||0,dur);}" +
            "if(ev==='started'||ev==='resumed'||ev==='playing'||ev==='play'||ev==='timeupdate')VkHost.state('play');" +
            "if(ev==='paused'||ev==='pause')VkHost.state('pause');" +
            "if(ev==='ended'||ev==='end')VkHost.state('ended');});" +
            resume +
            "</script></body></html>"
    }

    private val embedProbeJs =
        "(function(){function grab(doc){if(!doc||!doc.body)return 'blank';" +
            "var t=(doc.body.innerText||'').replace(/\\s+/g,' ').trim();" +
            "var v=null;try{v=doc.querySelector('video');}catch(e){}" +
            "if(v)return 'ok';" +
            "if(/недоступн|смотреть на vk|unavailable/i.test(t))return 'bad';" +
            "if(t.length<2)return 'blank';return 'wait';}" +
            "var f=document.getElementById('f');if(!f)return grab(document);" +
            "try{var w=f.contentWindow;if(!w)return 'blank';" +
            "var href=String(w.location.href||'');if(!href||href==='about:blank')return 'blank';" +
            "return grab(f.contentDocument||w.document);}catch(e){return 'cross';}})()"

    private fun probeEmbed() {
        val page = embedWeb ?: return
        if (!embedOn || embedSaw) return
        val gen = embedGen
        page.evaluateJavascript(embedProbeJs) { raw ->
            if (!embedOn || gen != embedGen || embedSaw) return@evaluateJavascript
            when (raw?.trim()?.removeSurrounding("\"")) {
                "ok", "cross" -> embedSaw = true
                "bad" -> emit("error")
                "wait" -> {
                    embedProbes++
                    if (embedProbes >= 6) embedSaw = true else handler.postDelayed(embedWatch, 1000)
                }
                else -> {
                    embedProbes++
                    if (embedProbes >= 10) emit("error") else handler.postDelayed(embedWatch, 1000)
                }
            }
        }
    }

    private fun fetchEmbed(url: String): WebResourceResponse? {
        val response = net.newCall(
            Request.Builder()
                .url(url)
                .header("User-Agent", MainActivity.VK_UA)
                .header("Referer", "https://vk.com/")
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "ru")
                .build()
        ).execute()
        val bytes = response.use { resp ->
            if (!resp.isSuccessful) return null
            resp.headers("Set-Cookie").forEach { raw ->
                CookieManager.getInstance().setCookie(url, raw)
            }
            resp.body?.bytes()
        } ?: return null
        if (bytes.isEmpty()) return null
        CookieManager.getInstance().flush()
        return WebResourceResponse(
            "text/html",
            "utf-8",
            200,
            "OK",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(shimEmbed(bytes))
        )
    }

    private fun shimEmbed(html: ByteArray): ByteArray {
        val text = html.toString(Charsets.UTF_8).replace("charset=windows-1251", "charset=utf-8")
        val shim = "<script>try{var ref='https://vk.com/';var d={configurable:true,get:function(){return ref;}};" +
            "Object.defineProperty(document,'referrer',d);}catch(e){}</script>"
        return (shim + text).toByteArray(Charsets.UTF_8)
    }

    private inner class EmbedBridge {
        @JavascriptInterface
        fun tick(pos: Double, dur: Double) {
            if (!embedOn) return
            embedSaw = true
            handler.removeCallbacks(embedWatch)
            emit("time", pos, dur)
        }

        @JavascriptInterface
        fun state(name: String) {
            if (!embedOn) return
            if (name == "alive" || name == "play") {
                embedSaw = true
                handler.removeCallbacks(embedWatch)
            }
            when (name) {
                "play" -> emit("play")
                "pause" -> emit("pause")
                "ended" -> emit("ended")
                "error" -> emit("error")
            }
        }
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
        embedGen++
        embedOn = false
        embedSaw = false
        playingUrl = ""
        handler.removeCallbacks(tick)
        handler.removeCallbacks(hideChrome)
        handler.removeCallbacks(embedWatch)
        player?.playWhenReady = false
        player?.stop()
        player?.clearMediaItems()
        playerView?.visibility = View.GONE
        web.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        web.setBackgroundColor(Color.TRANSPARENT)
        embedWeb?.loadUrl("about:blank")
        embedWeb?.visibility = View.GONE
        bottomBar?.visibility = View.VISIBLE
        sideNav?.visibility = View.GONE
        chrome?.visibility = View.GONE
    }

    private fun poke() {
        chrome?.visibility = View.GONE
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
