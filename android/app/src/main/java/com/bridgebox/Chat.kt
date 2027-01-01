package com.bridgebox

import android.content.Intent
import android.net.Uri
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.*
import kotlin.math.sin

@Composable
private fun Preview(uri: String) {
    val context = LocalContext.current
    val image by produceState<android.graphics.Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) { runCatching { context.contentResolver.loadThumbnail(Uri.parse(uri), Size(700, 700), null) }.getOrNull() }
    }
    image?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(18.dp)), contentScale = ContentScale.Crop) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhoneChat(peer: String, host: String?, shared: List<Uri>, onShared: () -> Unit, back: () -> Unit) {
    BackHandler(onBack = back)
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    var doomed by remember { mutableStateOf<Note?>(null) }
    var clear by remember { mutableStateOf(false) }
    fun send(files: List<Uri>) = Peers.work.launch { files.forEach { Peers.sendFile(peer, host, it) } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { send(it) }
    LaunchedEffect(shared) { if (shared.isNotEmpty()) { send(shared); onShared() } }
    val changes = Peers.changes
    val notes = remember(changes) { Peers.history(peer).asReversed() }
    val state = rememberLazyListState()
    val jump = rememberCoroutineScope()
    var unread by remember { mutableIntStateOf(0) }
    var count by remember { mutableIntStateOf(notes.size) }
    LaunchedEffect(notes.size) {
        val added = notes.size - count
        count = notes.size
        if (added > 0) { if (notes.first().mine || state.firstVisibleItemIndex <= added) state.animateScrollToItem(0) else unread += added }
    }
    LaunchedEffect(state.firstVisibleItemIndex) { if (state.firstVisibleItemIndex == 0) unread = 0 }
    val name = Peers.paired().firstOrNull { it.first == peer }?.second ?: "Phone"

    if (doomed != null || clear) AlertDialog(onDismissRequest = { doomed = null; clear = false },
        title = { Text(if (clear) "Clear this chat?" else "Delete for me?") }, text = { Text("Saved files stay on the phone.") },
        confirmButton = { Button({ if (clear) Peers.edit(peer) { emptyList() } else doomed?.let { d -> Peers.edit(peer) { l -> l.filter { it.id != d.id } } }; doomed = null; clear = false }) { Text("Delete") } },
        dismissButton = { TextButton({ doomed = null; clear = false }) { Text("Cancel") } })

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.Rounded.ArrowBack, "Back") }
            Box(Modifier.padding(end = 12.dp)) { MorphBadge(Icons.Rounded.PhoneAndroid, 48, Peers.progress.isNotEmpty()) }
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleLarge)
                Text(if (host != null) "Connected on Wi-Fi" else "Offline", style = MaterialTheme.typography.bodySmall)
            }
            IconButton({ clear = true }) { Icon(Icons.Rounded.DeleteSweep, "Clear chat") }
        }
        Box(Modifier.weight(1f)) {
        LazyColumn(Modifier.fillMaxSize(), state, reverseLayout = true, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(notes, key = { it.id }) { n ->
                val apk = n.text.endsWith(".apk", true)
                val progress = Peers.progress[n.id]
                fun open() {
                    if (n.uri.isEmpty()) return
                    val uri = Uri.parse(n.uri)
                    val type = if (apk) "application/vnd.android.package-archive" else context.contentResolver.getType(uri) ?: "*/*"
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                }
                Box(Modifier.fillMaxWidth(), if (n.mine) Alignment.CenterEnd else Alignment.CenterStart) {
                    Surface(shape = if (n.mine) RoundedCornerShape(24.dp, 24.dp, 6.dp, 24.dp) else RoundedCornerShape(24.dp, 24.dp, 24.dp, 6.dp), modifier = Modifier.animateItem().widthIn(max = 290.dp),
                        color = if (n.mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiaryContainer) {
                        Column(Modifier.combinedClickable(onClick = ::open, onLongClick = { doomed = n }).padding(12.dp)) {
                            if (n.uri.isNotEmpty()) {
                                Preview(n.uri)
                                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(if (apk) Icons.Rounded.Android else Icons.Rounded.InsertDriveFile, null, Modifier.padding(end = 8.dp))
                                    Text("${n.text}\n${"%.1f".format(n.size / 1048576.0)} MB")
                                }
                            } else Text(n.text)
                            if (progress != null) Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                MorphBadge(if (n.mine) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward, 40, true)
                                Surface(Modifier.padding(start = 10.dp).weight(1f), RoundedCornerShape(12.dp)) {
                                    LinearProgressIndicator({ progress }, Modifier.fillMaxWidth().padding(8.dp).height(10.dp))
                                }
                            }
                            if (apk && !n.mine && n.state == 1) Button(::open, Modifier.fillMaxWidth()) { Text("Install") }
                            val failed = n.state == 2 || (n.state == 0 && progress == null)
                            if (failed && n.mine) TextButton({
                                Peers.edit(peer) { l -> l.filter { it.id != n.id } }
                                if (n.uri.isEmpty()) Peers.work.launch { Peers.sendText(peer, host, n.text) } else send(listOf(Uri.parse(n.uri)))
                            }) { Text("Not sent · Retry") }
                            val state = if (progress != null) "${(progress * 100).toInt()}% · ${Peers.timer[n.id].orEmpty()} · " else if (failed) "Failed · " else if (n.mine) "✓ " else ""
                            Text(state + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(n.time)), Modifier.align(Alignment.End), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
        androidx.compose.animation.AnimatedVisibility(state.firstVisibleItemIndex > 0, Modifier.align(Alignment.BottomEnd).padding(8.dp), enter = scaleIn(), exit = scaleOut()) {
            BadgedBox(badge = { if (unread > 0) Badge { Text("$unread") } }) {
                SmallFloatingActionButton({ jump.launch { state.animateScrollToItem(0) } }) { Icon(Icons.Rounded.KeyboardArrowDown, "Newest message") }
            }
        }
        }
        Surface(Modifier.padding(vertical = 8.dp).fillMaxWidth(), shape = RoundedCornerShape(36.dp), color = MaterialTheme.colorScheme.primary) {
            Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ pick.launch(arrayOf("*/*")) }) { Icon(Icons.Rounded.AddCircle, "Attach file") }
                IconButton({ pick.launch(arrayOf("image/*", "video/*")) }) { Icon(Icons.Rounded.PhotoCamera, "Photos and videos") }
                TextField(text, { text = it }, Modifier.weight(1f), placeholder = { Text("Message") }, shape = RoundedCornerShape(28.dp), maxLines = 4,
                    colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                        focusedContainerColor = MaterialTheme.colorScheme.surface, unfocusedContainerColor = MaterialTheme.colorScheme.surface))
                AnimatedVisibility(text.isNotBlank(), enter = scaleIn(spring(Spring.DampingRatioMediumBouncy)) + expandHorizontally(), exit = scaleOut() + shrinkHorizontally()) {
                    IconButton({ val t = text; text = ""; Peers.work.launch { Peers.sendText(peer, host, t) } }) { Icon(Icons.Rounded.Send, "Send") }
                }
            }
        }
    }
}
