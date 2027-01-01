package com.bridgebox

import android.content.Intent
import android.net.Uri
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.DocumentsContract
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.core.content.FileProvider
import java.io.File
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.shape.CircleShape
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
private fun Badge(shape: Shape, icon: ImageVector, size: Int = 48, spin: Boolean = false) = MorphBadge(icon, size, spin)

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
    Surface(Modifier.fillMaxWidth().padding(top = 4.dp), RoundedCornerShape(24.dp), MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(on, { set(it); Prefs.save() }, thumbContent = { if (on) Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) })
        }
    }

@Composable
private fun Choice(label: String, names: List<String>, picked: Int, pick: (Int) -> Unit) {
    Text(label, Modifier.padding(start = 8.dp, top = 20.dp, bottom = 8.dp), MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
    Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp)) {
        names.forEachIndexed { i, n ->
            val corner by animateDpAsState(if (picked == i) 26.dp else 10.dp, spring(Spring.DampingRatioMediumBouncy), label = "c")
            Surface({ pick(i); Prefs.save() }, shape = RoundedCornerShape(corner.coerceAtLeast(0.dp)),
                color = if (picked == i) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh) {
                Text(n, Modifier.padding(horizontal = 20.dp, vertical = 14.dp), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun Top(title: String, back: () -> Unit) {
    BackHandler(onBack = back)
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(back) { Icon(Icons.Rounded.ArrowBack, "Back") }
        Text(title, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun LinkPage(files: List<Uri>, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val server = remember { LinkServer(context, files) }
    val clip = LocalClipboardManager.current
    DisposableEffect(Unit) { onDispose { server.stop() } }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
        Top(if (files.isEmpty()) "Receive via link" else "Share via link", close)
        Text("Open this link in your browser:", Modifier.padding(vertical = 16.dp))
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(server.url, Modifier.weight(1f))
                IconButton({ clip.setText(AnnotatedString(server.url)) }) { Icon(Icons.Rounded.ContentCopy, "Copy") }
            }
        }
        Toggle("Automatically accept requests", Prefs.linkAccept) { Prefs.linkAccept = it }
        Toggle("Require PIN", Prefs.linkPin) { Prefs.linkPin = it }
        if (Prefs.linkPin) Text("PIN: ${server.pin}", Modifier.padding(16.dp), style = MaterialTheme.typography.headlineMedium)
    }
}

/** All files inside a picked folder. */
private fun folderFiles(c: Context, tree: Uri, id: String = DocumentsContract.getTreeDocumentId(tree)): List<Uri> {
    val out = mutableListOf<Uri>()
    val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_MIME_TYPE)
    c.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), cols, null, null, null)?.use {
        while (it.moveToNext() && out.size < 500) {
            if (it.getString(1) == DocumentsContract.Document.MIME_TYPE_DIR) out += folderFiles(c, tree, it.getString(0))
            else out += DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0))
        }
    }
    return out
}

@Composable
private fun AppPicker(close: () -> Unit, picked: (Uri) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pm = context.packageManager
    val apps = remember { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { it.activityInfo.applicationInfo }.distinctBy { it.packageName }.map { pm.getApplicationLabel(it).toString() to it }.sortedBy { it.first.lowercase() } }
    AlertDialog(close, confirmButton = { TextButton(close) { Text("Cancel") } }, title = { Text("Apps") }, text = {
        LazyColumn {
            items(apps) { (label, info) ->
                ListItem({ Text(label) }, Modifier.clickable {
                    scope.launch {
                        val file = withContext(Dispatchers.IO) { File(info.sourceDir).copyTo(File(context.cacheDir, "apks/" + label.replace('/', '_') + ".apk"), true) }
                        picked(FileProvider.getUriForFile(context, "com.bridgebox.files", file))
                        close()
                    }
                })
            }
        }
    })
}

@Composable
private fun InfoPage(history: Boolean, close: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
        Top(if (history) "History" else "Info", close)
        if (history) LazyColumn {
            items(Peers.paired().flatMap { p -> Peers.history(p.first).filter { it.uri.isNotEmpty() }.map { p.second to it } }.sortedByDescending { it.second.time }) { (who, n) ->
                ListItem({ Text(n.text) }, supportingContent = { Text((if (n.mine) "To " else "From ") + who + " · " + java.text.DateFormat.getDateTimeInstance(3, 3).format(java.util.Date(n.time))) })
            }
        } else listOf("Device name" to Peers.name, "Device type" to "Phone (Android ${Build.VERSION.RELEASE})", "Server" to "Running on Wi-Fi",
            "Ports" to "53319 transfer, 53320 link, 53318 discovery", "Encryption" to "Not yet", "Source" to "github.com/Shahdullah/bridgebox")
            .forEach { (a, b) -> ListItem({ Text(a) }, supportingContent = { Text(b) }) }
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
    var linked by remember { mutableStateOf<List<Uri>?>(null) }
    linked?.let { LinkPage(it) { linked = null }; return }
    var info by remember { mutableStateOf<Boolean?>(null) }
    info?.let { InfoPage(it) { info = null }; return }
    var typing by remember { mutableStateOf(false) }
    var words by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf(false) }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) scope.launch { picked = withContext(Dispatchers.IO) { folderFiles(context, tree) } }
    }
    if (apps) AppPicker({ apps = false }) { picked = listOf(it) }
    if (typing) AlertDialog({ typing = false }, title = { Text("Text") }, text = { OutlinedTextField(words, { words = it }) },
        confirmButton = { Button({ typing = false }) { Text("Done") } })
    Peers.changes // redraw on new messages or pairing

    chat?.let { peer ->
        PhoneChat(peer, devices.firstOrNull { it.id == peer }?.host, shared + picked, { picked = emptyList(); onShared() }) { chat = null }
        return
    }

    Scaffold(bottomBar = {
        // Floating expressive dock.
        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp), Alignment.Center) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 6.dp) {
                Row(Modifier.padding(8.dp).animateContentSize(spring(Spring.DampingRatioMediumBouncy)), Arrangement.spacedBy(4.dp)) {
                    listOf(Icons.Rounded.Wifi to "Receive", Icons.Rounded.Send to "Send", Icons.Rounded.Settings to "Settings").forEachIndexed { i, (icon, label) ->
                        val on = tab == i
                        Surface({ tab = i }, shape = CircleShape, color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Row(Modifier.height(52.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(icon, label)
                                if (on) Text(label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        }
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 20.dp)) {
            item {
                Row(Modifier.padding(vertical = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Bridgebox", Modifier.weight(1f), style = MaterialTheme.typography.displaySmall)
                    IconButton({ info = true }) { Icon(Icons.Rounded.History, "History") }
                    IconButton({ info = false }) { Icon(Icons.Rounded.Info, "Info") }
                }
            }
            when (tab) {
                0 -> {
                    item {
                        Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Badge(cookie, Icons.Rounded.Wifi, 180, spin = true)
                            Text(Peers.name, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.headlineMedium)
                            Text("Ready to receive")
                            FilledTonalButton({ linked = emptyList() }, Modifier.padding(top = 12.dp)) { Text("Receive via link") }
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
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                            listOf<Triple<ImageVector, String, () -> Unit>>(
                                Triple(Icons.Rounded.InsertDriveFile, "File", { choose.launch(arrayOf("*/*")) }),
                                Triple(Icons.Rounded.Image, "Media", { choose.launch(arrayOf("image/*", "video/*")) }),
                                Triple(Icons.Rounded.Notes, "Text", { typing = true }),
                                Triple(Icons.Rounded.Folder, "Folder", { folder.launch(null) }),
                                Triple(Icons.Rounded.Apps, "App", { apps = true }),
                            ).forEach { (icon, label, run) ->
                                Surface(run, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                                    Column(Modifier.size(88.dp), Arrangement.Center, Alignment.CenterHorizontally) { Icon(icon, null); Text(label) }
                                }
                            }
                        }
                        if (picked.isNotEmpty()) FilledTonalButton({ linked = picked }) { Text("Share by link") }
                        if (picked.isNotEmpty()) Text("${picked.size} selected. Tap a paired phone.")
                    }
                    if (devices.isEmpty()) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp)) }
                    items(devices.toList()) { d ->
                        val peer = d.id
                        DeviceCard(cookie, if (peer == null) Icons.Rounded.Laptop else Icons.Rounded.PhoneAndroid, d.name, if (peer == null) "Laptop" else if (Peers.isPaired(peer)) "Paired phone" else "Tap to pair") {
                            if (peer == null) openLaptop(d)
                            else if (Peers.isPaired(peer)) { if (words.isNotBlank()) { val t = words; words = ""; Peers.work.launch { Peers.sendText(peer, d.host, t) } }; chat = peer }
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
                    Choice("Color", listOf("Wallpaper", "Purple", "Coral", "Orange", "Lime"), Prefs.color) { Prefs.color = it }
                    Toggle("Reduce animations", Prefs.calm) { Prefs.calm = it }
                    Toggle("Auto-save files from laptop", Prefs.auto) { Prefs.auto = it }
                    Toggle("Auto update", Prefs.autoUpdate) { Prefs.autoUpdate = it }
                    Toggle("Receive in background (uses battery)", Prefs.background) {
                        Prefs.background = it
                        if (it) context.startForegroundService(Intent(context, Keep::class.java)) else context.stopService(Intent(context, Keep::class.java))
                    }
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

