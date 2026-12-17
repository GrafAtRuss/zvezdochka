@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.zvezdochka.kids

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.appcompat.app.AppCompatActivity
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var root: FrameLayout
    private lateinit var film: FilmStage
    private var authLayer: FrameLayout? = null
    private var authPoll = 0
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private var vkAnonym = ""
    private var vkAnonymUntil = 0L
    private val smotrimCache = HashMap<String, String>()

    private val http = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val vkNet = OkHttpClient.Builder()
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val all = Dns.SYSTEM.lookup(hostname)
                val v4 = all.filterIsInstance<Inet4Address>()
                return if (v4.isNotEmpty()) v4 else all
            }
        })
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val mediaHttp = vkNet.newBuilder()
        .callTimeout(0, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val response = chain.proceed(chain.request())
            fixPlaylist(response.request.url, response)
        }
        .build()

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        root = FrameLayout(this)
        root.addView(web)
        setContentView(root)
        web.setBackgroundColor(Color.TRANSPARENT)
        film = FilmStage(this, root, web, mediaHttp)
        film.attach()
        web.keepScreenOn = true
        web.isFocusable = true
        web.isFocusableInTouchMode = true
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        web.settings.useWideViewPort = true
        web.settings.loadWithOverviewMode = true
        web.settings.allowFileAccess = true
        web.settings.allowContentAccess = true
        @Suppress("DEPRECATION")
        web.settings.allowFileAccessFromFileURLs = true
        @Suppress("DEPRECATION")
        web.settings.allowUniversalAccessFromFileURLs = true
        web.settings.javaScriptCanOpenWindowsAutomatically = false
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null) return
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customCallback = callback
                web.visibility = View.GONE
                root.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
                applyImmersive(true)
            }

            override fun onHideCustomView() {
                val shown = customView ?: return
                root.removeView(shown)
                customView = null
                web.visibility = View.VISIBLE
                customCallback?.onCustomViewHidden()
                customCallback = null
                applyImmersive(false)
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(StoreBridge(), "AndroidBridge")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                val url = request.url.toString()
                val scheme = request.url.scheme?.lowercase(Locale.ROOT) ?: ""
                if (scheme != "http" && scheme != "https" && scheme != "file" && scheme != "about" && scheme != "blob") {
                    return true
                }
                return !url.startsWith("file:///android_asset/")
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                view?.setBackgroundColor(Color.TRANSPARENT)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                val host = request.url.host ?: return
                if (YtTunnel.isYoutubeHost(host)) YtTunnel.arm(http)
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString()
                if (isThirdPartyAd(url)) {
                    return WebResourceResponse(
                        "text/plain", "utf-8", 200, "OK",
                        mapOf("Access-Control-Allow-Origin" to "*"),
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
                if (isVkCdn(request)) return proxyVkCdn(request)
                if (isYoutubeEmbed(request) && !YtTunnel.on) {
                    return withReferer(request, "https://xn----8sbgknpmsdm.xn--p1ai/")
                }
                if (isVkEmbed(request)) {
                    return withReferer(request, "https://vk.com/")
                }
                val allowed = url.startsWith("https://rutube.ru/api/") ||
                    url.startsWith("https://www.googleapis.com/youtube/") ||
                    url.startsWith("https://api.vk.com/method/") ||
                    url.startsWith("https://www.youtube.com/generate_204") ||
                    url.startsWith("https://player-api.smotrim.ru/api/") ||
                    url.startsWith("https://api.github.com/repos/GrafAtRuss/zvezdochka/releases/")
                if (!allowed || request.method != "GET") return null
                return try {
                    val vkApi = url.startsWith("https://api.vk.com/")
                    val response = (if (vkApi) vkNet else http).newCall(
                        Request.Builder()
                            .url(url)
                            .header("Accept", "application/json, */*")
                            .header("User-Agent", if (vkApi) VK_UA else "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                            .header(
                                "Referer",
                                if (url.contains("smotrim.ru")) "https://smotrim.ru/" else "https://rutube.ru/"
                            )
                            .build()
                    ).execute()
                    val rawType = response.header("Content-Type", "application/json") ?: "application/json"
                    var payload = response.body?.bytes() ?: ByteArray(0)
                    payload = when {
                        url.contains("/api/play/options/") -> withoutAdvert(payload)
                        url.contains("player-api.smotrim.ru") -> withoutSmotrimAds(payload)
                        else -> payload
                    }
                    WebResourceResponse(
                        rawType.substringBefore(";").ifBlank { "application/json" },
                        "utf-8",
                        response.code,
                        if (response.isSuccessful) "OK" else "ERR",
                        mapOf(
                            "Access-Control-Allow-Origin" to "*",
                            "Access-Control-Allow-Methods" to "GET, OPTIONS"
                        ),
                        ByteArrayInputStream(payload)
                    )
                } catch (_: Exception) {
                    null
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customView != null) {
                    web.webChromeClient?.onHideCustomView()
                    return
                }
                if (authLayer != null) {
                    authPoll++
                    closeAuth()
                    return
                }
                web.evaluateJavascript("window.zvezdaBack&&window.zvezdaBack()") { }
            }
        })
        web.loadUrl("file:///android_asset/www/index.html")
        ClipProxy.start()
        YtTunnel.arm(http)
        web.requestFocus()
        handleAuthIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAuthIntent(intent)
    }

    override fun onDestroy() {
        if (::film.isInitialized) film.release()
        if (::root.isInitialized) closeAuth()
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    private fun applyImmersive(on: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val controller = window.insetsController ?: return
            if (on) {
                controller.hide(WindowInsets.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                controller.show(WindowInsets.Type.systemBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (on) {
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            } else {
                View.SYSTEM_UI_FLAG_VISIBLE
            }
        }
    }

    private fun isYoutubeEmbed(request: WebResourceRequest): Boolean {
        if (!request.method.equals("GET", true)) return false
        val host = request.url.host?.lowercase(Locale.ROOT) ?: return false
        val path = request.url.path ?: return false
        return (host == "www.youtube.com" || host == "youtube.com" || host == "www.youtube-nocookie.com") &&
            path.startsWith("/embed/")
    }

    private fun isVkEmbed(request: WebResourceRequest): Boolean {
        if (!request.method.equals("GET", true)) return false
        val host = request.url.host?.lowercase(Locale.ROOT) ?: return false
        val path = request.url.path ?: ""
        val vk = host == "vk.com" || host == "m.vk.com" || host == "vkvideo.ru" ||
            host.endsWith(".vk.com") || host.endsWith(".vkvideo.ru")
        return vk && path.contains("video_ext")
    }

    private fun isVkCdn(request: WebResourceRequest): Boolean {
        if (!request.method.equals("GET", true)) return false
        val host = request.url.host?.lowercase(Locale.ROOT) ?: return false
        if (host == "okcdn.ru" || host.endsWith(".okcdn.ru") ||
            host.endsWith(".vkuser.net") || host.endsWith(".vkuservideo.net") ||
            host.endsWith(".vk-cdn.net") || host.endsWith(".mycdn.me")
        ) {
            return true
        }
        val blob = (request.url.path ?: "") + "?" + (request.url.query ?: "")
        return host.endsWith(".userapi.com") && (blob.contains(".mp4") || blob.contains(".m3u8"))
    }

    private fun proxyVkCdn(request: WebResourceRequest): WebResourceResponse? {
        return try {
            val builder = Request.Builder()
                .url(request.url.toString())
                .header("User-Agent", VK_UA)
                .header("Referer", "https://vk.com/")
                .header("Accept", "*/*")
                .header("Accept-Encoding", "identity")
            val range = request.requestHeaders.entries.firstOrNull { it.key.equals("Range", true) }?.value
            if (!range.isNullOrBlank()) builder.header("Range", range)
            val response = mediaHttp.newCall(builder.build()).execute()
            val code = response.code
            val sniffed = response.header("Content-Type")?.substringBefore(";")?.trim().orEmpty()
            val type = sniffed.ifBlank {
                if (request.url.toString().contains(".m3u8", ignoreCase = true)) "application/vnd.apple.mpegurl" else "video/mp4"
            }
            val headers = linkedMapOf(
                "Access-Control-Allow-Origin" to "*",
                "Accept-Ranges" to "bytes"
            )
            response.header("Content-Length")?.let { headers["Content-Length"] = it }
            response.header("Content-Range")?.let { headers["Content-Range"] = it }
            val reason = when (code) {
                200 -> "OK"
                206 -> "Partial Content"
                else -> response.message.ifBlank { "ERR" }
            }
            val body = response.body ?: run {
                response.close()
                return null
            }
            val stream = object : java.io.FilterInputStream(body.byteStream()) {
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        response.close()
                    }
                }
            }
            WebResourceResponse(type, null, code, reason, headers, stream)
        } catch (_: Exception) {
            null
        }
    }

    private fun withReferer(request: WebResourceRequest, referer: String): WebResourceResponse? {
        return try {
            val call = Request.Builder().url(request.url.toString())
            request.requestHeaders.forEach { (key, value) ->
                val name = key.lowercase(Locale.ROOT)
                if (name == "referer" || name == "host" || name == "content-length") return@forEach
                call.header(key, value)
            }
            call.header("Referer", referer)
            val response = http.newCall(call.build()).execute()
            val rawType = response.header("Content-Type", "text/html") ?: "text/html"
            val headers = linkedMapOf(
                "Access-Control-Allow-Origin" to "*"
            )
            response.headers.forEach { header ->
                val name = header.first.lowercase(Locale.ROOT)
                if (name == "content-type" || name == "content-encoding" || name == "content-length" || name == "transfer-encoding") return@forEach
                headers[header.first] = header.second
            }
            WebResourceResponse(
                rawType.substringBefore(";").ifBlank { "text/html" },
                "utf-8",
                response.code,
                if (response.message.isNotBlank()) response.message else "OK",
                headers,
                response.body?.byteStream() ?: ByteArrayInputStream(ByteArray(0))
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun isThirdPartyAd(url: String): Boolean {
        val host = Uri.parse(url).host?.lowercase(Locale.ROOT) ?: return false
        val blocked = listOf(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "adfox.ru", "adfox.yandex.ru", "playoptions.rutube.ru", "yabs.yandex.ru",
            "an.yandex.ru", "ad.mail.ru", "ads.vk.com", "serving-sys.com",
            "moatads.com", "adnxs.com", "criteo.com", "taboola.com", "outbrain.com"
        )
        if (blocked.any { host == it || host.endsWith(".$it") }) return true
        return url.contains("adfox", ignoreCase = true)
    }

    private fun withoutAdvert(body: ByteArray): ByteArray {
        val text = body.toString(Charsets.UTF_8)
        if (!text.contains("\"advert\"")) return body
        return try {
            val root = JSONObject(text)
            root.put("advert", JSONArray())
            root.optJSONObject("meta")?.put("advert_rule_id", JSONObject.NULL)
            root.toString().toByteArray(Charsets.UTF_8)
        } catch (_: Exception) {
            body
        }
    }

    private fun withoutSmotrimAds(body: ByteArray): ByteArray {
        val text = body.toString(Charsets.UTF_8)
        if (!text.contains("\"adverts\"")) return body
        return try {
            val obj = JSONObject(text)
            val data = obj.optJSONObject("data") ?: return body
            data.put("adverts", JSONArray())
            obj.toString().toByteArray(Charsets.UTF_8)
        } catch (_: Exception) {
            body
        }
    }

    private fun showAuth(mode: String) {
        when (mode) {
            "vk" -> startVkLogin()
            "yt" -> if (isTv()) startYtDevice() else startYtBrowser()
        }
    }

    private fun isTv(): Boolean {
        val pm = packageManager
        return pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) &&
            !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }

    private fun startVkLogin() {
        val (verifier, challenge) = pkce()
        val state = randomToken()
        getSharedPreferences("zvezda", MODE_PRIVATE).edit()
            .putString("vk_verifier", verifier)
            .putString("vk_state", state)
            .apply()
        val uri = Uri.parse("https://id.vk.ru/authorize").buildUpon()
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("client_id", VK_CLIENT)
            .appendQueryParameter("redirect_uri", VK_REDIRECT)
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("scope", "vkid.personal_info")
            .appendQueryParameter("lang_id", "0")
            .build()
        openCustomTab(uri) { toast("Нет браузера для входа VK") }
    }

    private fun startYtBrowser() {
        startYtDevice()
    }

    private fun openCustomTab(uri: Uri, fallback: () -> Unit): Boolean {
        return try {
            val tabs = CustomTabsIntent.Builder()
                .setShowTitle(true)
                .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
                .build()
            val chrome = CustomTabsClient.getPackageName(
                this,
                listOf("com.android.chrome", "com.chrome.beta", "com.google.android.apps.chrome")
            )
            if (chrome != null) tabs.intent.setPackage(chrome)
            tabs.launchUrl(this, uri)
            true
        } catch (_: Exception) {
            fallback()
            false
        }
    }

    private fun startYtDevice() {
        closeAuth()
        val generation = ++authPoll
        Thread {
            try {
                val json = JSONObject(
                    postForm(
                        "https://oauth2.googleapis.com/device/code",
                        formBody(mapOf("client_id" to YT_TV, "scope" to YT_SCOPE))
                    )
                )
                val device = json.optString("device_code")
                val userCode = json.optString("user_code")
                val interval = json.optInt("interval", 5).coerceAtLeast(5)
                if (device.isBlank() || userCode.isBlank()) {
                    toast(json.optString("error_description").ifBlank { "YouTube не выдал код входа" })
                    return@Thread
                }
                getSharedPreferences("zvezda", MODE_PRIVATE).edit().putString("yt_client", "tv").apply()
                runOnUiThread { showDeviceCode(userCode, generation) }
                val deadline = System.currentTimeMillis() + json.optInt("expires_in", 600) * 1000L
                while (authPoll == generation && System.currentTimeMillis() < deadline && !isFinishing) {
                    Thread.sleep(interval * 1000L)
                    if (authPoll != generation) return@Thread
                    val tokenJson = JSONObject(
                        postForm(
                            "https://oauth2.googleapis.com/token",
                            formBody(
                                mapOf(
                                    "client_id" to YT_TV,
                                    "device_code" to device,
                                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"
                                )
                            )
                        )
                    )
                    val access = tokenJson.optString("access_token")
                    if (access.startsWith("ya29.")) {
                        val refresh = tokenJson.optString("refresh_token")
                        if (refresh.isNotBlank()) {
                            getSharedPreferences("zvezda", MODE_PRIVATE).edit()
                                .putString("yt_refresh", refresh).apply()
                        }
                        runOnUiThread { deliverAuth("yt", access) }
                        return@Thread
                    }
                    val err = tokenJson.optString("error")
                    if (err != "authorization_pending" && err != "slow_down") {
                        toast(tokenJson.optString("error_description").ifBlank { "Вход YouTube не завершён" })
                        return@Thread
                    }
                }
            } catch (_: Exception) {
                toast("Нет связи с YouTube")
            }
        }.start()
    }

    private fun showDeviceCode(code: String, generation: Int) {
        if (authPoll != generation) return
        closeAuth()
        val be = getSharedPreferences("zvezda", MODE_PRIVATE).getString("lang", "ru") == "be"
        val layer = FrameLayout(this)
        layer.setBackgroundColor(Color.parseColor("#24170f"))
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        column.gravity = Gravity.CENTER
        column.setPadding(48, 48, 48, 48)
        val title = TextView(this)
        title.text = if (be) "Уваход YouTube" else "Вход YouTube"
        title.setTextColor(Color.WHITE)
        title.textSize = 22f
        title.gravity = Gravity.CENTER
        val hint = TextView(this)
        hint.text = if (be) "Адкрыйце google.com/device і ўвядзіце код" else "Откройте google.com/device и введите код"
        hint.setTextColor(Color.parseColor("#efe6d4"))
        hint.textSize = 18f
        hint.gravity = Gravity.CENTER
        val big = TextView(this)
        big.text = code
        big.setTextColor(Color.parseColor("#d4b483"))
        big.textSize = 40f
        big.typeface = Typeface.DEFAULT_BOLD
        big.gravity = Gravity.CENTER
        big.setPadding(0, 28, 0, 28)
        val close = Button(this)
        close.text = if (be) "Закрыць" else "Закрыть"
        close.setOnClickListener {
            authPoll++
            closeAuth()
        }
        column.addView(title)
        column.addView(hint)
        column.addView(big)
        column.addView(close)
        layer.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(layer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        authLayer = layer
        close.requestFocus()
    }

    private fun handleAuthIntent(intent: Intent?) {
        val data = intent?.data ?: return
        val scheme = data.scheme ?: return
        when {
            scheme == "vk54970441" -> exchangeVk(data)
            scheme.startsWith("com.googleusercontent.apps.") -> exchangeYt(data)
        }
        setIntent(Intent(this, MainActivity::class.java))
    }

    private fun exchangeVk(data: Uri) {
        val prefs = getSharedPreferences("zvezda", MODE_PRIVATE)
        val code = data.getQueryParameter("code").orEmpty()
        val device = data.getQueryParameter("device_id").orEmpty()
        val state = data.getQueryParameter("state").orEmpty()
        val expected = prefs.getString("vk_state", "").orEmpty()
        val verifier = prefs.getString("vk_verifier", "").orEmpty()
        if (code.isBlank() || verifier.isBlank() || state != expected) {
            val err = data.getQueryParameter("error_description") ?: data.getQueryParameter("error")
            if (!err.isNullOrBlank()) toast(err)
            return
        }
        Thread {
            try {
                val fields = linkedMapOf(
                    "grant_type" to "authorization_code",
                    "client_id" to VK_CLIENT,
                    "code_verifier" to verifier,
                    "device_id" to device,
                    "code" to code,
                    "redirect_uri" to VK_REDIRECT,
                    "state" to state
                )
                var raw = postForm("https://id.vk.ru/oauth2/auth", formBody(fields))
                if (raw.contains("client_secret")) {
                    fields["client_secret"] = VK_SECRET
                    raw = postForm("https://id.vk.ru/oauth2/auth", formBody(fields))
                }
                val json = JSONObject(raw)
                val token = json.optString("access_token")
                if (token.isBlank()) {
                    toast(json.optString("error_description").ifBlank { "VK не выдал доступ" })
                    return@Thread
                }
                val uid = readUserId(json).ifBlank { idFromJwt(json.optString("id_token")) }.ifBlank { fetchVkUserId(token) }
                val edit = prefs.edit()
                    .putString("vk_device", device)
                    .putString("vk_refresh", json.optString("refresh_token"))
                    .putString("vkid", uid)
                if (json.optString("id_token").isNotBlank()) edit.putString("vk_id_token", json.optString("id_token"))
                edit.commit()
                runOnUiThread {
                    deliverAuth("vk", token)
                    if (uid.matches(Regex("^[1-9][0-9]{0,15}$"))) {
                        web.evaluateJavascript(
                            "window.zvezdaVkId&&window.zvezdaVkId(" + JSONObject.quote(uid) + ")",
                            null
                        )
                    }
                }
            } catch (_: Exception) {
                toast("Нет связи с VK")
            }
        }.start()
    }

    private fun exchangeYt(data: Uri) {
        val prefs = getSharedPreferences("zvezda", MODE_PRIVATE)
        val code = data.getQueryParameter("code").orEmpty()
        val state = data.getQueryParameter("state").orEmpty()
        val expected = prefs.getString("yt_state", "").orEmpty()
        val verifier = prefs.getString("yt_verifier", "").orEmpty()
        if (code.isBlank() || verifier.isBlank() || state != expected) {
            val err = data.getQueryParameter("error_description") ?: data.getQueryParameter("error")
            if (!err.isNullOrBlank()) toast(err)
            return
        }
        Thread {
            try {
                val json = JSONObject(
                    postForm(
                        "https://oauth2.googleapis.com/token",
                        formBody(
                            mapOf(
                                "client_id" to YT_ANDROID,
                                "code" to code,
                                "code_verifier" to verifier,
                                "grant_type" to "authorization_code",
                                "redirect_uri" to YT_REDIRECT
                            )
                        )
                    )
                )
                val token = json.optString("access_token")
                if (!token.startsWith("ya29.")) {
                    toast(json.optString("error_description").ifBlank { "YouTube не выдал доступ" })
                    return@Thread
                }
                val refresh = json.optString("refresh_token")
                if (refresh.isNotBlank()) prefs.edit().putString("yt_refresh", refresh).apply()
                runOnUiThread { deliverAuth("yt", token) }
            } catch (_: Exception) {
                toast("Нет связи с YouTube")
            }
        }.start()
    }

    private fun pkce(): Pair<String, String> {
        val verifier = randomToken() + randomToken()
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return verifier to challenge
    }

    private fun randomToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun formBody(fields: Map<String, String>): String {
        return fields.entries.joinToString("&") { (k, v) ->
            URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
        }
    }

    private fun postForm(url: String, body: String): String {
        val response = http.newCall(
            Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .post(body.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                .build()
        ).execute()
        return response.use { it.body?.string().orEmpty() }
    }

    private fun toast(text: String) {
        val message = text.take(180)
        runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    }

    private fun deliverAuth(mode: String, value: String) {
        val prefs = getSharedPreferences("zvezda", MODE_PRIVATE)
        if (mode == "yt") prefs.edit().putString("ytoauth", value).putString("ytuser", "1").apply()
        else prefs.edit().putString("vk", value).putString("vkuser", "1").apply()
        val quoted = JSONObject.quote(value)
        web.evaluateJavascript("window.zvezdaAuth&&window.zvezdaAuth('$mode',$quoted)", null)
        closeAuth()
    }

    private fun closeAuth() {
        authLayer?.let { root.removeView(it) }
        authLayer = null
    }

    private fun youtubeInnertube(query: String): String {
        val payload = JSONObject()
            .put(
                "context",
                JSONObject().put(
                    "client",
                    JSONObject()
                        .put("clientName", "WEB")
                        .put("clientVersion", "2.20241212.01.00")
                        .put("hl", "ru")
                        .put("gl", "RU")
                )
            )
            .put("query", query)
            .put("params", "EgIQAQ%3D%3D")
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
            .header("Content-Type", "application/json")
            .header("Accept-Language", "ru")
            .header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            )
        CookieManager.getInstance().getCookie("https://www.youtube.com")?.takeIf { it.isNotBlank() }?.let {
            req.header("Cookie", it)
        }
        val response = YtTunnel.client(http).newCall(
            req.post(payload.toString().toRequestBody("application/json".toMediaType())).build()
        ).execute()
        val text = response.use { it.body?.string().orEmpty() }
        val out = JSONArray()
        val seen = HashSet<String>()
        walkYoutube(out, seen, JSONObject(text))
        return out.toString()
    }

    private fun walkYoutube(out: JSONArray, seen: HashSet<String>, node: Any?) {
        if (out.length() >= 12 || node == null) return
        when (node) {
            is JSONObject -> {
                node.optJSONObject("videoRenderer")?.let { video ->
                    val id = video.optString("videoId")
                    val title = jsonText(video.optJSONObject("title"))
                    if (id.length == 11 && title.isNotBlank() && seen.add(id)) {
                        val length = video.optJSONObject("lengthText")?.optString("simpleText").orEmpty()
                        out.put(
                            JSONObject()
                                .put("id", id)
                                .put("title", title)
                                .put("author", jsonText(video.optJSONObject("ownerText")))
                                .put("thumbnail", "https://i.ytimg.com/vi/$id/hqdefault.jpg")
                                .put("duration", clockSeconds(length))
                        )
                    }
                }
                val keys = node.keys()
                while (keys.hasNext() && out.length() < 12) walkYoutube(out, seen, node.opt(keys.next()))
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.length() >= 12) break
                    walkYoutube(out, seen, node.opt(i))
                }
            }
        }
    }

    private fun jsonText(obj: JSONObject?): String {
        if (obj == null) return ""
        val simple = obj.optString("simpleText")
        if (simple.isNotBlank()) return simple
        val runs = obj.optJSONArray("runs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) sb.append(runs.optJSONObject(i)?.optString("text").orEmpty())
        return sb.toString()
    }

    private fun clockSeconds(text: String): Int {
        val parts = text.split(":").mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            1 -> parts[0]
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0
        }
    }

    private fun vkCatalog(query: String): String {
        val token = synchronized(this) { vkAnonymToken() }
        if (token.isBlank()) return "[]"
        val url = "https://api.vk.com/method/catalog.getVideoSearch?adult=0&count=15&v=5.199&q=" +
            URLEncoder.encode(query, "UTF-8") + "&access_token=" + URLEncoder.encode(token, "UTF-8")
        val response = vkNet.newCall(
            Request.Builder().url(url).header("User-Agent", VK_UA).header("Accept-Language", "ru").build()
        ).execute()
        val text = response.use { it.body?.string().orEmpty() }
        val rows = JSONObject(text).optJSONObject("response")?.optJSONArray("catalog_videos") ?: return "[]"
        val out = JSONArray()
        val seen = HashSet<String>()
        for (i in 0 until rows.length()) {
            if (out.length() >= 12) break
            val video = rows.optJSONObject(i)?.optJSONObject("video") ?: continue
            val title = video.optString("title")
            if (!titleMatches(title, query)) continue
            val row = vkRow(video) ?: continue
            val key = row.optLong("owner").toString() + "_" + row.optLong("id")
            if (!seen.add(key)) continue
            out.put(row)
        }
        return out.toString()
    }

    private fun titleMatches(title: String, query: String): Boolean {
        val text = title.lowercase().replace('ё', 'е')
        val words = query.lowercase().replace('ё', 'е')
            .split(Regex("[^a-zа-я0-9]+"))
            .filter { it.length > 2 }
        if (words.isEmpty()) return false
        return words.all { text.contains(it) }
    }

    private fun walkVk(out: JSONArray, seen: HashSet<String>, node: Any?, query: String) {
        if (out.length() >= 12 || node == null) return
        when (node) {
            is JSONObject -> {
                val title = node.optString("title")
                val type = node.optString("type")
                if (type == "video" && node.has("owner_id") && title.isNotBlank() && titleMatches(title, query)) {
                    val row = vkRow(node)
                    if (row != null) {
                        val key = row.optLong("owner").toString() + "_" + row.optLong("id")
                        if (seen.add(key)) out.put(row)
                    }
                }
                val keys = node.keys()
                while (keys.hasNext() && out.length() < 12) walkVk(out, seen, node.opt(keys.next()), query)
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.length() >= 12) break
                    walkVk(out, seen, node.opt(i), query)
                }
            }
        }
    }

    private fun vkThumb(images: JSONArray?): String {
        if (images == null) return ""
        var best = ""
        var width = 0
        for (i in 0 until images.length()) {
            val item = images.optJSONObject(i) ?: continue
            val w = item.optInt("width")
            val url = item.optString("url")
            if (w in (width + 1)..960 && url.startsWith("https://")) {
                best = url
                width = w
            }
        }
        return best
    }

    private fun vkFile(video: JSONObject): String = vkMedia(video).optString("mp4")

    private fun vkMedia(video: JSONObject): JSONObject {
        val files = video.optJSONObject("files") ?: return JSONObject().put("mp4", "").put("hls", "")
        val mp4s = JSONArray()
        for (key in listOf("mp4_480", "mp4_360", "mp4_720", "mp4_240", "mp4_1080", "mp4_144")) {
            val url = files.optString(key)
            if (url.startsWith("https://") && (0 until mp4s.length()).none { mp4s.optString(it) == url }) {
                mp4s.put(url)
            }
        }
        val hlsNode = files.opt("hls") ?: files.opt("hls_ondemand")
        val hls = when (hlsNode) {
            is String -> if (hlsNode.startsWith("https://")) hlsNode else ""
            is JSONObject -> {
                val url = hlsNode.optString("url").ifBlank { hlsNode.optString("src") }
                if (url.startsWith("https://")) url else ""
            }
            else -> ""
        }
        return JSONObject().put("mp4", mp4s.optString(0)).put("mp4s", mp4s).put("hls", hls)
    }

    private fun fixPlaylist(url: HttpUrl, response: Response): Response {
        if (!response.isSuccessful) return response
        val type = response.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
        val link = url.toString()
        val playlist = type.contains("mpegurl") || link.contains(".m3u8", ignoreCase = true)
        if (!playlist) return response
        val body = response.body ?: return response
        val raw = try {
            body.string()
        } catch (_: Exception) {
            return response
        }
        if (!raw.trimStart().startsWith("#EXTM3U")) {
            val media = body.contentType() ?: "application/octet-stream".toMediaType()
            return response.newBuilder()
            .body(raw.toResponseBody(media))
            .removeHeader("Content-Length")
            .removeHeader("Content-Encoding")
            .build()
        }
        val fixed = signPlaylist(url, raw)
        val mediaType = "application/vnd.apple.mpegurl".toMediaType()
        return response.newBuilder()
            .body(fixed.toResponseBody(mediaType))
            .removeHeader("Content-Length")
            .removeHeader("Content-Encoding")
            .build()
    }

    private fun signPlaylist(base: HttpUrl, text: String): String {
        val query = base.encodedQuery ?: return text
        if (query.isBlank()) return text
        val lines = text.split('\n')
        val out = StringBuilder()
        for (i in lines.indices) {
            if (i > 0) out.append('\n')
            val line = lines[i].trimEnd('\r')
            val raw = line.trim()
            if (raw.isEmpty()) {
                out.append(line)
                continue
            }
            if (raw.startsWith("#")) {
                out.append(signTag(base, line, query))
                continue
            }
            if (raw.startsWith("http://") || raw.startsWith("https://")) {
                out.append(line)
                continue
            }
            val resolved = base.resolve(raw)
            if (resolved == null || !resolved.encodedQuery.isNullOrBlank()) {
                out.append(if (resolved == null) line else resolved.toString())
                continue
            }
            out.append(resolved.newBuilder().encodedQuery(query).build().toString())
        }
        return out.toString()
    }

    private fun signTag(base: HttpUrl, line: String, query: String): String {
        val mark = "URI=\""
        val at = line.indexOf(mark)
        if (at < 0) return line
        val start = at + mark.length
        val end = line.indexOf('"', start)
        if (end <= start) return line
        val raw = line.substring(start, end)
        if (raw.startsWith("http://") || raw.startsWith("https://")) return line
        val resolved = base.resolve(raw) ?: return line
        val fixed = if (resolved.encodedQuery.isNullOrBlank()) {
            resolved.newBuilder().encodedQuery(query).build().toString()
        } else {
            resolved.toString()
        }
        return line.substring(0, start) + fixed + line.substring(end)
    }

    private fun vkPlayer(video: JSONObject): String {
        val raw = video.optString("player")
        if (!raw.startsWith("https://")) return ""
        return raw.replace("https://vk.com/video_ext.php", "https://vkvideo.ru/video_ext.php")
            .replace(Regex("[&?]__ref=[^&]*"), "")
    }

    private fun vkRow(video: JSONObject): JSONObject? {
        if (video.optString("type") == "live") return null
        if (video.optInt("content_restricted") != 0) return null
        val restriction = video.optJSONObject("restriction")
        if (restriction != null && restriction.optInt("can_play", 1) == 0) return null
        val title = video.optString("title")
        val owner = video.optLong("owner_id")
        val id = video.optLong("id")
        if (title.isBlank() || owner == 0L || id <= 0L) return null
        val player = vkPlayer(video)
        val media = vkMedia(video)
        val file = media.optString("mp4")
        val hls = media.optString("hls")
        if (file.isBlank() && hls.isBlank() && !player.contains("hash=")) return null
        return JSONObject()
            .put("owner", owner)
            .put("id", id)
            .put("title", title)
            .put("thumbnail", vkThumb(video.optJSONArray("image")))
            .put("duration", video.optInt("duration"))
            .put("file", file)
            .put("hls", hls)
            .put("player", player)
    }

    private fun vkAnonymToken(): String {
        val now = System.currentTimeMillis() / 1000
        if (vkAnonym.isNotBlank() && now < vkAnonymUntil - 120) return vkAnonym
        val response = vkNet.newCall(
            Request.Builder()
                .url("https://api.vk.com/oauth/get_anonym_token?client_id=52461373&scope=video")
                .header("User-Agent", VK_UA)
                .header("Accept-Language", "ru")
                .build()
        ).execute()
        val json = JSONObject(response.use { it.body?.string().orEmpty() })
        vkAnonym = json.optString("token")
        vkAnonymUntil = json.optLong("expired_at")
        return vkAnonym
    }

    private fun youtubeOAuth(query: String, token: String): String {
        val url = "https://www.googleapis.com/youtube/v3/search?part=snippet&type=video&videoEmbeddable=true&safeSearch=strict&maxResults=12&q=" +
            URLEncoder.encode(query, "UTF-8")
        val (code, body) = getBearer(url, token)
        if (code == 401) {
            getSharedPreferences("zvezda", MODE_PRIVATE).edit().remove("ytoauth").apply()
            return "[]"
        }
        if (code !in 200..299) return "[]"
        val items = JSONObject(body).optJSONArray("items") ?: return "[]"
        val out = JSONArray()
        for (i in 0 until items.length()) {
            if (out.length() >= 12) break
            val item = items.optJSONObject(i) ?: continue
            val id = item.optJSONObject("id")?.optString("videoId").orEmpty()
            val snippet = item.optJSONObject("snippet") ?: continue
            val title = snippet.optString("title")
            if (id.length != 11 || title.isBlank()) continue
            var thumb = snippet.optJSONObject("thumbnails")?.optJSONObject("medium")?.optString("url").orEmpty()
            if (!thumb.startsWith("https://")) thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg"
            out.put(
                JSONObject()
                    .put("id", id)
                    .put("title", title)
                    .put("author", snippet.optString("channelTitle"))
                    .put("thumbnail", thumb)
                    .put("duration", 0)
            )
        }
        return out.toString()
    }

    private fun vkUserSearch(query: String, token: String): String {
        val url = "https://api.vk.com/method/video.search?adult=0&count=12&v=5.199&q=" +
            URLEncoder.encode(query, "UTF-8") + "&access_token=" + URLEncoder.encode(token, "UTF-8")
        val response = vkNet.newCall(
            Request.Builder().url(url).header("Accept", "application/json").header("User-Agent", VK_UA).build()
        ).execute()
        val text = response.use { it.body?.string().orEmpty() }
        val items = JSONObject(text).optJSONObject("response")?.optJSONArray("items") ?: return "[]"
        val out = JSONArray()
        for (i in 0 until items.length()) {
            if (out.length() >= 12) break
            val item = items.optJSONObject(i) ?: continue
            val title = item.optString("title")
            if (!titleMatches(title, query)) continue
            val row = vkRow(item) ?: continue
            out.put(row)
        }
        return out.toString()
    }

    private fun mergeVkRows(user: String, catalog: String): String {
        val out = JSONArray()
        val index = HashMap<String, Int>()
        fun take(raw: String, fillFile: Boolean) {
            val arr = try {
                JSONArray(raw)
            } catch (_: Exception) {
                return
            }
            for (i in 0 until arr.length()) {
                val row = arr.optJSONObject(i) ?: continue
                val key = row.optLong("owner").toString() + "_" + row.optLong("id")
                if (row.optLong("owner") == 0L || row.optLong("id") <= 0L) continue
                val at = index[key]
                if (at == null) {
                    if (out.length() >= 12) continue
                    index[key] = out.length()
                    out.put(row)
                } else if (fillFile) {
                    val cur = out.optJSONObject(at) ?: continue
                    if (cur.optString("file").isBlank() && row.optString("file").startsWith("https://")) {
                        cur.put("file", row.optString("file"))
                    }
                    if (cur.optString("hls").isBlank() && row.optString("hls").startsWith("https://")) {
                        cur.put("hls", row.optString("hls"))
                    }
                    if (cur.optString("thumbnail").isBlank() && row.optString("thumbnail").startsWith("https://")) {
                        cur.put("thumbnail", row.optString("thumbnail"))
                    }
                }
            }
        }
        take(user, false)
        take(catalog, true)
        return out.toString()
    }

    private fun vkDirect(videos: String, token: String): String {
        if (token.isBlank() || !videos.matches(Regex("-?\\d+_\\d+"))) return ""
        val url = "https://api.vk.com/method/video.get?videos=" +
            URLEncoder.encode(videos, "UTF-8") + "&v=5.199&access_token=" + URLEncoder.encode(token, "UTF-8")
        val text = vkNet.newCall(
            Request.Builder().url(url).header("User-Agent", VK_UA).header("Accept", "application/json").build()
        ).execute().use { it.body?.string().orEmpty() }
        val item = JSONObject(text).optJSONObject("response")?.optJSONArray("items")?.optJSONObject(0) ?: return ""
        val media = vkMedia(item)
        val player = vkPlayer(item)
        if (player.contains("hash=")) media.put("player", player)
        return if (
            media.optString("mp4").startsWith("https://") ||
            media.optString("hls").startsWith("https://") ||
            media.optString("player").contains("hash=")
        ) {
            media.toString()
        } else {
            ""
        }
    }

    private fun getBearer(url: String, token: String): Pair<Int, String> {
        val response = YtTunnel.client(http).newCall(
            Request.Builder().url(url).header("Authorization", "Bearer $token").header("Accept", "application/json").build()
        ).execute()
        return response.use { it.code to (it.body?.string().orEmpty()) }
    }

    private fun md5(text: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun gql(name: String, query: String, varsJson: String): JSONObject? {
        val body = "{\"operationName\":${JSONObject.quote(name)},\"variables\":$varsJson,\"query\":${JSONObject.quote(query)}}"
        return try {
            val response = http.newCall(
                Request.Builder()
                    .url("https://apis.smotrim.ru/graphql?page=$name&body=${md5(body)}&vars=${md5(varsJson)}")
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .header("Origin", "https://smotrim.ru")
                    .header("Referer", "https://smotrim.ru/")
                    .header("User-Agent", "Mozilla/5.0")
                    .build()
            ).execute()
            JSONObject(response.use { it.body?.string().orEmpty() })
        } catch (_: Exception) {
            null
        }
    }

    private fun ageYears(code: String?): Int = when (code) {
        "Age6" -> 6
        "Age12" -> 12
        "Age16" -> 16
        "Age18" -> 18
        else -> 0
    }

    private fun smotrimCatalog(path: String): String {
        if (path !in setOf("/movie/cartoons", "/movie/childrens", "/movie/by")) return "[]"
        synchronized(smotrimCache) {
            smotrimCache[path]?.let { return it }
        }
        val catalog = gql(
            "CF",
            "query CF(\$url: String!) { catalogFilter(url: \$url) { data { id title ageRestriction type { enum } description images { link } } } }",
            "{\"url\":${JSONObject.quote(path)}}"
        )
        val rows = catalog?.optJSONObject("data")?.optJSONObject("catalogFilter")?.optJSONArray("data") ?: return "[]"
        val out = JSONArray()
        val limit = minOf(8, rows.length())
        for (i in 0 until limit) {
            val brand = rows.optJSONObject(i) ?: continue
            val brandId = brand.optInt("id")
            if (brandId == 0) continue
            val episodes = gql(
                "EF",
                "query EF(\$brand_id: Int!, \$first: Int!) { episodesFilter(brand_id: \$brand_id, first: \$first, page: 1) { data { fullVideo { publicId duration } } } }",
                "{\"brand_id\":$brandId,\"first\":1}"
            )
            val video = episodes?.optJSONObject("data")?.optJSONObject("episodesFilter")
                ?.optJSONArray("data")?.optJSONObject(0)?.optJSONObject("fullVideo") ?: continue
            val publicId = video.optInt("publicId")
            if (publicId == 0) continue
            val thumb = brand.optJSONArray("images")?.optJSONObject(0)?.optString("link").orEmpty()
            val kind = if (path == "/movie/by") "by" else "ru"
            out.put(
                JSONObject()
                    .put("publicId", publicId)
                    .put("title", brand.optString("title"))
                    .put("description", brand.optString("description"))
                    .put("duration", video.optInt("duration"))
                    .put("age", ageYears(brand.optString("ageRestriction")))
                    .put("thumbnail", thumb)
                    .put("brand", "Смотрим")
                    .put("type", brand.optJSONObject("type")?.optString("enum").orEmpty())
                    .put("kind", kind)
            )
        }
        val text = out.toString()
        if (out.length() > 0) synchronized(smotrimCache) { smotrimCache[path] = text }
        return text
    }

    private fun fetchVkUserId(token: String): String {
        if (token.isBlank()) return ""
        for (withSecret in listOf(true, false)) {
            try {
                val fields = linkedMapOf("client_id" to VK_CLIENT, "access_token" to token)
                if (withSecret) fields["client_secret"] = VK_SECRET
                val id = readUserId(JSONObject(postForm("https://id.vk.ru/oauth2/user_info", formBody(fields))))
                if (id.isNotBlank()) return id
            } catch (_: Exception) {
            }
        }
        return try {
            val url = "https://api.vk.com/method/users.get?v=5.199&access_token=" + URLEncoder.encode(token, "UTF-8")
            val text = http.newCall(Request.Builder().url(url).build()).execute().use { it.body?.string().orEmpty() }
            val id = JSONObject(text).optJSONArray("response")?.optJSONObject(0)?.optLong("id") ?: 0L
            if (id > 0) id.toString() else ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun refreshVkUserId(): String {
        val prefs = getSharedPreferences("zvezda", MODE_PRIVATE)
        val refresh = prefs.getString("vk_refresh", "").orEmpty()
        if (refresh.isBlank()) return ""
        val fields = linkedMapOf(
            "grant_type" to "refresh_token",
            "refresh_token" to refresh,
            "client_id" to VK_CLIENT,
            "device_id" to prefs.getString("vk_device", "").orEmpty(),
            "state" to randomToken()
        )
        var raw = try {
            postForm("https://id.vk.ru/oauth2/auth", formBody(fields))
        } catch (_: Exception) {
            return ""
        }
        if (!raw.contains("access_token")) {
            fields["client_secret"] = VK_SECRET
            raw = try {
                postForm("https://id.vk.ru/oauth2/auth", formBody(fields))
            } catch (_: Exception) {
                return ""
            }
        }
        val json = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return ""
        }
        val token = json.optString("access_token")
        val uid = readUserId(json).ifBlank { idFromJwt(json.optString("id_token")) }
        val edit = prefs.edit()
        if (token.isNotBlank()) edit.putString("vk", token)
        if (json.optString("refresh_token").isNotBlank()) edit.putString("vk_refresh", json.optString("refresh_token"))
        if (json.optString("id_token").isNotBlank()) edit.putString("vk_id_token", json.optString("id_token"))
        if (uid.matches(Regex("^[1-9][0-9]{0,15}$"))) edit.putString("vkid", uid).putString("vkuser", "1")
        edit.commit()
        return if (uid.matches(Regex("^[1-9][0-9]{0,15}$"))) uid else ""
    }

    private fun readUserId(json: JSONObject): String {
        val user = json.optJSONObject("user")
        val values = arrayOf(json.opt("user_id"), json.opt("sub"), user?.opt("user_id"), user?.opt("id"))
        for (value in values) {
            val text = value?.toString()?.trim().orEmpty().removeSuffix(".0")
            if (text.matches(Regex("^[1-9][0-9]{0,15}$"))) return text
        }
        return ""
    }

    private fun idFromJwt(jwt: String): String {
        val parts = jwt.split('.')
        if (parts.size < 2) return ""
        return try {
            var body = parts[1].replace('-', '+').replace('_', '/')
            val pad = (4 - body.length % 4) % 4
            body += "=".repeat(pad)
            readUserId(JSONObject(String(Base64.decode(body, Base64.DEFAULT), Charsets.UTF_8)))
        } catch (_: Exception) {
            ""
        }
    }

    private inner class StoreBridge {
        private val prefs = getSharedPreferences("zvezda", MODE_PRIVATE)

        @JavascriptInterface
        fun get(key: String): String = prefs.getString(key, "") ?: ""

        @JavascriptInterface
        fun set(key: String, value: String) {
            if (key.length > 40 || value.length > 160000) return
            prefs.edit().putString(key, value).apply()
        }

        @JavascriptInterface
        fun remove(key: String) {
            prefs.edit().remove(key).apply()
        }

        @JavascriptInterface
        fun ytSearch(q: String): String {
            val query = q.trim().take(80)
            if (query.length < 2) return "[]"
            val oauth = prefs.getString("ytoauth", "").orEmpty()
            if (oauth.startsWith("ya29.")) {
                try {
                    val found = youtubeOAuth(query, oauth)
                    if (found.startsWith("[") && found != "[]") return found
                } catch (_: Exception) {
                }
            }
            return try {
                youtubeInnertube(query)
            } catch (_: Exception) {
                "[]"
            }
        }

        @JavascriptInterface
        fun vkSearch(q: String): String {
            val query = q.trim().take(80)
            if (query.length < 2) return "[]"
            val token = prefs.getString("vk", "").orEmpty()
            var user = "[]"
            if (token.startsWith("vk")) {
                try {
                    user = vkUserSearch(query, token)
                } catch (_: Exception) {
                }
            }
            val catalog = try {
                vkCatalog(query)
            } catch (_: Exception) {
                "[]"
            }
            return mergeVkRows(user, catalog)
        }

        @JavascriptInterface
        fun vkResolve(key: String): String {
            val videos = key.trim()
            if (!videos.matches(Regex("-?\\d+_\\d+"))) return ""
            val tokens = ArrayList<String>()
            try {
                val anon = vkAnonymToken()
                if (anon.isNotBlank()) tokens.add(anon)
            } catch (_: Exception) {
            }
            val user = prefs.getString("vk", "").orEmpty()
            if (user.isNotBlank()) tokens.add(user)
            var playerOnly = ""
            for (token in tokens) {
                try {
                    val media = vkDirect(videos, token)
                    if (!media.startsWith("{")) continue
                    val json = JSONObject(media)
                    if (json.optString("mp4").startsWith("https://") || json.optString("hls").startsWith("https://")) {
                        return media
                    }
                    if (playerOnly.isEmpty() && json.optString("player").contains("hash=")) playerOnly = media
                } catch (_: Exception) {
                }
            }
            return playerOnly
        }

        @JavascriptInterface
        fun media(url: String): String = ClipProxy.wrap(url)

        @JavascriptInterface
        fun smotrim(path: String): String = smotrimCatalog(path)

        @JavascriptInterface
        fun openAuth(mode: String) {
            runOnUiThread { showAuth(mode) }
        }

        @JavascriptInterface
        fun clip(): String {
            return try {
                val manager = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                val text = manager.primaryClip?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString().orEmpty()
                text.take(500)
            } catch (_: Exception) {
                ""
            }
        }

        @JavascriptInterface
        fun finishApp() {
            runOnUiThread { finish() }
        }

        @JavascriptInterface
        fun setImmersive(on: Boolean) {
            runOnUiThread { applyImmersive(on) }
        }

        @JavascriptInterface
        fun openUpdate(url: String) {
            val uri = Uri.parse(url)
            val host = uri.host?.lowercase(Locale.ROOT) ?: return
            val path = uri.path ?: return
            val ok = uri.scheme == "https" &&
                host == "github.com" &&
                path.startsWith("/GrafAtRuss/zvezdochka/releases/download/") &&
                path.endsWith(".apk")
            if (!ok) return
            runOnUiThread { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        }

        @JavascriptInterface
        fun ensureVkId(): String {
            val have = prefs.getString("vkid", "").orEmpty()
            if (have.matches(Regex("^[1-9][0-9]{0,15}$"))) return have
            val fromJwt = idFromJwt(prefs.getString("vk_id_token", "").orEmpty())
            if (fromJwt.matches(Regex("^[1-9][0-9]{0,15}$"))) {
                prefs.edit().putString("vkid", fromJwt).putString("vkuser", "1").commit()
                return fromJwt
            }
            val token = prefs.getString("vk", "").orEmpty()
            val fetched = if (token.isBlank()) "" else fetchVkUserId(token)
            if (fetched.matches(Regex("^[1-9][0-9]{0,15}$"))) {
                prefs.edit().putString("vkid", fetched).putString("vkuser", "1").commit()
                return fetched
            }
            return refreshVkUserId()
        }

        @JavascriptInterface
        fun history(op: String, body: String): String {
            val id = try {
                ensureVkId()
            } catch (_: Exception) {
                ""
            }
            if (!id.matches(Regex("^[1-9][0-9]{0,15}$"))) return "{\"ok\":false}"
            if (op != "pull") {
                synchronized(histLock) { histBody = body }
                startHistory(id)
                return "{\"ok\":true,\"queued\":true}"
            }
            return historyCall(id, "pull", "")
        }

        @JavascriptInterface
        fun vkPlay(spec: String) {
            if (::film.isInitialized) film.open(spec)
        }

        @JavascriptInterface
        fun filmOpen(spec: String) {
            if (::film.isInitialized) film.open(spec)
        }

        @JavascriptInterface
        fun filmCmd(cmd: String, sec: Double) {
            if (::film.isInitialized) film.command(cmd, sec)
        }

        @JavascriptInterface
        fun filmStop() {
            if (::film.isInitialized) film.stop()
        }

        private val vkIdFetch = AtomicBoolean(false)

        private fun startVkIdFetch(token: String) {
            if (!vkIdFetch.compareAndSet(false, true)) return
            Thread {
                try {
                    val id = fetchVkUserId(token)
                    if (!id.matches(Regex("^[1-9][0-9]{0,15}$"))) return@Thread
                    prefs.edit().putString("vkid", id).putString("vkuser", "1").apply()
                    runOnUiThread {
                        web.evaluateJavascript(
                            "window.zvezdaVkId&&window.zvezdaVkId(" + JSONObject.quote(id) + ")",
                            null
                        )
                    }
                } finally {
                    vkIdFetch.set(false)
                }
            }.start()
        }
        private val histLock = Any()
        @Volatile
        private var histBody: String? = null
        private var histRunning = false
        private val histCookies = object : CookieJar {
            private val store = ArrayList<Cookie>()
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                synchronized(store) {
                    store.removeAll { old -> cookies.any { it.name == old.name && it.domain == old.domain } }
                    store.addAll(cookies)
                }
            }
            override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(store) { store.toList() }
        }

        private fun startHistory(id: String) {
            synchronized(histLock) {
                if (histRunning) return
                histRunning = true
            }
            Thread({
                try {
                    while (true) {
                        val next = synchronized(histLock) {
                            val body = histBody
                            histBody = null
                            body
                        } ?: break
                        val text = historyCall(id, "push", next)
                        val ok = text.contains("\"ok\":true")
                        runOnUiThread {
                            web.evaluateJavascript(
                                "window.zvezdaHist&&window.zvezdaHist(" + (if (ok) "true" else "false") + ")",
                                null
                            )
                        }
                    }
                } finally {
                    val again = synchronized(histLock) {
                        histRunning = false
                        histBody != null
                    }
                    if (again) startHistory(id)
                }
            }, "zv-history").apply { isDaemon = true }.start()
        }

        private fun historyCall(id: String, op: String, body: String): String {
            return try {
                val key = "c4e8a1b09f6d2745ab31e0c87d5f2a64"
                val origin = "https://xn----8sbgknpmsdm.xn--p1ai"
                val base = "$origin/index.php?option=com_zvhistory"
                val client = OkHttpClient.Builder()
                    .cookieJar(histCookies)
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .connectTimeout(12, TimeUnit.SECONDS)
                    .readTimeout(18, TimeUnit.SECONDS)
                    .callTimeout(22, TimeUnit.SECONDS)
                    .build()
                val ua = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
                if (op != "pull") {
                    try {
                        client.newCall(
                            Request.Builder().url("$origin/")
                                .header("User-Agent", ua)
                                .header("Accept", "text/html")
                                .build()
                        ).execute().close()
                    } catch (_: Exception) {
                    }
                }
                var url = "$base&task=history.$op&format=raw&vkid=$id&key=$key"
                val form = if (op == "pull") "" else {
                    val json = JSONObject(if (body.trim().startsWith("{")) body else "{}")
                    val taste = if (json.opt("taste") is JSONObject) json.getJSONObject("taste") else json
                    "vkid=" + URLEncoder.encode(id, "UTF-8") +
                        "&key=" + URLEncoder.encode(key, "UTF-8") +
                        "&taste=" + URLEncoder.encode(taste.toString(), "UTF-8")
                }
                for (hop in 0 until 3) {
                    val builder = Request.Builder().url(url)
                        .header("User-Agent", ua)
                        .header("Accept", "application/json, text/plain, */*")
                        .header("Referer", "$origin/")
                        .header("Origin", origin)
                        .header("X-Zvhistory-Key", key)
                    if (op != "pull") {
                        builder.post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    }
                    val response = client.newCall(builder.build()).execute()
                    val code = response.code
                    val location = response.header("Location").orEmpty()
                    val text = response.use { it.body?.string().orEmpty() }
                    if (code in 300..399 && location.isNotBlank()) {
                        url = when {
                            location.startsWith("https://") -> location
                            location.startsWith("/") -> origin + location
                            else -> "$origin/$location"
                        }
                        continue
                    }
                    val start = text.indexOf('{')
                    val end = text.lastIndexOf('}')
                    if (start >= 0 && end > start) return text.substring(start, end + 1)
                    return "{\"ok\":false}"
                }
                "{\"ok\":false}"
            } catch (_: Exception) {
                "{\"ok\":false}"
            }
        }
    }

    companion object {
        private const val VK_CLIENT = "54970441"
        private const val VK_REDIRECT = "vk54970441://vk.ru/blank.html"
        private const val VK_SECRET = "HQBNiQCRNK3qvGs072Fr"
        private const val YT_ANDROID = "145733499592-d6c3oa80gjqf5sikls11rfhopdqocdat.apps.googleusercontent.com"
        private const val YT_REDIRECT = "com.googleusercontent.apps.145733499592-d6c3oa80gjqf5sikls11rfhopdqocdat:/oauth2redirect"
        private const val YT_SCOPE = "https://www.googleapis.com/auth/youtube.readonly"
        private const val YT_TV = "145733499592-nfrkuho8g9lj58ejhjkif3oa8sl6h5a3.apps.googleusercontent.com"
        const val VK_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}
