package com.bridgebox

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import kotlinx.coroutines.*

data class Device(val name: String, val base: String, val id: String? = null) {
    val host get() = base.substringAfter("//").substringBefore(":")
}

/** Calls [found] for each laptop announcement until cancelled. */
suspend fun discover(found: (Device) -> Unit) = withContext(Dispatchers.IO) {
    DatagramSocket(null).use { s ->
        s.reuseAddress = true
        s.bind(InetSocketAddress(53318))
        s.soTimeout = 1000
        val buf = ByteArray(256)
        while (isActive) {
            val p = DatagramPacket(buf, buf.size)
            try { s.receive(p) } catch (e: SocketTimeoutException) { continue }
            val parts = String(p.data, 0, p.length).split("|", limit = 4)
            val phone = parts.size == 4 && parts[0] == "BRIDGEBOX2"
            if (!phone && !(parts.size == 3 && parts[0] == "BRIDGEBOX1")) continue
            if (phone && parts[3] == Peers.id) continue
            val port = parts[1].toIntOrNull() ?: continue
            val d = Device(parts[2], "http://${p.address.hostAddress}:$port", if (phone) parts[3] else null)
            withContext(Dispatchers.Main) { found(d) }
        }
    }
}

/** Waits up to a minute for Accept on the laptop, then returns the chat link. */
suspend fun pair(d: Device, me: String): String = withContext(Dispatchers.IO) {
    val id = UUID.randomUUID().toString()
    repeat(60) {
        val c = URL("${d.base}/pair?id=$id&name=${URLEncoder.encode(me, "UTF-8")}").openConnection() as HttpURLConnection
        c.connectTimeout = 3000
        if (c.responseCode == 200) return@withContext "${d.base}/?k=" + c.inputStream.bufferedReader().readText()
        delay(1000)
    }
    error("Not accepted on the laptop")
}
