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

/** state: 0 moving, 1 done, 2 failed. */
data class Note(val mine: Boolean, val text: String, val uri: String, val size: Long, val state: Int,
    val id: String = UUID.randomUUID().toString(), val time: Long = System.currentTimeMillis())
class Ask(val name: String) { val answer = ArrayBlockingQueue<Boolean>(1) }

/** Phone to phone, straight over Wi-Fi. A token agreed at pairing allows auto receive. */
object Peers {
    private const val PORT = 53319
    var changes by mutableIntStateOf(0)
    var ask by mutableStateOf<Ask?>(null)
    val progress = mutableStateMapOf<String, Float>()
    val timer = mutableStateMapOf<String, String>()
    val work = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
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
    fun history(peer: String): List<Note> = File(app.filesDir, "chat_$peer").takeIf { it.exists() }?.readLines()?.mapIndexedNotNull { i, line ->
        runCatching {
            val o = JSONObject(line)
            Note(o.getBoolean("m"), o.getString("t"), o.getString("u"), o.getLong("s"), o.optInt("st", if (o.optBoolean("ok", true)) 1 else 2),
                o.optString("id").ifEmpty { "old$i" }, o.optLong("at"))
        }.getOrNull()
    }.orEmpty().distinctBy { it.id }

    @Synchronized
    fun edit(peer: String, change: (List<Note>) -> List<Note>) {
        File(app.filesDir, "chat_$peer").writeText(change(history(peer)).joinToString("") { n ->
            JSONObject().put("m", n.mine).put("t", n.text).put("u", n.uri).put("s", n.size).put("st", n.state).put("id", n.id).put("at", n.time).toString() + "\n"
        })
        changes++
    }
    private fun log(peer: String, n: Note) = edit(peer) { it + n }
    private fun finish(peer: String, n: Note, ok: Boolean) {
        progress.remove(n.id)
        edit(peer) { l -> l.map { if (it.id == n.id) it.copy(state = if (ok) 1 else 2) else it } }
    }

    fun start(context: Context) {
        app = context.applicationContext
        if (started) return
        started = true
        thread(isDaemon = true) {
            val server = runCatching { ServerSocket().apply { receiveBufferSize = 2 * 1024 * 1024; bind(InetSocketAddress(PORT)) } }.getOrNull() ?: return@thread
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
        if (kind == "text") log(peer, Note(false, text, "", 0, 1))
        else {
            val safe = File(text).name
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safe)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Bridgebox")
            }
            val target = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Cannot save")
            val n = Note(false, safe, target.toString(), size, 0)
            log(peer, n)
            try {
                app.contentResolver.openOutputStream(target)!!.use { copy(input, it, size, n.id) }
            } catch (e: Exception) {
                app.contentResolver.delete(target, null, null)
                finish(peer, n, false)
                throw e
            }
            finish(peer, n, true)
        }
        out.writeBoolean(true)
    }

    private fun copy(from: InputStream, to: OutputStream, size: Long, note: String) {
        var shown = 0L
        val start = System.currentTimeMillis()
        val buf = ByteArray(1024 * 1024)
        var left = size
        while (left > 0) {
            val n = from.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) throw EOFException()
            to.write(buf, 0, n)
            left -= n
            val now = System.currentTimeMillis()
            if (now - shown > 150) { shown = now; progress[note] = 1f - left.toFloat() / size
                val secs = maxOf(now - start, 1) / 1000.0
                val speed = maxOf((size - left) / secs, 1.0)
                val eta = (left / speed).toLong()
                timer[note] = "%.1f MB/s · %d:%02d left".format(speed / 1048576, eta / 60, eta % 60)
            }
        }
    }

    private fun talk(host: String, token: String, kind: String, text: String, size: Long, body: InputStream?, note: String = ""): Boolean = Socket().use { s ->
        s.sendBufferSize = 2 * 1024 * 1024
        s.connect(InetSocketAddress(host, PORT), 5000)
        s.soTimeout = 70000
        val out = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
        listOf(id, name, token, kind, text).forEach(out::writeUTF)
        out.writeLong(size)
        body?.let { copy(it, out, size, note) }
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
        val n = Note(true, text.take(16000), "", 0, 0)
        log(peer, n)
        finish(peer, n, host != null && runCatching { talk(host, prefs.getString("t_$peer", "")!!, "text", n.text, 0, null) }.getOrDefault(false))
    }

    fun sendFile(peer: String, host: String?, uri: Uri) {
        var file = "file"
        var size = -1L
        runCatching {
            app.contentResolver.query(uri, null, null, null, null)!!.use {
                it.moveToFirst()
                file = it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                size = it.getLong(it.getColumnIndexOrThrow(OpenableColumns.SIZE))
            }
        }
        val n = Note(true, file, uri.toString(), size, 0)
        progress[n.id] = 0f
        log(peer, n)
        finish(peer, n, runCatching {
            app.contentResolver.openInputStream(uri)!!.use { talk(host!!, prefs.getString("t_$peer", "")!!, "file", file, size, it, n.id) }
        }.getOrDefault(false))
    }
}
