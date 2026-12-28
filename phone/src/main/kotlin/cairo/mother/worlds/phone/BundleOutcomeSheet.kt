@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package cairo.mother.worlds.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale

private fun outcomeTr(trText: String, enText: String): String =
    if (Locale.getDefault().language == "tr") trText else enText

/**
 * What happened to the bundle on this device. Android refusing the expansion files is stated with
 * the steps that fix it, never as a silent failure.
 */
@Composable
internal fun BundleOutcomeSheet(
    outcome: BundleInstallOutcome,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val needsManual = outcome.obb as? ObbOutcome.NeedsManual

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                    .background(if (outcome.installed) scheme.primaryContainer else scheme.errorContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (outcome.installed) "✓" else "!",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (outcome.installed) scheme.onPrimaryContainer else scheme.onErrorContainer,
                )
            }

            Spacer(Modifier.height(14.dp))

            Text(
                text = if (outcome.installed) {
                    outcomeTr("${outcome.label} kuruldu", "${outcome.label} installed")
                } else {
                    outcomeTr("${outcome.label} kurulamadı", "${outcome.label} could not be installed")
                },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
            )

            Spacer(Modifier.height(4.dp))
            Text(
                text = outcome.packageName,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(16.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    outcome.installError == "incomplete-bundle" -> Note(
                        title = outcomeTr("Paket eksik", "The bundle is incomplete"),
                        body = outcomeTr(
                            "Eksik parçalar: ${outcome.missingParts.joinToString()}",
                            "Missing parts: ${outcome.missingParts.joinToString()}",
                        ),
                    )

                    outcome.installError == "unreadable-container" -> Note(
                        title = outcomeTr("Paket okunamadı", "The bundle could not be read"),
                        body = outcomeTr("Dosya bozuk olabilir.", "The file may be damaged."),
                    )

                    outcome.installError != null -> Note(
                        title = outcomeTr("Kurulum hatası", "Install failed"),
                        body = outcome.installError,
                    )
                }

                when (val obb = outcome.obb) {
                    ObbOutcome.Placed -> Note(
                        title = outcomeTr("Genişletme dosyaları yerleştirildi", "Expansion files placed"),
                        body = "Android/obb/${outcome.packageName}",
                    )

                    is ObbOutcome.NeedsManual -> {
                        Note(
                            title = outcomeTr(
                                "Android genişletme dosyalarını yazmayı reddetti",
                                "Android refused to write the expansion files",
                            ),
                            body = outcomeTr(
                                "Uygulama kuruldu ama dosyaları olmadan açılmayabilir. Aşağıdaki adımlar bunu düzeltir.",
                                "The app is installed but may not start without them. These steps fix it.",
                            ),
                        )
                        ManualSteps(
                            outcome = outcome,
                            manual = obb,
                            onCopy = { text -> copyToClipboard(ctx, text) },
                        )
                    }

                    is ObbOutcome.Failed -> Note(
                        title = outcomeTr("Genişletme dosyaları yerleştirilemedi", "Expansion files were not placed"),
                        body = obb.reason,
                    )

                    ObbOutcome.NothingToPlace -> Unit
                }

                if (outcome.extrasSaved > 0 && outcome.extrasFolder != null) {
                    Note(
                        title = outcomeTr(
                            "${outcome.extrasSaved} uygulama dosyası kaydedildi",
                            "${outcome.extrasSaved} app files saved",
                        ),
                        body = outcome.extrasFolder,
                    )
                }

                outcome.skipped.forEach { skipped ->
                    Note(
                        title = skippedTitle(skipped.kind),
                        body = skippedReason(skipped.reason),
                        muted = true,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text(outcomeTr("Tamam", "Done"))
            }
        }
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
    val steps = buildList {
        add(
            outcomeTr(
                "1. Dosya yöneticisinde Download/Cairo klasörünü aç.",
                "1. Open Download/Cairo in a file manager.",
            ),
        )
        add(
            outcomeTr(
                "2. Şu dosyaları: ${manual.files.joinToString()}",
                "2. Move these files: ${manual.files.joinToString()}",
            ),
        )
        add(
            outcomeTr(
                "3. Şu klasöre taşı: $target",
                "3. Into this folder: $target",
            ),
        )
        add(
            outcomeTr(
                "4. Uygulamayı aç. Cairo'da tekrar kurmaya gerek yok.",
                "4. Open the app. Nothing else to do in Cairo.",
            ),
        )
    }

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
