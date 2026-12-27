package com.bridgebox

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import org.json.JSONObject
import java.io.*
import java.net.*
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class Note(val mine: Boolean, val text: String, val uri: String, val size: Long, val ok: Boolean)
class Ask(val name: String) { val answer = ArrayBlockingQueue<Boolean>(1) }

/** Phone to phone, straight over Wi-Fi. A token agreed at pairing allows auto receive. */
object Peers {
    private const val PORT = 53319
    var changes by mutableIntStateOf(0)
    var ask by mutableStateOf<Ask?>(null)
    var progress by mutableStateOf<Float?>(null)
    private var started = false
    private lateinit var app: Context
    private val prefs get() = app.getSharedPreferences("peers", Context.MODE_PRIVATE)
    val id: String get() = prefs.getString("id", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("id", it).apply() }
    var name: String
        get() = prefs.getString("name", Build.MODEL)!!
        set(v) { prefs.edit().putString("name", v.take(40)).apply(); changes++ }

    fun paired() = prefs.all.keys.filter { it.startsWith("t_") }.map { it.drop(2) to prefs.getString("n_" + it.drop(2), "Phone")!! }
    fun isPaired(peer: String) = prefs.contains("t_$peer")
    fun forgetAll() { paired().forEach { prefs.edit().remove("t_${it.first}").remove("n_${it.first}").apply() }; changes++ }

    @Synchronized
    private fun log(peer: String, n: Note) {
        File(app.filesDir, "chat_$peer").appendText(JSONObject().put("m", n.mine).put("t", n.text).put("u", n.uri).put("s", n.size).put("ok", n.ok).toString() + "\n")
        changes++
    }
    fun history(peer: String): List<Note> = File(app.filesDir, "chat_$peer").takeIf { it.exists() }?.readLines()?.map {
        val o = JSONObject(it)
        Note(o.getBoolean("m"), o.getString("t"), o.getString("u"), o.getLong("s"), o.getBoolean("ok"))
    }.orEmpty()

    fun start(context: Context) {
        app = context.applicationContext
        if (started) return
        started = true
        thread(isDaemon = true) {
            val server = runCatching { ServerSocket(PORT) }.getOrNull() ?: return@thread
            while (true) { val s = server.accept(); thread { runCatching { s.use(::serve) } } }
        }
        thread(isDaemon = true) {
            while (true) {
                runCatching {
                    DatagramSocket().use { u ->
                        u.broadcast = true
                        val b = "BRIDGEBOX2|$PORT|${name.replace("|", " ")}|$id".toByteArray()
                        u.send(DatagramPacket(b, b.size, InetAddress.getByName("255.255.255.255"), 53318))
                    }
                }
                Thread.sleep(2000)
            }
        }
    }

    private fun serve(s: Socket) {
        s.soTimeout = 30000
        val input = DataInputStream(BufferedInputStream(s.getInputStream()))
        val out = DataOutputStream(s.getOutputStream())
        val peer = UUID.fromString(input.readUTF()).toString()
        val who = input.readUTF().take(40)
        val token = input.readUTF()
        val kind = input.readUTF()
        val text = input.readUTF()
        val size = input.readLong()
        if (kind == "pair") {
            val q = Ask(who)
            synchronized(this) { if (ask != null) return; ask = q }
            val yes = q.answer.poll(60, TimeUnit.SECONDS) == true
            ask = null
            if (yes) { prefs.edit().putString("t_$peer", token).putString("n_$peer", who).apply(); changes++ }
            out.writeBoolean(yes)
            return
        }
        if (prefs.getString("t_$peer", null) != token) { out.writeBoolean(false); return }
        if (kind == "text") log(peer, Note(false, text, "", 0, true))
        else {
            val safe = File(text).name
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safe)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Bridgebox")
            }
            val target = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Cannot save")
            try {
                app.contentResolver.openOutputStream(target)!!.use { copy(input, it, size) }
            } catch (e: Exception) {
                app.contentResolver.delete(target, null, null)
                throw e
            }
            log(peer, Note(false, safe, target.toString(), size, true))
        }
        out.writeBoolean(true)
    }

    private fun copy(from: InputStream, to: OutputStream, size: Long) {
        val buf = ByteArray(256 * 1024)
        var left = size
        while (left > 0) {
            val n = from.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) throw EOFException()
            to.write(buf, 0, n)
            left -= n
            progress = 1f - left.toFloat() / size
        }
        progress = null
    }

    private fun talk(host: String, token: String, kind: String, text: String, size: Long, body: InputStream?): Boolean = Socket().use { s ->
        s.connect(InetSocketAddress(host, PORT), 5000)
        s.soTimeout = 70000
        val out = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
        listOf(id, name, token, kind, text).forEach(out::writeUTF)
        out.writeLong(size)
        body?.let { copy(it, out, size) }
        out.flush()
        DataInputStream(s.getInputStream()).readBoolean()
    }

    fun pair(peer: String, who: String, host: String): Boolean {
        val token = UUID.randomUUID().toString()
        val yes = talk(host, token, "pair", "", 0, null)
        if (yes) { prefs.edit().putString("t_$peer", token).putString("n_$peer", who).apply(); changes++ }
        return yes
    }

    fun sendText(peer: String, host: String?, text: String) {
        val t = text.take(16000)
        val ok = host != null && runCatching { talk(host, prefs.getString("t_$peer", "")!!, "text", t, 0, null) }.getOrDefault(false)
        log(peer, Note(true, t, "", 0, ok))
    }

    fun sendFile(peer: String, host: String?, uri: Uri) {
        var file = "file"
        var size = -1L
        val ok = runCatching {
            app.contentResolver.query(uri, null, null, null, null)!!.use {
                it.moveToFirst()
                file = it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                size = it.getLong(it.getColumnIndexOrThrow(OpenableColumns.SIZE))
            }
            app.contentResolver.openInputStream(uri)!!.use { talk(host!!, prefs.getString("t_$peer", "")!!, "file", file, size, it) }
        }.getOrDefault(false)
        progress = null
        log(peer, Note(true, file, uri.toString(), size, ok))
    }
}
