package com.zvezdochka.kids

import android.content.Intent
import android.net.Uri
import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {
    private lateinit var web: WebView

    private val http = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        setContentView(web)
        web.keepScreenOn = true
        web.isFocusable = true
        web.isFocusableInTouchMode = true
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.settings.useWideViewPort = true
        web.settings.loadWithOverviewMode = true
        web.settings.allowFileAccess = true
        web.settings.allowContentAccess = true
        @Suppress("DEPRECATION")
        web.settings.allowUniversalAccessFromFileURLs = true
        web.webChromeClient = WebChromeClient()
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(StoreBridge(), "AndroidBridge")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                if (!request.isForMainFrame) return false
                return !request.url.toString().startsWith("file:///android_asset/")
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                val url = request.url.toString()
                if (isThirdPartyAd(url)) {
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        200,
                        "OK",
                        mapOf("Access-Control-Allow-Origin" to "*"),
                        java.io.ByteArrayInputStream(ByteArray(0))
                    )
                }
                val allowed = url.startsWith("https://rutube.ru/api/") ||
                    url.startsWith("https://www.googleapis.com/youtube/") ||
                    url.startsWith("https://api.vk.com/method/") ||
                    url.startsWith("https://www.youtube.com/generate_204") ||
                    url.startsWith("https://api.github.com/repos/GrafAtRuss/zvezdochka/releases/")
                if (!allowed || request.method != "GET") return null
                return try {
                    val response = http.newCall(
                        Request.Builder()
                            .url(url)
                            .header("Accept", "application/json, */*")
                            .header(
                                "User-Agent",
                                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                                    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
                            )
                            .header("Referer", "https://rutube.ru/")
                            .build()
                    ).execute()
                    val rawType = response.header("Content-Type", "application/json") ?: "application/json"
                    val rawBody = response.body?.bytes() ?: ByteArray(0)
                    val payload = if (url.contains("/api/play/options/")) withoutAdvert(rawBody) else rawBody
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
                web.evaluateJavascript("window.zvezdaBack&&window.zvezdaBack()") { }
            }
        })
        web.loadUrl("file:///android_asset/www/index.html")
        web.requestFocus()
    }

    override fun onDestroy() {
        if (::web.isInitialized) {
            web.destroy()
        }
        super.onDestroy()
    }

    private fun isThirdPartyAd(url: String): Boolean {
        val host = android.net.Uri.parse(url).host?.lowercase() ?: return false
        val blocked = listOf(
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "adfox.ru",
            "adfox.yandex.ru",
            "playoptions.rutube.ru",
            "yabs.yandex.ru",
            "an.yandex.ru",
            "ad.mail.ru",
            "ads.vk.com",
            "serving-sys.com",
            "moatads.com",
            "adnxs.com",
            "criteo.com",
            "taboola.com",
            "outbrain.com"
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

    private inner class StoreBridge {
        private val prefs = getSharedPreferences("zvezda", MODE_PRIVATE)

        @JavascriptInterface
        fun get(key: String): String = prefs.getString(key, "") ?: ""

        @JavascriptInterface
        fun set(key: String, value: String) {
            if (key.length > 40 || value.length > 20000) return
            prefs.edit().putString(key, value).apply()
        }

        @JavascriptInterface
        fun remove(key: String) {
            prefs.edit().remove(key).apply()
        }

        @JavascriptInterface
        fun finishApp() {
            runOnUiThread { finish() }
        }

        @JavascriptInterface
        fun setImmersive(on: Boolean) {
            runOnUiThread {
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    val controller = window.insetsController ?: return@runOnUiThread
                    if (on) {
                        controller.hide(android.view.WindowInsets.Type.systemBars())
                        controller.systemBarsBehavior =
                            android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    } else {
                        controller.show(android.view.WindowInsets.Type.systemBars())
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
        }

        @JavascriptInterface
        fun openUpdate(url: String) {
            val uri = Uri.parse(url)
            val host = uri.host?.lowercase() ?: return
            val path = uri.path ?: return
            val apk = path.endsWith(".apk")
            val githubRelease = host == "github.com" &&
                path.startsWith("/GrafAtRuss/zvezdochka/releases/download/") &&
                apk
            if (uri.scheme != "https" || !githubRelease) return
            runOnUiThread {
                startActivity(Intent(Intent.ACTION_VIEW, uri))
            }
        }
    }
}
