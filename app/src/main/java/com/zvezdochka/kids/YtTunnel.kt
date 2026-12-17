package com.zvezdochka.kids

import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * If YouTube itself does not answer, open a local proxy and send only YouTube
 * hosts through the fastest live proxy from the site component.
 */
object YtTunnel {
    private const val FEED =
        "https://xn----8sbgknpmsdm.xn--p1ai/index.php?option=com_ytproxies&task=feed.live&key=100360641b35a701f6bdaccd027e38b6&limit=5"

    @Volatile
    var on: Boolean = false
        private set

    @Volatile
    private var proxied: OkHttpClient? = null

    private val starting = AtomicBoolean(false)

    fun client(direct: OkHttpClient): OkHttpClient = proxied ?: direct

    fun isYoutubeHost(host: String): Boolean {
        val h = host.lowercase()
        return h == "youtube.com" || h.endsWith(".youtube.com") ||
            h == "youtu.be" || h.endsWith(".youtu.be") ||
            h == "googlevideo.com" || h.endsWith(".googlevideo.com") ||
            h == "ytimg.com" || h.endsWith(".ytimg.com") ||
            h == "ggpht.com" || h.endsWith(".ggpht.com") ||
            h == "youtubei.googleapis.com" || h.endsWith(".youtubei.googleapis.com") ||
            h == "www.googleapis.com"
    }

    fun arm(direct: OkHttpClient) {
        if (on || !starting.compareAndSet(false, true)) return
        Thread({
            try {
                if (reachable(direct)) return@Thread
                val upstream = fastest(direct) ?: return@Thread
                val port = listen(upstream)
                proxied = direct.newBuilder()
                    .proxy(javaProxy(upstream))
                    .build()
                val config = ProxyConfig.Builder()
                    .addProxyRule("http://127.0.0.1:$port")
                    .build()
                ProxyController.getInstance().setProxyOverride(
                    config,
                    Executors.newSingleThreadExecutor()
                ) { on = true }
                on = true
            } catch (_: Exception) {
            } finally {
                if (!on) starting.set(false)
            }
        }, "yt-proxy").apply { isDaemon = true }.start()
    }

    private fun reachable(direct: OkHttpClient): Boolean {
        return try {
            val probe = direct.newBuilder().callTimeout(4, TimeUnit.SECONDS).build()
            probe.newCall(Request.Builder().url("https://www.youtube.com/generate_204").build())
                .execute().use { it.code in 200..399 }
        } catch (_: Exception) {
            false
        }
    }

    private data class Upstream(val protocol: String, val host: String, val port: Int)

    private fun fastest(direct: OkHttpClient): Upstream? {
        val body = try {
            direct.newBuilder().callTimeout(12, TimeUnit.SECONDS).build()
                .newCall(Request.Builder().url(FEED).header("Accept", "application/json").build())
                .execute().use { it.body?.string().orEmpty() }
        } catch (_: Exception) {
            return null
        }
        val items = try {
            JSONObject(body).optJSONArray("items")
        } catch (_: Exception) {
            null
        } ?: return null
        var fallback: Upstream? = null
        for (i in 0 until items.length()) {
            val row = items.optJSONObject(i) ?: continue
            val protocol = row.optString("protocol").lowercase()
            val host = row.optString("host")
            val port = row.optInt("port")
            if (host.isBlank() || port !in 1..65535) continue
            if (protocol !in setOf("http", "https", "socks4", "socks5")) continue
            val up = Upstream(protocol, host, port)
            if (!tcpOpen(host, port)) continue
            if (protocol == "http" || protocol == "socks5") return up
            if (fallback == null) fallback = up
        }
        return fallback
    }

    private fun tcpOpen(host: String, port: Int): Boolean {
        return try {
            Socket().use { it.connect(InetSocketAddress(host, port), 2000) }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun javaProxy(up: Upstream): Proxy {
        val type = if (up.protocol.startsWith("socks")) Proxy.Type.SOCKS else Proxy.Type.HTTP
        return Proxy(type, InetSocketAddress(up.host, up.port))
    }

    private fun listen(up: Upstream): Int {
        val server = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        Thread({
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                Thread({
                    try {
                        handle(client, up)
                    } catch (_: Exception) {
                        try {
                            client.close()
                        } catch (_: Exception) {
                        }
                    }
                }, "yt-conn").apply { isDaemon = true }.start()
            }
        }, "yt-listen").apply { isDaemon = true }.start()
        return server.localPort
    }

    private fun handle(client: Socket, up: Upstream) {
        client.soTimeout = 20000
        val input = client.getInputStream()
        val header = readHeader(input)
        val request = header.substringBefore("\r\n")
        val bits = request.split(" ")
        if (bits.size < 2) {
            client.close()
            return
        }
        val hostPort = if (bits[0].equals("CONNECT", true)) {
            bits[1]
        } else {
            val url = bits[1]
            val rest = url.substringAfter("://")
            rest.substringBefore("/").ifBlank { rest }
        }
        val host = hostPort.substringBefore(":")
        val port = hostPort.substringAfter(":", if (bits[0].equals("CONNECT", true)) "443" else "80").toIntOrNull() ?: 443
        val remote = open(up, host, port)
        val out = client.getOutputStream()
        if (bits[0].equals("CONNECT", true)) {
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            out.flush()
            splice(client, remote)
        } else {
            remote.getOutputStream().write(header.toByteArray(Charsets.ISO_8859_1))
            remote.getOutputStream().flush()
            splice(client, remote)
        }
    }

    private fun open(up: Upstream, host: String, port: Int): Socket {
        if (!isYoutubeHost(host)) {
            return Socket().apply { connect(InetSocketAddress(host, port), 8000) }
        }
        return when (up.protocol) {
            "socks5" -> socks5(up, host, port)
            "socks4" -> socks4a(up, host, port)
            else -> httpConnect(up, host, port)
        }
    }

    private fun httpConnect(up: Upstream, host: String, port: Int): Socket {
        val raw = Socket()
        raw.connect(InetSocketAddress(up.host, up.port), 8000)
        val socket = if (up.protocol == "https") {
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(raw, up.host, up.port, true) as SSLSocket
            ssl.startHandshake()
            ssl
        } else {
            raw
        }
        val writer = socket.getOutputStream()
        writer.write("CONNECT $host:$port HTTP/1.1\r\nHost: $host:$port\r\n\r\n".toByteArray())
        writer.flush()
        val status = readHeader(socket.getInputStream())
        if (!status.startsWith("HTTP/1.1 200") && !status.startsWith("HTTP/1.0 200")) {
            socket.close()
            throw java.io.IOException(status.substringBefore("\r\n"))
        }
        return socket
    }

    private fun socks5(up: Upstream, host: String, port: Int): Socket {
        val socket = Socket()
        socket.connect(InetSocketAddress(up.host, up.port), 8000)
        val out = socket.getOutputStream()
        val inp = socket.getInputStream()
        out.write(byteArrayOf(5, 1, 0))
        out.flush()
        if (inp.read() != 5 || inp.read() != 0) {
            socket.close()
            throw java.io.IOException("socks5")
        }
        val name = host.toByteArray(Charsets.US_ASCII)
        out.write(byteArrayOf(5, 1, 0, 3, name.size.toByte()))
        out.write(name)
        out.write(byteArrayOf((port shr 8).toByte(), (port and 255).toByte()))
        out.flush()
        if (inp.read() != 5 || inp.read() != 0) {
            socket.close()
            throw java.io.IOException("socks5")
        }
        inp.read()
        when (inp.read()) {
            1 -> inp.skip(4)
            4 -> inp.skip(16)
            3 -> inp.skip(inp.read().toLong())
        }
        inp.skip(2)
        return socket
    }

    private fun socks4a(up: Upstream, host: String, port: Int): Socket {
        val socket = Socket()
        socket.connect(InetSocketAddress(up.host, up.port), 8000)
        val out = socket.getOutputStream()
        val name = host.toByteArray(Charsets.US_ASCII)
        out.write(byteArrayOf(4, 1, (port shr 8).toByte(), (port and 255).toByte(), 0, 0, 0, 1, 0))
        out.write(name)
        out.write(0)
        out.flush()
        val reply = ByteArray(8)
        var got = 0
        val inp = socket.getInputStream()
        while (got < 8) {
            val n = inp.read(reply, got, 8 - got)
            if (n < 0) break
            got += n
        }
        if (reply.getOrNull(1)?.toInt() != 90) {
            socket.close()
            throw java.io.IOException("socks4")
        }
        return socket
    }

    private fun splice(left: Socket, right: Socket) {
        val a = Thread { pump(left.getInputStream(), right.getOutputStream(), right) }
        val b = Thread { pump(right.getInputStream(), left.getOutputStream(), left) }
        a.isDaemon = true
        b.isDaemon = true
        a.start()
        b.start()
    }

    private fun pump(from: InputStream, to: OutputStream, peer: Socket) {
        try {
            from.copyTo(to)
            to.flush()
            peer.shutdownOutput()
        } catch (_: Exception) {
            try {
                peer.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun readHeader(input: InputStream): String {
        val buf = StringBuilder()
        var prev = 0
        while (buf.length < 16384) {
            val b = input.read()
            if (b < 0) break
            buf.append(b.toChar())
            if (prev == 13 && b == 10 && buf.endsWith("\r\n\r\n")) break
            prev = b
        }
        return buf.toString()
    }
}
