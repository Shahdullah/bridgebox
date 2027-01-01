package com.bridgebox

import androidx.compose.foundation.combinedClickable
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlin.math.*

private val Cookie = GenericShape { size, _ ->
    for (i in 0 until 180) {
        val t = i * PI / 90
        val r = (1 + 0.08 * cos(9 * t)) / 1.08
        val x = (size.width / 2 * (1 + r * sin(t))).toFloat()
        val y = (size.height / 2 * (1 - r * cos(t))).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

class MainActivity : ComponentActivity() {
    private var shared by mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Peers.start(this)
        Prefs.load(this)
        startForegroundService(Intent(this, Keep::class.java))
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        if (savedInstanceState == null && Prefs.autoUpdate) kotlin.concurrent.thread { Updater.check(applicationContext) }
        if (savedInstanceState == null) shared = intent
        setContent {
            Theme {
                Surface(Modifier.fillMaxSize()) { App() }
                if (Updater.page) UpdatePage()
                Peers.ask?.let { q ->
                    AlertDialog(onDismissRequest = { q.answer.offer(false) }, title = { Text("Pair with ${q.name}?") },
                        text = { Text("Paired devices send to you without asking again.") },
                        confirmButton = { Button({ q.answer.offer(true) }) { Text("Accept") } },
                        dismissButton = { TextButton({ q.answer.offer(false) }) { Text("Decline") } })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shared = intent
    }

    @Suppress("DEPRECATION")
    private fun sharedFiles(i: Intent): List<Uri> = when (i.action) {
        Intent.ACTION_SEND -> listOfNotNull(i.getParcelableExtra(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        else -> emptyList()
    }

    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    @Composable
    private fun App() {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val prefs = remember { context.getSharedPreferences("bridgebox", MODE_PRIVATE) }
        var link by remember { mutableStateOf(prefs.getString("link", "")!!) }
        var peer by remember { mutableStateOf(prefs.getString("peer", "Laptop")!!) }
        val devices = remember { mutableStateMapOf<String, Device>() }
        var waiting by remember { mutableStateOf("") }
        var text by remember { mutableStateOf("") }
        var search by remember { mutableStateOf("") }
        var status by remember { mutableStateOf("Connecting…") }
        var busy by remember { mutableStateOf(false) }
        var messages by remember { mutableStateOf(listOf<Msg>()) }
        val list = rememberLazyListState()
        val snack = remember { SnackbarHostState() }

        fun run(work: suspend (Laptop) -> String?) = scope.launch {
            busy = true
            try {
                val note = withContext(Dispatchers.IO) { work(Laptop(link)) }
                if (note != null) snack.showSnackbar(note)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                snack.showSnackbar("Failed: ${e.message}")
            } finally {
                busy = false
            }
        }

        var doomed by remember { mutableStateOf<Msg?>(null) }
        doomed?.let { m ->
            AlertDialog(onDismissRequest = { doomed = null }, title = { Text("Delete this message?") }, text = { Text(m.name) },
                confirmButton = { Button({ doomed = null; run { it.delete(m); null } }) { Text("Delete") } },
                dismissButton = { TextButton({ doomed = null }) { Text("Cancel") } })
        }

        if (link.isEmpty()) {
            LaunchedEffect(Unit) {
                val wifi = context.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
                val lock = wifi.createMulticastLock("bridgebox").apply { acquire() }
                try { discover { devices[it.name] = it } }
                catch (e: java.io.IOException) { waiting = "Search failed: ${e.message}" }
                finally { lock.release() }
            }
            fun open(name: String, chat: String) {
                peer = name
                link = chat
                prefs.edit().putString("link", chat).putString("peer", name).putString("key_$name", chat.substringAfter("?k=")).apply()
            }
            Home(Cookie, devices.values, waiting, shared?.let(::sharedFiles).orEmpty(), { shared = null }) { d ->
                val key = prefs.getString("key_${d.name}", null)
                if (key != null) open(d.name, "${d.base}/?k=$key") else scope.launch {
                    waiting = "Press Accept on ${d.name}"
                    try { open(d.name, pair(d, Build.MODEL)); waiting = "" }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { waiting = "Failed: ${e.message}" }
                }
            }
            return
        }

        LaunchedEffect(link) {
            var seen: Set<String>? = null
            while (true) {
                try {
                    messages = withContext(Dispatchers.IO) { Laptop(link).messages() }
                    status = "Connected"
                    val incoming = messages.filter { it.file && !it.mine }
                    val fresh = seen?.let { old -> incoming.filter { it.body !in old } }.orEmpty()
                    seen = incoming.map { it.body }.toSet()
                    if (Prefs.auto) fresh.forEach { f -> run { it.receive(context, f) } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    status = "Offline. Check the laptop and Wi-Fi"
                }
                delay(1500)
            }
        }
        LaunchedEffect(shared) {
            val i = shared ?: return@LaunchedEffect
            val files = sharedFiles(i)
            val words = if (files.isEmpty() && i.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT) else null
            shared = null
            if (files.isNotEmpty() || words != null) run { laptop ->
                files.forEach { laptop.sendFile(context, it) }
                words?.let(laptop::sendText)
                "Sent"
            }
        }
        LaunchedEffect(messages.size) { if (messages.isNotEmpty()) list.animateScrollToItem(messages.lastIndex) }

        val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) run { laptop -> uris.forEach { laptop.sendFile(context, it) }; "Sent" }
        }
        val spin by rememberInfiniteTransition(label = "spin").animateFloat(
            0f, 360f, infiniteRepeatable(tween(4000, easing = LinearEasing)), label = "angle",
        )

        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).rotate(if (busy) spin else 0f).clip(Cookie).background(MaterialTheme.colorScheme.primary))
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(peer, style = MaterialTheme.typography.titleLarge)
                        Text(status, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton({ prefs.edit().remove("link").apply(); link = ""; messages = emptyList() }) { Text("Devices") }
                }
                OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text("Search") }, shape = RoundedCornerShape(28.dp))
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 12.dp)) {
                    items(messages.filter { it.name.contains(search, true) }) { m ->
                        Box(Modifier.fillMaxWidth(), if (m.mine) Alignment.CenterEnd else Alignment.CenterStart) {
                            Surface(
                                shape = RoundedCornerShape(24.dp),
                                color = if (m.mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.widthIn(max = 300.dp),
                            ) {
                                Column(Modifier.combinedClickable(onClick = {}, onLongClick = { doomed = m }).padding(16.dp)) {
                                    Text(m.name)
                                    if (m.file) {
                                        Text("${"%.1f".format(m.size / 1048576.0)} MB", style = MaterialTheme.typography.bodySmall)
                                        Button({ run { it.receive(context, m) } }, enabled = !busy) {
                                            Text(if (m.name.endsWith(".apk", true)) "Install" else "Save")
                                        }
                                    }
                                    Text(java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(m.time * 1000)),
                                        Modifier.align(Alignment.End), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
                Row(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    FilledTonalButton({ pick.launch(arrayOf("*/*")) }, enabled = !busy) { Text("+") }
                    OutlinedTextField(text, { text = it }, Modifier.weight(1f), placeholder = { Text("Message") },
                        shape = RoundedCornerShape(28.dp), maxLines = 4)
                    Button(
                        onClick = {
                            val words = text
                            run { it.sendText(words); withContext(Dispatchers.Main) { if (text == words) text = "" }; null }
                        },
                        enabled = !busy && text.isNotBlank(),
                    ) { Text("Send") }
                }
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 80.dp))
        }
    }
}
