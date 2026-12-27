package com.bridgebox

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
private fun DeviceCard(shape: Shape, title: String, sub: String, onClick: () -> Unit) =
    ElevatedCard(onClick, Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(shape).background(MaterialTheme.colorScheme.primary))
            Column(Modifier.padding(start = 16.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(sub, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
        }
    }

@Composable
fun Home(cookie: Shape, devices: Collection<Device>, status: String, shared: List<Uri>, onShared: () -> Unit, openLaptop: (Device) -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    var chat by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Peers.changes // redraw on new messages or pairing

    Peers.ask?.let { q ->
        AlertDialog(onDismissRequest = { q.answer.offer(false) }, title = { Text("Pair with ${q.name}?") },
            text = { Text("Paired devices send to you without asking again.") },
            confirmButton = { Button({ q.answer.offer(true) }) { Text("Accept") } },
            dismissButton = { TextButton({ q.answer.offer(false) }) { Text("Decline") } })
    }

    chat?.let { peer ->
        PhoneChat(peer, devices.firstOrNull { it.id == peer }?.host, shared, onShared) { chat = null }
        return
    }

    Scaffold(bottomBar = {
        NavigationBar {
            listOf("↓" to "Receive", "↑" to "Send", "⚙" to "Settings").forEachIndexed { i, (icon, label) ->
                NavigationBarItem(tab == i, { tab = i }, { Text(icon, style = MaterialTheme.typography.titleLarge) }, label = { Text(label) })
            }
        }
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 20.dp)) {
            item { Text("Bridgebox", Modifier.padding(vertical = 20.dp), style = MaterialTheme.typography.displaySmall) }
            when (tab) {
                0 -> {
                    item { Text("Visible as ${Peers.name}. Keep the app open to receive.") }
                    item { Text("Chats", Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleSmall) }
                    items(Peers.paired()) { (id, name) ->
                        val online = devices.any { it.id == id }
                        val last = Peers.history(id).lastOrNull()?.text ?: "No messages yet"
                        DeviceCard(cookie, name, (if (online) "Nearby · " else "Offline · ") + last) { chat = id }
                    }
                }
                1 -> {
                    item { Text(note.ifEmpty { status.ifEmpty { "Tap a device. Same Wi-Fi or hotspot." } }) }
                    if (devices.isEmpty()) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp)) }
                    items(devices.toList()) { d ->
                        val peer = d.id
                        DeviceCard(cookie, d.name, if (peer == null) "Laptop" else if (Peers.isPaired(peer)) "Paired phone" else "Tap to pair") {
                            if (peer == null) openLaptop(d)
                            else if (Peers.isPaired(peer)) chat = peer
                            else scope.launch {
                                note = "Press Accept on ${d.name}"
                                val yes = withContext(Dispatchers.IO) { runCatching { Peers.pair(peer, d.name, d.host) }.getOrDefault(false) }
                                note = if (yes) "" else "Not accepted"
                                if (yes) chat = peer
                            }
                        }
                    }
                }
                else -> item {
                    var name by remember { mutableStateOf(Peers.name) }
                    OutlinedTextField(name, { name = it; Peers.name = it }, Modifier.fillMaxWidth(), label = { Text("Device name") }, singleLine = true)
                    OutlinedButton({ Peers.forgetAll() }, Modifier.padding(top = 16.dp)) { Text("Forget paired phones") }
                    Text("Saved files: Downloads/Bridgebox. No internet, no cloud. Not encrypted yet.", Modifier.padding(top = 16.dp))
                }
            }
        }
    }
}

@Composable
private fun PhoneChat(peer: String, host: String?, shared: List<Uri>, onShared: () -> Unit, back: () -> Unit) {
    BackHandler(onBack = back)
    val context = LocalContext.current
    // Outlives this screen, so leaving the chat does not stop a transfer.
    val scope = remember { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    var text by remember { mutableStateOf("") }
    fun send(files: List<Uri>) = scope.launch { files.forEach { Peers.sendFile(peer, host, it) } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { send(it) }
    LaunchedEffect(shared) { if (shared.isNotEmpty()) { send(shared); onShared() } }
    val changes = Peers.changes
    val notes = remember(changes) { Peers.history(peer).asReversed() }
    val name = Peers.paired().firstOrNull { it.first == peer }?.second ?: "Phone"

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(back) { Text("←") }
            Column {
                Text(name, style = MaterialTheme.typography.titleLarge)
                Text(if (host != null) "Connected on Wi-Fi" else "Offline", style = MaterialTheme.typography.bodySmall)
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(notes) { n ->
                Box(Modifier.fillMaxWidth(), if (n.mine) Alignment.CenterEnd else Alignment.CenterStart) {
                    Card(Modifier.widthIn(max = 300.dp)) {
                        Column(Modifier.padding(14.dp)) {
                            Text(n.text)
                            if (!n.ok) TextButton({ if (n.uri.isEmpty()) scope.launch { Peers.sendText(peer, host, n.text) } else send(listOf(Uri.parse(n.uri))) }) { Text("Not sent · Retry") }
                            if (!n.mine && n.uri.isNotEmpty()) Button({
                                val uri = Uri.parse(n.uri)
                                val type = if (n.text.endsWith(".apk", true)) "application/vnd.android.package-archive" else context.contentResolver.getType(uri) ?: "*/*"
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                            }) { Text(if (n.text.endsWith(".apk", true)) "Install" else "Open") }
                        }
                    }
                }
            }
        }
        Peers.progress?.let { LinearProgressIndicator({ it }, Modifier.fillMaxWidth()) }
        Row(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            FilledTonalButton({ pick.launch(arrayOf("*/*")) }) { Text("+") }
            OutlinedTextField(text, { text = it }, Modifier.weight(1f), placeholder = { Text("Message") }, maxLines = 4)
            Button({ val t = text; text = ""; scope.launch { Peers.sendText(peer, host, t) } }, enabled = text.isNotBlank()) { Text("Send") }
        }
    }
}
