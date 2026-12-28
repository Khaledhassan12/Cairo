package cairo.mother.worlds.wear

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.dynamicColorScheme
import cairo.mother.worlds.core.InstallSource
import java.io.File
import java.util.Locale

class WearExternalInstallActivity : ComponentActivity() {
    private var installSource by mutableStateOf<InstallSource?>(null)
    private var bundleRefusal by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data = intent?.data
        if (data == null) {
            finish()
            return
        }
        val requested = resolveWearDisplayName(this, data)
        if (requested.endsWith(".cairo", ignoreCase = true)) {
            // A watch cannot hold an app's expansion files, so a bundle stops here with one line
            // instead of opening a file list or hanging on an install that cannot work.
            bundleRefusal = "Open this app bundle on your phone"
        } else {
            installSource = buildInstallSource(intent)
        }
        if (installSource == null && bundleRefusal == null) {
            finish()
            return
        }

        setContent {
            val scheme = dynamicColorScheme(this@WearExternalInstallActivity) ?: ColorScheme()
            MaterialTheme(colorScheme = scheme) {
                bundleRefusal?.let { message ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(text = message, textAlign = TextAlign.Center)
                        Spacer(Modifier.size(8.dp))
                        Button(onClick = { finish() }) { Text("OK") }
                    }
                }
                installSource?.let { src ->
                    WearInstallerScreen(
                        source = src,
                        onDismiss = { finish() },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val next = buildInstallSource(intent)
        if (next != null) installSource = next
    }

    private fun buildInstallSource(intent: Intent?): InstallSource? {
        val uri = intent?.data ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "content" && scheme != "file") return null

        val name = resolveWearDisplayName(this, uri)
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = (intent.type ?: contentResolver.getType(uri))?.lowercase(Locale.ROOT)
        val isSupported = ext in ALLOWED_PACKAGE_EXTS || mime in ALLOWED_PACKAGE_MIMES
        if (!isSupported) return null

        return if (scheme == "file" && !uri.path.isNullOrBlank()) {
            val candidate = runCatching { File(uri.path!!).canonicalFile }.getOrNull() ?: return null
            if (isInsidePrivateAppDir(candidate)) return null
            InstallSource(name = name, file = candidate)
        } else {
            InstallSource(name = name, uri = uri)
        }
    }

    private fun isInsidePrivateAppDir(target: File): Boolean {
        val targetPath = target.path
        val privateDirs = listOfNotNull(
            applicationInfo.dataDir?.let { File(it) },
            filesDir,
            cacheDir,
        ).mapNotNull { runCatching { it.canonicalPath }.getOrNull() }
        return privateDirs.any { dir -> targetPath == dir || targetPath.startsWith("$dir/") }
    }

    private companion object {
        val ALLOWED_PACKAGE_EXTS = setOf("apk", "apks", "xapk", "apkm")
        val ALLOWED_PACKAGE_MIMES = setOf(
            "application/vnd.android.package-archive",
            "application/zip",
            "application/x-zip-compressed",
            "application/octet-stream",
        )
    }
}

private fun resolveWearDisplayName(ctx: Context, uri: Uri): String {
    if (uri.scheme == "content") {
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val n = c.getString(idx)
                        if (!n.isNullOrBlank()) return sanitizeWearFileName(n)
                    }
                }
            }
        }
    }
    val raw = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "package.apk"
    return sanitizeWearFileName(raw)
}

private fun sanitizeWearFileName(raw: String): String = raw
    .replace('\\', '/')
    .substringAfterLast('/')
    .replace(Regex("[\\u0000-\\u001F\\u007F]"), "")
    .trim()
    .ifEmpty { "package.apk" }
