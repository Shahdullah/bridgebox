package com.bridgebox

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File
import java.net.*
import java.util.UUID
import kotlin.concurrent.thread

/** "Link" mode: any browser on the Wi-Fi can take the chosen files or give files. Runs only while the dialog is open. */
class LinkServer(private val app: Context, private val files: List<Uri>) {
    private val server = runCatching { ServerSocket(53320) }.getOrElse { ServerSocket(0) }
    val pin = (100000 + java.security.SecureRandom().nextInt(900000)).toString()
    private val allowed = java.util.Collections.synchronizedSet(HashSet<String>())
    private var wrong = 0
    val url: String get() {
        val ip = NetworkInterface.getNetworkInterfaces().toList().sortedByDescending { it.name.startsWith("wlan") || it.name.startsWith("ap") }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress ?: "no-wifi"
        return "http://$ip:${server.localPort}"
    }

    init { thread { while (!server.isClosed) runCatching { val s = server.accept(); thread { runCatching { s.use(::serve) } } } } }
    fun stop() = runCatching { server.close() }

    private fun name(u: Uri) = app.contentResolver.query(u, null, null, null, null)?.use {
        it.moveToFirst(); it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
    } ?: "file"

    private fun serve(s: Socket) {
        s.soTimeout = 30000
        val input = s.getInputStream().buffered()
        fun line() = buildString { while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code && length < 4000) append(c.toChar()) } }
        val (method, path) = line().split(" ").let { it[0] to it.getOrElse(1) { "" } }
        var length = 0L
        while (true) { val h = line(); if (h.isEmpty()) break; if (h.startsWith("content-length:", true)) length = h.substringAfter(":").trim().toLong() }
        val out = s.getOutputStream()
        fun head(type: String, extra: String = "") = out.write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nConnection: close\r\n$extra\r\n".toByteArray())
        val parts = path.substringBefore("?").trim('/').split("/")
        val who = s.inetAddress.hostAddress ?: return
        fun page(body: String) {
            head("text/html; charset=utf-8")
            out.write(("<meta name=viewport content='width=device-width'><style>body{font:18px system-ui;background:#141218;color:#e6e0e9;text-align:center;padding:32px}" +
                "a,.b,button{display:block;margin:12px auto;max-width:420px;padding:20px;border:0;border-radius:28px;background:#d0bcff;color:#381e72;font:700 18px system-ui;text-decoration:none}</style><h1>Bridgebox</h1>$body").toByteArray())
        }
        if (Prefs.linkPin && path.substringAfter("pin=", "").substringBefore("&") != pin && who !in allowed) {
            if (wrong > 20) return
            if ("pin=" in path) wrong++
            return page("<form><input name=pin inputmode=numeric placeholder=PIN style='font-size:24px;padding:12px'><button>Open</button></form>")
        }
        if (who !in allowed && !Prefs.linkAccept) {
            val q = Ask(who)
            synchronized(Peers) { if (Peers.ask != null) return page("Busy. Reload."); Peers.ask = q }
            val yes = q.answer.poll(25, java.util.concurrent.TimeUnit.SECONDS) == true
            Peers.ask = null
            if (!yes) return page("Not accepted. Reload to ask again.")
        }
        allowed.add(who)
        if (method == "POST") {
            val file = File(Uri.decode(path.substringAfter("?name=", "file"))).name
            val target = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, file)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Bridgebox")
            }) ?: return
            var left = length
            try {
                app.contentResolver.openOutputStream(target)!!.use { o ->
                    val buf = ByteArray(1 shl 20)
                    while (left > 0) { val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt()); if (n < 0) break; o.write(buf, 0, n); left -= n }
                }
            } finally { if (left > 0) app.contentResolver.delete(target, null, null) }
            if (left == 0L) head("text/plain")
        } else if (parts[0].toIntOrNull() != null) {
            val u = files.getOrNull(parts[0].toIntOrNull() ?: -1) ?: return
            head("application/octet-stream", "Content-Disposition: attachment; filename*=UTF-8''${Uri.encode(name(u))}\r\n")
            app.contentResolver.openInputStream(u)!!.use { it.copyTo(out, 1 shl 20) }
        } else {
            val list = files.mapIndexed { i, u -> "<a href='/$i'>${name(u).replace("<", "&lt;")}</a>" }.joinToString("")
            page("$list<label class=b>Upload<input type=file multiple hidden onchange=\"(async()=>{for(const f of this.files){s.textContent='Sending '+f.name;" +
                "const r=await fetch('/?name='+encodeURIComponent(f.name),{method:'POST',body:f});s.textContent=r.ok?'Sent '+f.name:'Failed'}})()\"></label><p id=s>Place items to share.</p>")
        }
    }
}
