package com.zvezdochka.kids

import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Plays VK CDN files from the in-app player. The phone asks 127.0.0.1,
 * and this proxy fetches the signed file with a VK referer and Range.
 */
object ClipProxy {
    @Volatile
    var port: Int = 0
        private set

    private val started = AtomicBoolean(false)
    private val http = OkHttpClient.Builder()
        .callTimeout(0, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun start() {
        if (!started.compareAndSet(false, true)) return
        Thread({
            try {
                val server = ServerSocket()
                server.reuseAddress = true
                server.bind(InetSocketAddress("127.0.0.1", 0))
                port = server.localPort
                while (!server.isClosed) {
                    val socket = try {
                        server.accept()
                    } catch (_: Exception) {
                        break
                    }
                    Thread({ serve(socket) }, "clip-proxy").apply { isDaemon = true }.start()
                }
            } catch (_: Exception) {
                started.set(false)
            }
        }, "clip-listen").apply { isDaemon = true }.start()
    }

    fun wrap(remote: String): String {
        if (!allowed(remote)) return ""
        start()
        val deadline = System.currentTimeMillis() + 1500
        while (port == 0 && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(20)
            } catch (_: InterruptedException) {
                break
            }
        }
        if (port == 0) return ""
        return "http://127.0.0.1:$port/m?u=" + URLEncoder.encode(remote, "UTF-8")
    }

    private fun allowed(remote: String): Boolean {
        if (!remote.startsWith("https://") || remote.length > 4000) return false
        val host = Uri.parse(remote).host?.lowercase(Locale.ROOT) ?: return false
        return host == "okcdn.ru" || host.endsWith(".okcdn.ru") ||
            host.endsWith(".vkuser.net") || host.endsWith(".vkuservideo.net") ||
            host.endsWith(".userapi.com")
    }

    private fun serve(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 8000
            val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val request = reader.readLine() ?: return
            var range = ""
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val cut = line.indexOf(':')
                if (cut > 0 && line.substring(0, cut).trim().equals("Range", true)) {
                    range = line.substring(cut + 1).trim()
                }
            }
            val path = request.split(" ").getOrNull(1).orEmpty()
            val encoded = path.substringAfter("?", "")
                .split("&")
                .firstOrNull { it.startsWith("u=") }
                ?.substring(2)
                .orEmpty()
            val remote = try {
                URLDecoder.decode(encoded, "UTF-8")
            } catch (_: Exception) {
                ""
            }
            val out = client.getOutputStream()
            if (!allowed(remote)) {
                writeStatus(out, 403, "Forbidden", "text/plain", ByteArray(0))
                return
            }
            try {
                val call = Request.Builder()
                    .url(remote)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                    .header("Referer", "https://vk.com/")
                    .header("Origin", "https://vk.com")
                    .header("Accept", "*/*")
                    .header("Accept-Encoding", "identity")
                if (range.startsWith("bytes=")) call.header("Range", range)
                val response = http.newCall(call.build()).execute()
                response.use { upstream ->
                    val code = upstream.code
                    val reason = when (code) {
                        206 -> "Partial Content"
                        200 -> "OK"
                        else -> "ERR"
                    }
                    val type = upstream.header("Content-Type")?.substringBefore(";")?.ifBlank { "video/mp4" } ?: "video/mp4"
                    val head = StringBuilder()
                    head.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
                    head.append("Content-Type: ").append(type).append("\r\n")
                    head.append("Accept-Ranges: bytes\r\n")
                    head.append("Access-Control-Allow-Origin: *\r\n")
                    head.append("Connection: close\r\n")
                    upstream.header("Content-Length")?.let { head.append("Content-Length: ").append(it).append("\r\n") }
                    upstream.header("Content-Range")?.let { head.append("Content-Range: ").append(it).append("\r\n") }
                    head.append("\r\n")
                    client.soTimeout = 0
                    out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
                    upstream.body?.byteStream()?.use { input ->
                        val buf = ByteArray(16384)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                    out.flush()
                }
            } catch (_: Exception) {
                try {
                    writeStatus(out, 502, "Bad Gateway", "text/plain", ByteArray(0))
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun writeStatus(out: OutputStream, code: Int, reason: String, type: String, body: ByteArray) {
        val text = "HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        out.write(text.toByteArray(Charsets.ISO_8859_1))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }
}
