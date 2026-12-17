package org.adaptiveqpsk.receiver

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLDecoder
import java.util.Base64
import java.util.concurrent.Executors

/**
 * Loopback-only HLS proxy for the PMC public stream.
 * It binds explicitly to 127.0.0.1, never to 0.0.0.0 / the tablet's LAN address.
 */
class PmcLocalTvActivity : Activity() {
    private var server: PmcLoopbackServer? = null
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 28, 28, 28)
        }
        root.addView(TextView(this).apply {
            text = "PMC Local TV"
            textSize = 24f
        })
        status = TextView(this).apply {
            textSize = 16f
            text = "سرور محلی هنوز شروع نشده است."
            setPadding(0, 20, 0, 20)
        }
        root.addView(status)
        root.addView(Button(this).apply {
            text = "شروع سرور و باز کردن Chrome"
            setOnClickListener {
                try {
                    if (server == null) {
                        server = PmcLoopbackServer().also { it.start() }
                    }
                    status.text = "سرور فقط روی 127.0.0.1 فعال است.\nنشانی: http://127.0.0.1:8080"
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:8080"))
                    startActivity(intent)
                } catch (e: Exception) {
                    status.text = "شروع سرور ناموفق بود: ${e.message}"
                    Toast.makeText(this, "خطا در شروع سرور", Toast.LENGTH_LONG).show()
                }
            }
        })
        root.addView(Button(this).apply {
            text = "توقف سرور"
            setOnClickListener {
                server?.stop()
                server = null
                status.text = "سرور متوقف شد."
            }
        })
        root.addView(TextView(this).apply {
            text = "برای پخش زنده اینترنت لازم است. این نسخه تصویر را در صفحه با اندازهٔ نمایشی ۵۰×۲۸ پیکسل نشان می‌دهد؛ کُدک منبع H.264/AAC است و بازرمزگذاری به AAC تک‌کاناله انجام نمی‌دهد."
            textSize = 14f
            setPadding(0, 20, 0, 0)
        })
        setContentView(root)
    }

    override fun onDestroy() {
        server?.stop()
        server = null
        super.onDestroy()
    }
}

private class PmcLoopbackServer {
    private val executor = Executors.newCachedThreadPool()
    @Volatile private var running = false
    private var socket: ServerSocket? = null
    private val source = "https://pmchls.wns.live/hls/stream.m3u8"

    fun start() {
        if (running) return
        val s = ServerSocket(8080, 32, InetAddress.getByName("127.0.0.1"))
        socket = s
        running = true
        executor.execute {
            while (running) {
                try {
                    val client = s.accept()
                    executor.execute { handle(client) }
                } catch (_: Exception) {
                    if (running) { /* accept loop retries */ }
                }
            }
        }
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        executor.shutdownNow()
    }

    private fun handle(client: java.net.Socket) {
        client.use { c ->
            try {
                c.soTimeout = 20000
                val input = BufferedInputStream(c.getInputStream())
                val requestLine = input.readLineCompat()
                if (requestLine.isBlank()) return
                // Consume request headers.
                while (true) {
                    val line = input.readLineCompat()
                    if (line.isEmpty()) break
                }
                val path = requestLine.split(" ").getOrNull(1) ?: "/"
                val out = BufferedOutputStream(c.getOutputStream())
                if (path == "/" || path.startsWith("/index.html")) {
                    val page = playerPage().toByteArray(Charsets.UTF_8)
                    respond(out, 200, "text/html; charset=utf-8", page)
                } else if (path.startsWith("/proxy?u=")) {
                    val token = path.substringAfter("/proxy?u=").substringBefore("&")
                    val remote = String(Base64.getUrlDecoder().decode(URLDecoder.decode(token, "UTF-8")), Charsets.UTF_8)
                    proxy(remote, out)
                } else {
                    respond(out, 404, "text/plain", "Not found".toByteArray())
                }
            } catch (e: Exception) {
                try {
                    respond(BufferedOutputStream(c.getOutputStream()), 502, "text/plain; charset=utf-8",
                        ("Proxy error: " + (e.message ?: "unknown")).toByteArray())
                } catch (_: Exception) {}
            }
        }
    }

    private fun proxy(address: String, out: BufferedOutputStream) {
        require(address.startsWith("https://pmchls.wns.live/") ||
                address.startsWith("https://") && address.contains(".wns.live/")) {
            "Only the PMC WNS HLS host is allowed."
        }
        val connection = URL(address).openConnection().apply {
            connectTimeout = 12000
            readTimeout = 20000
            setRequestProperty("User-Agent", "Mozilla/5.0 Android PMC-Local-TV")
            setRequestProperty("Accept", "*/*")
        }
        connection.getInputStream().use { stream ->
            val contentType = connection.contentType ?: ""
            val isPlaylist = address.substringBefore("?").endsWith(".m3u8") ||
                    contentType.contains("mpegurl", ignoreCase = true)
            if (isPlaylist) {
                val manifest = stream.bufferedReader(Charsets.UTF_8).readText()
                val rewritten = rewriteManifest(manifest, address).toByteArray(Charsets.UTF_8)
                respond(out, 200, "application/vnd.apple.mpegurl", rewritten)
            } else {
                val length = connection.contentLengthLong
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: ${contentType.ifBlank { "application/octet-stream" }}\r\n" +
                    (if (length >= 0) "Content-Length: $length\r\n" else "") +
                    "Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                stream.copyTo(out, 64 * 1024)
                out.flush()
            }
        }
    }

    private fun rewriteManifest(text: String, manifestUrl: String): String {
        fun local(url: String): String {
            val absolute = URL(URL(manifestUrl), url).toString()
            val encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(absolute.toByteArray(Charsets.UTF_8))
            return "/proxy?u=$encoded"
        }
        return text.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> Regex("URI=\\\"([^\\\"]+)\\\"").replace(line) { m ->
                    "URI=\"${local(m.groupValues[1])}\""
                }
                else -> local(trimmed)
            }
        } + "\n"
    }

    private fun respond(out: BufferedOutputStream, code: Int, type: String, bytes: ByteArray) {
        val label = if (code == 200) "OK" else if (code == 404) "Not Found" else "Bad Gateway"
        out.write(("HTTP/1.1 $code $label\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\n" +
            "Access-Control-Allow-Origin: *\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
            .toByteArray(Charsets.ISO_8859_1))
        out.write(bytes)
        out.flush()
    }

    private fun playerPage() = """
<!doctype html><html lang="fa" dir="rtl"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>PMC Local TV</title>
<style>
body{font-family:sans-serif;background:#111;color:#fff;padding:18px}
video{width:50px;height:28px;background:#000;display:block;object-fit:fill}
button{padding:12px;margin:8px 0;font-size:16px}
small{color:#bbb}
</style></head><body>
<h3>PMC فارسی</h3>
<video id="v" controls playsinline></video>
<div><button id="play">پخش / تلاش دوباره</button></div>
<p id="s">در حال آماده‌سازی پخش…</p>
<small>تصویر در اندازهٔ نمایشی ۵۰×۲۸ پیکسل است. برای پخش، اینترنت لازم است.</small>
<script src="https://cdn.jsdelivr.net/npm/hls.js@1"></script>
<script>
const video=document.getElementById('v'), status=document.getElementById('s');
const source='/proxy?u='+btoaUrl('$source');
function btoaUrl(s){return btoa(unescape(encodeURIComponent(s))).replace(/=/g,'').replace(/\+/g,'-').replace(/\//g,'_');}
function start(){
 if(window.Hls && Hls.isSupported()){
  if(window.hls) window.hls.destroy();
  window.hls=new Hls({enableWorker:true});
  hls.loadSource(source); hls.attachMedia(video);
  hls.on(Hls.Events.MANIFEST_PARSED,()=>status.textContent='فهرست PMC دریافت شد؛ دکمهٔ پخش را بزنید.');
  hls.on(Hls.Events.ERROR,(e,d)=>{if(d.fatal)status.textContent='خطای پخش: '+d.type+' / '+d.details;});
 }else if(video.canPlayType('application/vnd.apple.mpegurl')){
  video.src=source; status.textContent='پخش HLS بومی مرورگر.';
 }else status.textContent='مرورگر HLS.js را پشتیبانی نمی‌کند.';
}
document.getElementById('play').onclick=()=>{if(!window.hls && !video.src)start();video.play().catch(()=>status.textContent='برای شروع، دوباره دکمهٔ پخش را بزنید.');};
start();
</script></body></html>
""".trimIndent()

    private fun java.io.InputStream.readLineCompat(): String {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val b = read()
            if (b < 0 || b == 10) break
            if (b != 13) bytes.write(b)
            if (bytes.size() > 8192) break
        }
        return bytes.toString("UTF-8")
    }
}
