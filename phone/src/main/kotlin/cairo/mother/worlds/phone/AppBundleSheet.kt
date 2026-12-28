@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package cairo.mother.worlds.phone

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cairo.mother.worlds.core.FileStore
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun bundleTr(trText: String, enText: String): String =
    if (Locale.getDefault().language == "tr") trText else enText

/**
 * The card the user sees right after picking an app that has more than the install package:
 * Include sends the app with its files as one unit, APK sends the package alone.
 *
 * What Android will not let Cairo read is on the card before the choice is made, not after.
 */
@Composable
internal fun AppBundleSheet(
    plan: AppBundlePlan,
    preparing: Boolean,
    progress: Float,
    onInclude: () -> Unit,
    onApkOnly: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = { if (!preparing) onDismiss() },
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        containerColor = scheme.surfaceContainerLow,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(scheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                val icon = plan.icon
                if (icon != null) {
                    Image(
                        bitmap = icon.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(16.dp)),
                    )
                } else {
                    Text(
                        text = plan.label.take(2).uppercase(Locale.getDefault()),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = scheme.onPrimaryContainer,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            Text(
                text = bundleTr("Uygulama dosyaları da gönderilsin mi?", "Send the app's files too?"),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
            )

            Spacer(Modifier.height(4.dp))

            Text(
                text = buildString {
                    append(plan.label)
                    if (plan.versionName.isNotBlank()) append(" · v").append(plan.versionName)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(Modifier.height(16.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BundleRow(
                    title = bundleTr("Uygulama paketi", "App package"),
                    detail = buildString {
                        append(if (plan.splitCount > 0) bundleTr("1 + ${plan.splitCount} parça", "1 + ${plan.splitCount} parts") else bundleTr("1 dosya", "1 file"))
                        append(" · ").append(FileStore.sizeText(plan.apkBytes))
                    },
                )
                if (plan.obbFiles.isNotEmpty()) {
                    BundleRow(
                        title = bundleTr("Genişletme dosyaları (OBB)", "Expansion files (OBB)"),
                        detail = "${plan.obbFiles.size} · ${FileStore.sizeText(plan.obbBytes)}",
                    )
                }
                if (plan.extraFiles.isNotEmpty()) {
                    BundleRow(
                        title = bundleTr("Uygulama dosyaları", "App files"),
                        detail = "${plan.extraFiles.size} · ${FileStore.sizeText(plan.extraBytes)}",
                    )
                }
                plan.skipped.forEach { skipped ->
                    BundleRow(
                        title = skippedTitle(skipped.kind),
                        detail = skippedReason(skipped.reason),
                        muted = true,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            if (preparing) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = bundleTr(
                        "Dosyalar hazırlanıyor… ${FileStore.sizeText(plan.totalBytes)}",
                        "Preparing the files… ${FileStore.sizeText(plan.totalBytes)}",
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilledTonalButton(
                    onClick = onApkOnly,
                    enabled = !preparing,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(bundleTr("Sadece APK", "APK only"))
                }
                Button(
                    onClick = onInclude,
                    enabled = !preparing,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(bundleTr("Dahil et", "Include"))
                }
            }
        }
    }
}

@Composable
private fun BundleRow(title: String, detail: String, muted: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = if (muted) scheme.surfaceContainerHighest else scheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                color = if (muted) scheme.onSurfaceVariant else scheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.labelSmall,
                color = if (muted) scheme.onSurfaceVariant else scheme.onSecondaryContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun skippedTitle(kind: String): String = when (kind) {
    "app-data" -> bundleTr("Uygulama verisi", "App data")
    "internal-data" -> bundleTr("Dahili veri", "Internal data")
    "obb" -> bundleTr("Genişletme klasörü", "Expansion folder")
    "obb-other" -> bundleTr("Diğer dosyalar", "Other files")
    else -> kind
}

internal fun skippedReason(reason: String): String = when (reason) {
    "blocked-by-android" -> bundleTr("Android okumaya izin vermiyor", "Android blocks every app")
    "root-only" -> bundleTr("Sadece root ile", "Root only")
    "unreadable" -> bundleTr("Klasör okunamadı", "Folder could not be read")
    "not-an-expansion-file" -> bundleTr("Genişletme dosyası değil", "Not an expansion file")
    else -> reason
}

/**
 * The app's own icon for a bundle row. Read once from the container, cached by file name, so a
 * 2 GB bundle is not re-read every time the list recomposes.
 */
@Composable
internal fun rememberBundleIcon(name: String, uri: String?): android.graphics.Bitmap? {
    val context = LocalContext.current
    val state = produceState<android.graphics.Bitmap?>(
        initialValue = null,
        name,
        uri,
    ) {
        value = withContext(Dispatchers.IO) {
            if (!name.endsWith(".cairo", ignoreCase = true)) return@withContext null
            val icon = AppBundleWriter.cachedIcon(context, name) ?: CairoBundleInstaller.ensureIcon(
                context = context,
                containerName = name,
                open = {
                    uri?.let { raw ->
                        runCatching {
                            val parsed = Uri.parse(raw)
                            if (parsed.scheme == "file") {
                                FileInputStream(File(parsed.path.orEmpty()))
                            } else {
                                context.contentResolver.openInputStream(parsed)
                            }
                        }.getOrNull()
                    }
                },
            )
            icon?.let { runCatching { android.graphics.BitmapFactory.decodeFile(it.absolutePath) }.getOrNull() }
        }
    }
    return state.value
}
