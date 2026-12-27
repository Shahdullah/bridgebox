package com.bridgebox

import android.app.PendingIntent
import android.content.*
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import org.json.JSONObject
import java.net.URL

object Prefs {
    private lateinit var p: SharedPreferences
    var theme by mutableIntStateOf(0)
    var color by mutableIntStateOf(0)
    var calm by mutableStateOf(false)
    var auto by mutableStateOf(true)
    var autoUpdate by mutableStateOf(true)
    fun load(c: Context) {
        p = c.getSharedPreferences("ui", 0)
        theme = p.getInt("theme", 0); color = p.getInt("color", 0)
        calm = p.getBoolean("calm", false); auto = p.getBoolean("auto", true); autoUpdate = p.getBoolean("update", true)
    }
    fun save() = p.edit().putInt("theme", theme).putInt("color", color).putBoolean("calm", calm)
        .putBoolean("auto", auto).putBoolean("update", autoUpdate).apply()
}

@Composable
fun Theme(content: @Composable () -> Unit) {
    val c = LocalContext.current
    val dark = if (Prefs.theme == 0) isSystemInDarkTheme() else Prefs.theme == 2
    val seed = listOf(Color(0xFF6750A4), Color(0xFF6750A4), Color(0xFF386A20), Color(0xFF0061A4))[Prefs.color]
    val scheme = if (Prefs.color == 0 && Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(c) else dynamicLightColorScheme(c)
    } else if (Prefs.color <= 1) {
        if (dark) darkColorScheme() else lightColorScheme()
    } else if (dark) darkColorScheme(primary = lerpWhite(seed), onPrimary = Color.Black, secondaryContainer = seed)
    else lightColorScheme(primary = seed, secondaryContainer = lerpWhite(seed))
    MaterialTheme(scheme, content = content)
}
private fun lerpWhite(c: Color) = androidx.compose.ui.graphics.lerp(c, Color.White, 0.6f)

/** Updates from the latest GitHub release. The release title is the build number. */
object Updater {
    var status by mutableStateOf("")

    fun check(c: Context) {
        try {
            status = "Checking…"
            val r = JSONObject(URL("https://api.github.com/repos/Shahdullah/bridgebox/releases/latest").readText())
            val latest = r.getString("name").toLongOrNull() ?: 0
            @Suppress("DEPRECATION")
            val mine = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode
            if (latest <= mine) { status = "Up to date (build $mine)"; return }
            status = "Downloading build $latest…"
            val installer = c.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val id = installer.createSession(params)
            installer.openSession(id).use { s ->
                URL("https://github.com/Shahdullah/bridgebox/releases/download/latest/app-release.apk").openStream().use { i ->
                    s.openWrite("apk", 0, -1).use { o -> i.copyTo(o); s.fsync(o) }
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
