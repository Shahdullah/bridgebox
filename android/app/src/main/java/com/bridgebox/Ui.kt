package com.bridgebox

import android.app.PendingIntent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.content.*
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import org.json.JSONObject
import java.net.URL

object Prefs {
    private lateinit var p: SharedPreferences
    var theme by mutableIntStateOf(0)
    var color by mutableIntStateOf(0)
    var calm by mutableStateOf(false)
    var auto by mutableStateOf(true)
    var background by mutableStateOf(true)
    var linkAccept by mutableStateOf(false)
    var linkPin by mutableStateOf(false)
    var autoUpdate by mutableStateOf(true)
    fun load(c: Context) {
        p = c.getSharedPreferences("ui", 0)
        theme = p.getInt("theme", 0); color = p.getInt("color", 0)
        calm = p.getBoolean("calm", false); auto = p.getBoolean("auto", true); background = p.getBoolean("bg", true); linkAccept = p.getBoolean("la", false); linkPin = p.getBoolean("lp", false); autoUpdate = p.getBoolean("update", true)
    }
    fun save() = p.edit().putInt("theme", theme).putInt("color", color).putBoolean("calm", calm)
        .putBoolean("auto", auto).putBoolean("bg", background).putBoolean("la", linkAccept).putBoolean("lp", linkPin).putBoolean("update", autoUpdate).apply()
}

/** Vivid schemes: accent, second accent, dark background. */
private val palettes = listOf(
    Triple(0xFFD0BCFF, 0xFFB5FF9B, 0xFF1D1428), Triple(0xFFD0BCFF, 0xFFB5FF9B, 0xFF1D1428),
    Triple(0xFFFF8A75, 0xFFE0A3FF, 0xFF2A1210), Triple(0xFFFF9326, 0xFFFFD23E, 0xFF2B1400), Triple(0xFFC6F432, 0xFFFFF36B, 0xFF1A2000),
)

@Composable
fun Theme(content: @Composable () -> Unit) {
    val c = LocalContext.current
    val dark = if (Prefs.theme == 0) isSystemInDarkTheme() else Prefs.theme == 2
    val (a, b, bg) = palettes[Prefs.color.coerceIn(0, 4)].let { Triple(Color(it.first), Color(it.second), Color(it.third)) }
    val black = Color(0xFF14101A)
    val scheme = if (Prefs.color == 0 && Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(c) else dynamicLightColorScheme(c)
    } else if (dark) darkColorScheme(primary = a, onPrimary = black, primaryContainer = lerp(a, bg, .6f), onPrimaryContainer = Color.White,
        secondaryContainer = lerp(a, bg, .5f), onSecondaryContainer = Color.White, tertiaryContainer = b, onTertiaryContainer = black,
        background = bg, surface = bg, surfaceVariant = lerp(bg, Color.White, .12f), surfaceContainerHigh = lerp(bg, Color.White, .1f))
    else lightColorScheme(primary = lerp(a, Color.Black, .35f), primaryContainer = lerp(a, Color.White, .35f), onPrimaryContainer = black,
        secondaryContainer = lerp(a, Color.White, .6f), tertiaryContainer = lerp(b, Color.White, .3f), onTertiaryContainer = black,
        background = lerp(a, Color.White, .88f), surface = lerp(a, Color.White, .88f), surfaceVariant = lerp(a, Color.White, .72f))
    val type = Typography().let { t -> t.copy(displaySmall = t.displaySmall.copy(fontWeight = FontWeight.Black),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.ExtraBold), titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Bold)) }
    MaterialTheme(scheme, typography = type, content = content)
}

/** Updates from the latest GitHub release. The release title is the build number. */
object Updater {
    var status by mutableStateOf("")
    var page by mutableStateOf(false)
    var done by mutableFloatStateOf(0f)

    private var last = 0L
    fun onOpen(c: Context) {
        val now = System.currentTimeMillis()
        if (!Prefs.autoUpdate || now - last < 60_000) return
        last = now
        kotlin.concurrent.thread { check(c.applicationContext) }
    }

    fun check(c: Context) {
        try {
            status = "Checking…"
            val r = JSONObject(URL("https://api.github.com/repos/Shahdullah/bridgebox/releases/latest").readText())
            val latest = r.getString("name").toLongOrNull() ?: 0
            @Suppress("DEPRECATION")
            val mine = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode
            if (latest <= mine) { status = "Up to date (build $mine)"; return }
            status = "Updating from build $mine to build $latest"
            done = 0f
            page = true
            val installer = c.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val id = installer.createSession(params)
            installer.openSession(id).use { s ->
                val link = URL("https://github.com/Shahdullah/bridgebox/releases/download/latest/app-release.apk").openConnection()
                val total = link.contentLengthLong
                link.getInputStream().use { i ->
                    s.openWrite("apk", 0, -1).use { o ->
                        val buf = ByteArray(1 shl 18)
                        var got = 0L
                        while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); got += n; if (total > 0) done = got.toFloat() / total }
                        s.fsync(o)
                    }
                }
                val done = PendingIntent.getBroadcast(c, id, Intent(c, InstallReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
                s.commit(done.intentSender)
            }
            status = "Installing…"
        } catch (e: Exception) {
            status = "Update failed: ${e.message}"
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(c: Context, i: Intent) {
        val s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
        if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        } else if (s != PackageInstaller.STATUS_SUCCESS) Updater.status = "Install failed: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
    }
}

@Composable
fun UpdatePage() {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            MorphBadge(Icons.Rounded.SystemUpdate, 180, true)
            Text("Updating Bridgebox", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.headlineMedium)
            Text(Updater.status, Modifier.padding(vertical = 12.dp))
            LinearProgressIndicator({ Updater.done }, Modifier.fillMaxWidth().height(12.dp))
            TextButton({ Updater.page = false }, Modifier.padding(top = 24.dp)) { Text("Later") }
        }
    }
}
