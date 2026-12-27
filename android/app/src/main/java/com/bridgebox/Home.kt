package com.bridgebox

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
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
private fun Badge(shape: Shape, icon: ImageVector, size: Int = 48, spin: Boolean = false) {
    val angle = if (spin && !Prefs.calm) rememberInfiniteTransition(label = "s").animateFloat(0f, 360f,
        infiniteRepeatable(tween(12000, easing = LinearEasing)), label = "a").value else 0f
    Box(Modifier.size(size.dp), Alignment.Center) {
        Box(Modifier.fillMaxSize().rotate(angle).clip(shape).background(MaterialTheme.colorScheme.primaryContainer))
        Icon(icon, null, Modifier.size((size / 2).dp), MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

@Composable
private fun DeviceCard(shape: Shape, icon: ImageVector, title: String, sub: String, onClick: () -> Unit) =
    ElevatedCard(onClick, Modifier.fillMaxWidth().padding(vertical = 6.dp), shape = RoundedCornerShape(28.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Badge(shape, icon)
            Column(Modifier.padding(start = 16.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(sub, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
        }
    }

@Composable
private fun Toggle(label: String, on: Boolean, set: (Boolean) -> Unit) =
    ListItem({ Text(label) }, trailingContent = { Switch(on, { set(it); Prefs.save() }) })

@Composable
private fun Choice(label: String, names: List<String>, picked: Int, pick: (Int) -> Unit) {
    Text(label, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleSmall)
    Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        names.forEachIndexed { i, n -> FilterChip(picked == i, { pick(i); Prefs.save() }, { Text(n) }) }
    }
}

@Composable
fun Home(cookie: Shape, devices: Collection<Device>, status: String, shared: List<Uri>, onShared: () -> Unit, openLaptop: (Device) -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    var chat by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(listOf<Uri>()) }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked = it }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Peers.changes // redraw on new messages or pairing

    chat?.let { peer ->
        PhoneChat(peer, devices.firstOrNull { it.id == peer }?.host, shared + picked, { picked = emptyList(); onShared() }) { chat = null }
        return
    }

    Scaffold(bottomBar = {
        NavigationBar {
            listOf(Icons.Rounded.Download to "Receive", Icons.Rounded.Send to "Send", Icons.Rounded.Settings to "Settings").forEachIndexed { i, (icon, label) ->
                NavigationBarItem(tab == i, { tab = i }, { Icon(icon, label) }, label = { Text(label) })
            }
        }
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 20.dp)) {
            item { Text("Bridgebox", Modifier.padding(vertical = 20.dp), style = MaterialTheme.typography.displaySmall) }
            when (tab) {
                0 -> {
                    item {
                        Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Badge(cookie, Icons.Rounded.Wifi, 180, spin = true)
                            Text(Peers.name, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.headlineMedium)
                            Text("Ready to receive. Keep the app open.")
                        }
                    }
                    item { Text("Chats", Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleSmall) }
                    items(Peers.paired()) { (id, name) ->
                        val online = devices.any { it.id == id }
                        val last = Peers.history(id).lastOrNull()?.text ?: "No messages yet"
                        DeviceCard(cookie, Icons.Rounded.PhoneAndroid, name, (if (online) "Nearby · " else "Offline · ") + last) { chat = id }
                    }
                }
                1 -> {
                    item { Text(note.ifEmpty { status.ifEmpty { "Tap a device. Same Wi-Fi or hotspot." } }) }
                    item {
                        Row(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                            listOf("File" to "*/*", "Media" to "image/*,video/*", "APK" to "application/vnd.android.package-archive").forEach { (label, type) ->
                                FilledTonalButton({ choose.launch(type.split(",").toTypedArray()) }) { Text(label) }
                            }
                        }
                        if (picked.isNotEmpty()) Text("${picked.size} selected. Tap a paired phone.")
                    }
                    if (devices.isEmpty()) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp)) }
                    items(devices.toList()) { d ->
                        val peer = d.id
                        DeviceCard(cookie, if (peer == null) Icons.Rounded.Laptop else Icons.Rounded.PhoneAndroid, d.name, if (peer == null) "Laptop" else if (Peers.isPaired(peer)) "Paired phone" else "Tap to pair") {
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
                    Choice("Theme", listOf("System", "Light", "Dark"), Prefs.theme) { Prefs.theme = it }
                    Choice("Color", listOf("Wallpaper", "Purple", "Green", "Blue"), Prefs.color) { Prefs.color = it }
                    Toggle("Reduce animations", Prefs.calm) { Prefs.calm = it }
                    Toggle("Auto-save files from laptop", Prefs.auto) { Prefs.auto = it }
                    Toggle("Auto update", Prefs.autoUpdate) { Prefs.autoUpdate = it }
                    ListItem({ Text("Check for update") }, supportingContent = { Text(Updater.status) }, trailingContent = {
                        FilledTonalButton({ CoroutineScope(Dispatchers.IO).launch { Updater.check(context.applicationContext) } }) { Text("Check") }
                    })
                    OutlinedButton({ Peers.forgetAll() }) { Text("Forget paired phones") }
                    Text("Files save to Downloads/Bridgebox. Not encrypted yet: use trusted Wi-Fi.", Modifier.padding(vertical = 16.dp))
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
            IconButton(back) { Icon(Icons.Rounded.ArrowBack, "Back") }
            Icon(Icons.Rounded.PhoneAndroid, null, Modifier.padding(end = 12.dp))
            Column {
                Text(name, style = MaterialTheme.typography.titleLarge)
                Text(if (host != null) "Connected on Wi-Fi" else "Offline", style = MaterialTheme.typography.bodySmall)
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(notes) { n ->
                Box(Modifier.fillMaxWidth(), if (n.mine) Alignment.CenterEnd else Alignment.CenterStart) {
                    Card(Modifier.widthIn(max = 300.dp), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(
                        if (n.mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.padding(14.dp)) {
                            if (n.uri.isNotEmpty()) Icon(Icons.Rounded.InsertDriveFile, null)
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
            FilledTonalIconButton({ pick.launch(arrayOf("*/*")) }) { Icon(Icons.Rounded.Add, "Attach") }
            OutlinedTextField(text, { text = it }, Modifier.weight(1f), placeholder = { Text("Message") }, shape = RoundedCornerShape(28.dp), maxLines = 4)
            FilledIconButton({ val t = text; text = ""; scope.launch { Peers.sendText(peer, host, t) } }, enabled = text.isNotBlank()) { Icon(Icons.Rounded.Send, "Send") }
        }
    }
}
