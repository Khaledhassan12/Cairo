package cairo.mother.worlds.phone

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/**
 * Everything the receiving side has to say about a bundle once it has run: what was installed,
 * where the data went, and what Android refused. The UI shows all of it; nothing is silent.
 */
internal data class BundleInstallOutcome(
    val packageName: String,
    val label: String,
    val installed: Boolean,
    val installError: String?,
    val obb: ObbOutcome,
    val obbFolder: String?,
    val obbStagingDir: String?,
    val extrasSaved: Int,
    val extrasFolder: String?,
    val skipped: List<CairoBundle.Skipped>,
    val missingParts: List<String>,
)

internal object BundleOutcomeBus {
    val pending = MutableStateFlow<BundleInstallOutcome?>(null)
}

internal object CairoBundleInstaller {

    private const val STAGING_PREFIX = "cairo_bundle_"

    /** True when the picked file carries a Cairo manifest. The extension is only a hint. */
    fun isCairoBundle(context: Context, req: InstallRequest): Boolean {
        if (!ApkBundleInstaller.isBundle(req.displayName)) return false
        return runCatching {
            openStream(context, req)?.use { CairoBundleZip.readManifest(it) } != null
        }.getOrDefault(false)
    }

    /**
     * Installs a bundle: APKs through the same backend the installer sheet would use, then the
     * OBB ladder, then the extra files into `Download/Cairo/<label>/`. Returns null when the file
     * is not a Cairo bundle, so the caller can carry on with the plain path.
     */
    suspend fun install(
        context: Context,
        req: InstallRequest,
        useRoot: Boolean,
        useShizuku: Boolean,
        allowDowngrade: Boolean,
        onProgress: (Float) -> Unit = {},
    ): BundleInstallOutcome? = withContext(Dispatchers.IO) {
        val manifest = openStream(context, req)?.use { CairoBundleZip.readManifest(it) } ?: return@withContext null
        val staging = File(context.cacheDir, "$STAGING_PREFIX${System.nanoTime()}").apply { mkdirs() }
        try {
            val extracted = openStream(context, req)?.use {
                CairoBundleZip.extract(it, staging, manifest)
            } ?: return@withContext BundleInstallOutcome(
                packageName = manifest.packageName,
                label = manifest.label,
                installed = false,
                installError = "unreadable-container",
                obb = ObbOutcome.NothingToPlace,
                obbFolder = null,
                obbStagingDir = null,
                extrasSaved = 0,
                extrasFolder = null,
                skipped = manifest.skipped,
                missingParts = emptyList(),
            )

            // Bundle completeness gate: no base APK or a part that failed its hash means no install.
            val completeness = CairoBundle.completeness(manifest, extracted.verified)
            if (completeness != CairoBundle.Completeness.Complete) {
                val missing = when (completeness) {
                    is CairoBundle.Completeness.MissingPart -> listOf(completeness.entry)
                    CairoBundle.Completeness.MissingBase -> listOf("apk/base.apk")
                    is CairoBundle.Completeness.SizeMismatch -> listOf(completeness.entry)
                    CairoBundle.Completeness.Complete -> emptyList()
                }
                return@withContext BundleInstallOutcome(
                    packageName = manifest.packageName,
                    label = manifest.label,
                    installed = false,
                    installError = "incomplete-bundle",
                    obb = ObbOutcome.NothingToPlace,
                    obbFolder = null,
                    obbStagingDir = null,
                    extrasSaved = 0,
                    extrasFolder = null,
                    skipped = manifest.skipped,
                    missingParts = missing,
                )
            }

            val apkFiles = manifest.apkParts.mapNotNull { extracted.files[it.entry] }
            val apksFile = File(staging, "install.apks")
            zipApks(apkFiles, apksFile)
            onProgress(0.15f)

            val installReq = InstallRequest(
                uri = Uri.fromFile(apksFile),
                file = apksFile,
                displayName = apksFile.name,
                forcedMode = req.forcedMode,
            )
            val installError = if (useRoot || useShizuku) {
                ApkBundleInstaller.installViaPrivilegedShell(
                    context,
                    installReq,
                    useShizuku = useShizuku,
                    allowDowngrade = allowDowngrade,
                ) { p -> onProgress(0.15f + p * 0.55f) }
            } else {
                ApkBundleInstaller.installViaSystemSession(context, installReq) { p ->
                    onProgress(0.15f + p * 0.55f)
                }
            }
            onProgress(0.75f)

            if (installError != null) {
                return@withContext BundleInstallOutcome(
                    packageName = manifest.packageName,
                    label = manifest.label,
                    installed = false,
                    installError = installError,
                    obb = ObbOutcome.NothingToPlace,
                    obbFolder = null,
                    obbStagingDir = null,
                    extrasSaved = 0,
                    extrasFolder = null,
                    skipped = manifest.skipped,
                    missingParts = emptyList(),
                )
            }

            // The app is on the device now. Its data comes next, and Android may refuse.
            val obbFiles = manifest.obbParts.mapNotNull { extracted.files[it.entry] }
            val obbOutcome = ObbInstaller.place(
                context = context,
                packageName = manifest.packageName,
                obbFiles = obbFiles,
                useRoot = useRoot,
                useShizuku = useShizuku,
            )
            onProgress(0.9f)

            val obbStagingDir = if (obbOutcome is ObbOutcome.NeedsManual) {
                stageObbFiles(context, manifest.packageName, obbFiles)
            } else {
                null
            }
            val safeLabel = safeFolderLabel(manifest.label)
            val obbFolder = if (obbOutcome is ObbOutcome.NeedsManual) {
                saveExtras(
                    context = context,
                    basePath = "Download/Cairo/$safeLabel/obb",
                    extras = manifest.obbParts.mapNotNull { part ->
                        val name = CairoBundle.obbRelativePath(part.entry, manifest.packageName)
                        val file = extracted.files[part.entry]
                        if (name == null || file == null) null else name to file
                    },
                )
            } else {
                null
            }

            val extras = manifest.extraParts.mapNotNull { part ->
                val relative = CairoBundle.extraRelativePath(part.entry, manifest.packageName)
                val file = extracted.files[part.entry]
                if (relative == null || file == null) null else relative to file
            }
            val folder = saveExtras(context, "Download/Cairo/$safeLabel", extras)
            cacheIcon(context, req.displayName, manifest, extracted)
            onProgress(1f)

            BundleInstallOutcome(
                packageName = manifest.packageName,
                label = manifest.label,
                installed = true,
                installError = null,
                obb = obbOutcome,
                obbFolder = obbFolder,
                obbStagingDir = obbStagingDir,
                extrasSaved = extras.size,
                extrasFolder = folder,
                skipped = manifest.skipped,
                missingParts = emptyList(),
            )
        } finally {
            runCatching { staging.deleteRecursively() }
        }
    }

    private fun openStream(context: Context, req: InstallRequest): java.io.InputStream? {
        req.file?.takeIf { it.isFile }?.let { return FileInputStream(it) }
        return runCatching { context.contentResolver.openInputStream(req.uri) }.getOrNull()
    }

    private fun zipApks(files: List<File>, dest: File) {
        ZipOutputStream(FileOutputStream(dest).buffered(64 * 1024)).use { zos ->
            val buf = ByteArray(64 * 1024)
            files.forEachIndexed { index, file ->
                zos.putNextEntry(ZipEntry("split_${index}_${file.name}"))
                FileInputStream(file).use { ins ->
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        zos.write(buf, 0, n)
                    }
                }
                zos.closeEntry()
            }
        }
    }

    /**
     * Extra files land in `Download/Cairo/<label>/<relative path>`. They cannot land in
     * `Android/data`, which is exactly why the receiver is told where they went.
     */
    private fun saveExtras(
        context: Context,
        basePath: String,
        extras: List<Pair<String, File>>,
    ): String? {
        if (extras.isEmpty()) return null
        val base = basePath
        var saved = 0
        extras.forEach { (relative, file) ->
            val name = relative.substringAfterLast('/')
            val sub = relative.substringBeforeLast('/', "")
            val relativePath = if (sub.isEmpty()) base else "$base/$sub"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = runCatching {
                context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            }.getOrNull() ?: return@forEach
            val ok = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(file).use { ins -> ins.copyTo(out, 256 * 1024) }
                } != null
            }.getOrDefault(false)
            if (ok) {
                runCatching {
                    context.contentResolver.update(
                        uri,
                        ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                        null,
                        null,
                    )
                }
                saved++
            } else {
                runCatching { context.contentResolver.delete(uri, null, null) }
            }
        }
        return if (saved > 0) base else null
    }

    /** Keeps the app's own icon around so the queue and the history can show it later. */
    private fun cacheIcon(
        context: Context,
        containerName: String,
        manifest: CairoBundle.Bundle,
        extracted: CairoBundleZip.ExtractResult,
    ) {
        val iconPart = manifest.iconPart ?: return
        val icon = extracted.files[iconPart.entry] ?: return
        val target = File(
            AppBundleWriter.iconCacheDir(context),
            containerName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(96) + ".png",
        )
        runCatching { icon.copyTo(target, overwrite = true) }
    }

    /** Reads the icon out of a container that is already on disk, for the queue and history rows. */
    fun ensureIcon(
        context: Context,
        containerName: String,
        open: () -> java.io.InputStream?,
    ): File? {
        AppBundleWriter.cachedIcon(context, containerName)?.let { return it }
        return runCatching {
            val manifest = open()?.use { CairoBundleZip.readManifest(it) } ?: return null
            val target = File(
                AppBundleWriter.iconCacheDir(context),
                containerName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(96) + ".png",
            )
            val ok = open()?.use { CairoBundleZip.readIcon(it, manifest, target) } ?: false
            if (ok) target else null
        }.getOrNull()
    }

    /**
     * Keeps a private copy of the expansion files so a retry can run without asking the user to
     * find anything. The shell cannot read this folder, which is why the copy streams the bytes
     * into the shell instead of handing it a path.
     */
    private fun stageObbFiles(context: Context, packageName: String, files: List<File>): String? {
        if (files.isEmpty()) return null
        val dir = File(context.cacheDir, "bundle_obb/$packageName").apply { mkdirs() }
        var copied = 0
        files.forEach { file ->
            val ok = runCatching {
                file.copyTo(File(dir, file.name), overwrite = true)
                true
            }.getOrDefault(false)
            if (ok) copied++
        }
        return if (copied > 0) dir.absolutePath else null
    }

    /** One tap retry of the expansion copy, after the user granted Shizuku or root. */
    suspend fun retryObb(
        context: Context,
        packageName: String,
        stagingDir: String,
        useRoot: Boolean,
        useShizuku: Boolean,
    ): ObbOutcome = withContext(Dispatchers.IO) {
        val files = File(stagingDir).listFiles()?.filter { it.isFile } ?: emptyList()
        if (files.isEmpty()) return@withContext ObbOutcome.Failed("staged files are gone")
        ObbInstaller.place(context, packageName, files, useRoot, useShizuku)
    }

    /** Fast preview from the manifest, so the sheet never unpacks a bundle just to describe it. */
    fun previewOf(context: Context, req: InstallRequest): PackagePreview? {
        if (!isCairoBundle(context, req)) return null
        val manifest = openStream(context, req)?.use { CairoBundleZip.readManifest(it) } ?: return null
        val installed = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                context.packageManager.getPackageInfo(
                    manifest.packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(manifest.packageName, 0)
            }
        }.getOrNull()
        val iconFile = File(context.cacheDir, "cairo_preview_${System.nanoTime()}.png")
        val icon = runCatching {
            openStream(context, req)?.use { CairoBundleZip.readIcon(it, manifest, iconFile) } == true
        }.getOrDefault(false).let { ok ->
            if (ok) android.graphics.BitmapFactory.decodeFile(iconFile.absolutePath) else null
        }
        return PackagePreview(
            appName = manifest.label,
            packageName = manifest.packageName,
            versionName = manifest.versionName,
            versionCode = manifest.versionCode,
            installedVersion = installed?.versionName,
            installedVersionCode = installed?.longVersionCode,
            targetSdkVersion = manifest.targetSdk,
            totalSize = manifest.totalBytes,
            splitCount = manifest.apkParts.size,
            icon = icon,
        )
    }

    private fun safeFolderLabel(label: String): String =
        label.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifEmpty { "Cairo" }.take(48)

    /** Human readable location of an OBB that has to be placed by hand. */
    fun obbManualTarget(packageName: String): String =
        File(Environment.getExternalStorageDirectory(), "Android/obb/$packageName").absolutePath
}
