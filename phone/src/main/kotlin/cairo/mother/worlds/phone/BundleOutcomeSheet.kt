@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package cairo.mother.worlds.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.launch

private fun outcomeTr(trText: String, enText: String): String =
    if (Locale.getDefault().language == "tr") trText else enText

/**
 * What happened to the bundle on this device.
 *
 * The receiver's job is receive, tap Install, done. When Android refuses the expansion files the
 * card offers one action that can actually fix it (Shizuku, one permission prompt) and keeps the
 * manual steps behind a link, instead of turning the user into an installer.
 */
@Composable
internal fun BundleOutcomeSheet(
    outcome: BundleInstallOutcome,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var current by remember(outcome) { mutableStateOf(outcome) }
    var busy by remember(outcome) { mutableStateOf(false) }
    var showSteps by remember(outcome) { mutableStateOf(false) }

    fun retry(useRoot: Boolean, useShizuku: Boolean) {
        val dir = current.obbStagingDir ?: return
        if (busy) return
        busy = true
        scope.launch {
            val result = CairoBundleInstaller.retryObb(
                context = ctx,
                packageName = current.packageName,
                stagingDir = dir,
                useRoot = useRoot,
                useShizuku = useShizuku,
            )
            current = current.copy(obb = result)
            busy = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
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
                    .size(56.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (current.installed) scheme.primaryContainer else scheme.errorContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (current.installed) "✓" else "!",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (current.installed) scheme.onPrimaryContainer else scheme.onErrorContainer,
                )
            }

            Spacer(Modifier.height(14.dp))

            Text(
                text = if (current.installed) {
                    outcomeTr("${current.label} kuruldu", "${current.label} installed")
                } else {
                    outcomeTr("${current.label} kurulamadı", "${current.label} could not be installed")
                },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
            )

            Spacer(Modifier.height(4.dp))
            Text(
                text = current.packageName,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(16.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (current.installError) {
                    "incomplete-bundle" -> Note(
                        title = outcomeTr("Paket eksik", "The bundle is incomplete"),
                        body = outcomeTr(
                            "Eksik parçalar: ${current.missingParts.joinToString()}",
                            "Missing parts: ${current.missingParts.joinToString()}",
                        ),
                    )

                    "unreadable-container" -> Note(
                        title = outcomeTr("Paket okunamadı", "The bundle could not be read"),
                        body = outcomeTr("Dosya bozuk olabilir.", "The file may be damaged."),
                    )

                    null -> Unit
                    else -> Note(
                        title = outcomeTr("Kurulum hatası", "Install failed"),
                        body = current.installError,
                    )
                }

                when (val obb = current.obb) {
                    ObbOutcome.Placed -> Note(
                        title = outcomeTr("Genişletme dosyaları yerleştirildi", "Expansion files placed"),
                        body = "Android/obb/${current.packageName}",
                    )

                    is ObbOutcome.NeedsManual -> OneTapObb(
                        outcome = current,
                        manual = obb,
                        busy = busy,
                        showSteps = showSteps,
                        onToggleSteps = { showSteps = !showSteps },
                        onRetry = { useRoot, useShizuku -> retry(useRoot, useShizuku) },
                    )

                    is ObbOutcome.Failed -> Note(
                        title = outcomeTr("Genişletme dosyaları yerleştirilemedi", "Expansion files were not placed"),
                        body = obb.reason,
                    )

                    ObbOutcome.NothingToPlace -> Unit
                }

                if (current.extrasSaved > 0 && current.extrasFolder != null) {
                    Note(
                        title = outcomeTr(
                            "${current.extrasSaved} uygulama dosyası kaydedildi",
                            "${current.extrasSaved} app files saved",
                        ),
                        body = current.extrasFolder,
                    )
                }

                current.skipped.forEach { skipped ->
                    Note(
                        title = skippedTitle(skipped.kind),
                        body = skippedReason(skipped.reason),
                        muted = true,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            Button(
                onClick = onDismiss,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(outcomeTr("Tamam", "Done"))
            }
        }
    }
}

@Composable
private fun OneTapObb(
    outcome: BundleInstallOutcome,
    manual: ObbOutcome.NeedsManual,
    busy: Boolean,
    showSteps: Boolean,
    onToggleSteps: () -> Unit,
    onRetry: (useRoot: Boolean, useShizuku: Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    var refresh by remember { mutableStateOf(0) }
    val shizukuInstalled = remember(refresh) { InstallerPrivileges.isShizukuInstalled(ctx) }
    val shizukuRunning = remember(refresh) { InstallerPrivileges.isShizukuRunning() }
    val shizukuGranted = remember(refresh) { InstallerPrivileges.isShizukuGranted() }

    Note(
        title = outcomeTr(
            "Android genişletme dosyalarını yazmayı reddetti",
            "Android refused to write the expansion files",
        ),
        body = outcomeTr(
            "Uygulama kuruldu. Dosyalar olmadan açılmayabilir; tek dokunuşla düzeltilebilir.",
            "The app is installed. It may not start without them; one tap can fix that.",
        ),
    )

    if (busy) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(6.dp))
        Text(
            text = outcomeTr("Dosyalar yerleştiriliyor…", "Placing the files…"),
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurfaceVariant,
        )
    } else if (outcome.obbStagingDir != null) {
        val canRetryShizuku = shizukuRunning && shizukuGranted
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    if (shizukuRunning && !shizukuGranted) {
                        InstallerPrivileges.requestShizukuPermission()
                        refresh++
                    } else {
                        onRetry(false, true)
                    }
                },
                // Visible even when the device cannot use it, dimmed, with the reason below.
                enabled = canRetryShizuku || shizukuRunning,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    if (shizukuRunning && !shizukuGranted) {
                        outcomeTr("Shizuku iznini ver", "Allow Shizuku")
                    } else {
                        outcomeTr("Shizuku ile dene", "Try with Shizuku")
                    },
                )
            }
            FilledTonalButton(
                onClick = { onRetry(true, false) },
                modifier = Modifier.weight(1f),
            ) {
                Text(outcomeTr("Root ile dene", "Try with root"))
            }
        }

        if (!shizukuRunning) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (shizukuInstalled) {
                    outcomeTr(
                        "Shizuku kurulu ama çalışmıyor.",
                        "Shizuku is installed but not running.",
                    )
                } else {
                    outcomeTr(
                        "Shizuku kurulu değil; root olmadan bu dosyaları yazmayı sağlar.",
                        "Shizuku is not installed; it writes these files without root.",
                    )
                },
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (shizukuInstalled) {
                    TextButton(
                        onClick = {
                            runCatching {
                                ctx.packageManager
                                    .getLaunchIntentForPackage("moe.shizuku.privileged.api")
                                    ?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            }
                        },
                    ) {
                        Text(outcomeTr("Shizuku'yu aç", "Open Shizuku"))
                    }
                } else {
                    TextButton(
                        onClick = {
                            runCatching {
                                ctx.startActivity(
                                    Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse("https://shizuku.rikka.app/guide/setup/"),
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        },
                    ) {
                        Text(outcomeTr("Shizuku nedir?", "What is Shizuku?"))
                    }
                }
            }
        }
    }

    TextButton(onClick = onToggleSteps) {
        Text(
            if (showSteps) {
                outcomeTr("Adımları gizle", "Hide the steps")
            } else {
                outcomeTr("Elle yerleştirme adımları", "Manual steps")
            },
        )
    }

    if (showSteps) {
        ManualSteps(
            outcome = outcome,
            manual = manual,
            onCopy = { text -> copyToClipboard(ctx, text) },
        )
    }
}

@Composable
private fun ManualSteps(
    outcome: BundleInstallOutcome,
    manual: ObbOutcome.NeedsManual,
    onCopy: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val target = CairoBundleInstaller.obbManualTarget(manual.packageName)
    val steps = listOf(
        outcomeTr(
            "1. Dosya yöneticisinde Download/Cairo klasörünü aç.",
            "1. Open Download/Cairo in a file manager.",
        ),
        outcomeTr(
            "2. Şu dosyaları: ${manual.files.joinToString()}",
            "2. Move these files: ${manual.files.joinToString()}",
        ),
        outcomeTr(
            "3. Şu klasöre taşı: $target",
            "3. Into this folder: $target",
        ),
        outcomeTr(
            "4. Uygulamayı aç. Cairo'da başka bir şey yapmana gerek yok.",
            "4. Open the app. Nothing else to do in Cairo.",
        ),
    )

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = scheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            steps.forEach { step ->
                Text(
                    text = step,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onTertiaryContainer,
                    modifier = Modifier.padding(vertical = 3.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onCopy(target) }) {
                    Text(outcomeTr("Yolu kopyala", "Copy path"))
                }
                if (outcome.obbFolder != null) {
                    TextButton(onClick = { onCopy(outcome.obbFolder) }) {
                        Text(outcomeTr("Kaynak klasörü kopyala", "Copy source folder"))
                    }
                }
            }
        }
    }
}

@Composable
private fun Note(title: String, body: String?, muted: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (muted) scheme.surfaceContainerHighest else scheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                color = if (muted) scheme.onSurfaceVariant else scheme.onSurface,
            )
            if (!body.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    runCatching {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("Cairo", text))
        Toast.makeText(context, "OK", Toast.LENGTH_SHORT).show()
    }
}
