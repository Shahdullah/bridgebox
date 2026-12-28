package com.bridgebox

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import org.json.JSONArray
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

data class Msg(val file: Boolean, val mine: Boolean, val body: String, val size: Long, val time: Long = 0) {
    val name get() = if (file) body.split("-", limit = 3).last() else body
}

/** Talks to the Bridgebox program using the "Phone" link it prints. All calls block. */
class Laptop(link: String) {
    private val uri = Uri.parse(link.trim())
    private val base = "${uri.scheme}://${uri.encodedAuthority}"
    private val key = uri.getQueryParameter("k").orEmpty()

    private fun open(path: String, extra: String = "") =
        (URL("$base$path?k=${Uri.encode(key)}&from=phone$extra").openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 30000
        }

    private fun HttpURLConnection.ok() = check(responseCode == 200) { "Laptop said $responseCode" }

    fun messages(): List<Msg> {
        val c = open("/messages").apply { ok() }
        val a = JSONArray(c.inputStream.bufferedReader().use { it.readText() })
        return List(a.length()) { i ->
            val o = a.getJSONObject(i)
            Msg(o.getBoolean("file"), o.getString("from") == "phone", o.getString("body"), o.getLong("size"), it.getLong("time"))
        }
    }

    fun delete(m: Msg) {
        val c = open("/delete", "&name=${Uri.encode(m.body)}&time=${m.time}")
        c.requestMethod = "POST"
        c.ok()
    }

    fun sendText(text: String) {
        val bytes = text.toByteArray()
        val c = open("/text")
        c.doOutput = true
        c.setFixedLengthStreamingMode(bytes.size)
        c.outputStream.use { it.write(bytes) }
        c.ok()
    }

    fun sendFile(context: Context, file: Uri) {
        var name = "file"
        var size = -1L
        context.contentResolver.query(file, null, null, null, null)?.use {
            if (it.moveToFirst()) {
                name = it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) ?: name
                val s = it.getColumnIndexOrThrow(OpenableColumns.SIZE)
                if (!it.isNull(s)) size = it.getLong(s)
            }
        }
        check(size >= 0) { "Unknown file size" }
        val input: InputStream = context.contentResolver.openInputStream(file) ?: error("Cannot read file")
        input.use { source ->
            val c = open("/upload", "&name=${Uri.encode(name)}")
            c.doOutput = true
            c.setFixedLengthStreamingMode(size)
            c.outputStream.use { source.copyTo(it, 64 * 1024) }
            c.ok()
        }
    }

    /** APKs open the Android installer. Other files are saved in Downloads. */
    fun receive(context: Context, m: Msg): String {
        val c = open("/file", "&name=${Uri.encode(m.body)}").apply { ok() }
        val safe = File(m.name).name
        if (safe.endsWith(".apk", true)) {
            val dir = File(context.cacheDir, "apks").apply { deleteRecursively(); mkdirs() }
            val apk = File(dir, safe)
            c.inputStream.use { input -> apk.outputStream().use { input.copyTo(it) } }
            check(apk.length() == m.size) { "Download incomplete" }
            val shared = FileProvider.getUriForFile(context, "com.bridgebox.files", apk)
            context.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(shared, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return "Opening installer"
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, safe)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val resolver = context.contentResolver
        val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Cannot save")
        try {
            var copied = 0L
            c.inputStream.use { input -> resolver.openOutputStream(target)!!.use { copied = input.copyTo(it) } }
            check(copied == m.size) { "Download incomplete" }
        } catch (e: Exception) {
            resolver.delete(target, null, null)
            throw e
        }
        return "Saved to Downloads"
    }
}
