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
    private val server = ServerSocket(0)
    private val token = UUID.randomUUID().toString().take(12)
    val url: String get() {
        val ip = NetworkInterface.getNetworkInterfaces().toList().sortedByDescending { it.name.startsWith("wlan") || it.name.startsWith("ap") }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress ?: "no-wifi"
        return "http://$ip:${server.localPort}/$token"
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
        if (parts[0] != token) return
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
        } else if (parts.size > 1) {
            val u = files[parts[1].toInt()]
            head("application/octet-stream", "Content-Disposition: attachment; filename*=UTF-8''${Uri.encode(name(u))}\r\n")
            app.contentResolver.openInputStream(u)!!.use { it.copyTo(out, 1 shl 20) }
        } else {
            head("text/html; charset=utf-8")
            val list = files.mapIndexed { i, u -> "<p><a href='/$token/$i'>${name(u).replace("<", "&lt;")}</a>" }.joinToString("")
            out.write(("<meta name=viewport content='width=device-width'><body style='font:18px sans-serif;background:#1d1428;color:#fff;padding:24px'><h1>Bridgebox</h1>$list" +
                "<h3>Send to this phone</h3><input type=file multiple onchange=\"(async()=>{for(const f of this.files){s.textContent='Sending '+f.name;" +
                "const r=await fetch('/$token?name='+encodeURIComponent(f.name),{method:'POST',body:f});s.textContent=r.ok?'Sent '+f.name:'Failed'}})()\"><p id=s></p>").toByteArray())
        }
    }
}
