package cairo.mother.worlds.phone

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What Complete App Sharing can actually gather for one app on this device.
 *
 * The probe never pretends: a folder that Android refuses to list is recorded as a [Skipped] part
 * with a reason, so the Include card can say what will be left out before the user chooses.
 */
internal data class AppBundlePlan(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val apkFiles: List<File>,
    val obbDir: File?,
    val obbFiles: List<File>,
    val obbUnreadable: Boolean,
    val extraFiles: List<Pair<String, File>>,
    val skipped: List<CairoBundle.Skipped>,
    val icon: Bitmap?,
) {
    val apkBytes: Long get() = apkFiles.sumOf { it.length() }
    val obbBytes: Long get() = obbFiles.sumOf { it.length() }
    val extraBytes: Long get() = extraFiles.sumOf { it.second.length() }
    val totalBytes: Long get() = apkBytes + obbBytes + extraBytes
    val splitCount: Int get() = (apkFiles.size - 1).coerceAtLeast(0)
    val partCount: Int get() = apkFiles.size + obbFiles.size + extraFiles.size

    /** The card only fires when there is something beyond the install package. */
    val hasSomethingBeyondSplits: Boolean
        get() = obbFiles.isNotEmpty() || extraFiles.isNotEmpty() || obbUnreadable
}

internal object AppBundleProbe {

    private const val MAX_EXTRA_FILES = 200
    private const val MAX_EXTRA_BYTES = 512L * 1024L * 1024L
    private const val MAX_EXTRA_DEPTH = 4
    private const val MAX_OBB_FILES = 4

    private val OBB_NAME = Regex("^(main|patch)\\.\\d+\\..+\\.obb$", RegexOption.IGNORE_CASE)

    /** Probe for an app that is installed on this device, from the app picker. */
    suspend fun forInstalledApp(
        context: Context,
        packageName: String,
        label: String,
        sourceDir: String,
        splits: List<String>,
        icon: Bitmap?,
    ): AppBundlePlan = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val info = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
        }.getOrNull()
        val appInfo = info?.applicationInfo
        build(
            context = context,
            packageName = packageName,
            label = label,
            versionName = info?.versionName.orEmpty(),
            versionCode = info?.longVersionCode ?: 0L,
            minSdk = appInfo?.minSdkVersion ?: 0,
            targetSdk = appInfo?.targetSdkVersion ?: 0,
            apkFiles = (listOf(sourceDir) + splits).map(::File).filter { it.isFile },
            icon = icon,
        )
    }

    /**
     * Probe for an APK that arrived from another app through "Share to Cairo". The package name is
     * read from the archive itself, because there is no installed app to ask.
     */
    suspend fun forApkUri(
        context: Context,
        uri: Uri,
        displayName: String,
    ): AppBundlePlan? = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "shared_apps").apply { mkdirs() }
        val local = File(dir, "incoming_${System.nanoTime()}.apk")
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { ins ->
                FileOutputStream(local).use { out -> ins.copyTo(out, 64 * 1024) }
            } ?: return@withContext null
        }.getOrElse { return@withContext null }

        val pm = context.packageManager
        val archive = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(local.absolutePath, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(local.absolutePath, 0)
        }
        val appInfo = archive?.applicationInfo ?: return@withContext null
        val packageName = archive.packageName ?: return@withContext null
        val label = runCatching {
            appInfo.sourceDir = local.absolutePath
            appInfo.publicSourceDir = local.absolutePath
            appInfo.loadLabel(pm)?.toString()
        }.getOrNull()?.ifBlank { null } ?: displayName

        build(
            context = context,
            packageName = packageName,
            label = label,
            versionName = archive.versionName.orEmpty(),
            versionCode = archive.longVersionCode,
            minSdk = appInfo.minSdkVersion,
            targetSdk = appInfo.targetSdkVersion,
            apkFiles = listOf(local),
            icon = runCatching {
                appInfo.sourceDir = local.absolutePath
                appInfo.publicSourceDir = local.absolutePath
                drawableToBitmap(appInfo.loadIcon(pm), 128)
            }.getOrNull(),
        )
    }

    /**
     * Probe for an APK that arrived with other files in the same external share. Those files are
     * the user's own choice, so they ride along as extra parts.
     */
    suspend fun forApkUriWithExtras(
        context: Context,
        uri: Uri,
        displayName: String,
        extraUris: List<Uri>,
    ): AppBundlePlan? = withContext(Dispatchers.IO) {
        val base = forApkUri(context, uri, displayName) ?: return@withContext null
        if (extraUris.isEmpty()) return@withContext base
        val dir = File(context.cacheDir, "shared_apps/extras").apply { mkdirs() }
        val extras = ArrayList<Pair<String, File>>()
        extraUris.forEachIndexed { index, extra ->
            val name = (uriDisplayNameSafe(context, extra) ?: "file_$index")
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .take(80)
                .ifEmpty { "file_$index" }
            val target = File(dir, name)
            val copied = runCatching {
                context.contentResolver.openInputStream(extra)?.use { ins ->
                    FileOutputStream(target).use { out -> ins.copyTo(out, 64 * 1024) }
                }
                target.isFile && target.length() > 0
            }.getOrDefault(false)
            if (copied) extras += name to target
        }
        if (extras.isEmpty()) base else base.copy(extraFiles = base.extraFiles + extras)
    }

    private fun uriDisplayNameSafe(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment

    private fun build(
        context: Context,
        packageName: String,
        label: String,
        versionName: String,
        versionCode: Long,
        minSdk: Int,
        targetSdk: Int,
        apkFiles: List<File>,
        icon: Bitmap?,
    ): AppBundlePlan {
        val skipped = ArrayList<CairoBundle.Skipped>()

        // OBB: the only folder an ordinary app may still reach, and only when Android lets it.
        val obbDir = File(Environment.getExternalStorageDirectory(), "Android/obb/$packageName")
        var obbUnreadable = false
        val obbFiles = ArrayList<File>()
        val listed = if (obbDir.isDirectory) obbDir.listFiles() else null
        if (listed == null && obbDir.exists()) {
            obbUnreadable = true
            skipped += CairoBundle.Skipped("obb", "unreadable")
        } else if (listed != null) {
            listed.filter { it.isFile && OBB_NAME.matches(it.name) }
                .take(MAX_OBB_FILES)
                .forEach { obbFiles += it }
            if (listed.any { it.isFile && !OBB_NAME.matches(it.name) }) {
                skipped += CairoBundle.Skipped("obb-other", "not-an-expansion-file")
            }
        }

        // Android/media is part of shared storage, so this is the one app folder that can be read.
        val extra = ArrayList<Pair<String, File>>()
        val mediaRoot = File(Environment.getExternalStorageDirectory(), "Android/media/$packageName")
        if (mediaRoot.isDirectory) {
            collectFiles(mediaRoot, mediaRoot, extra, 0)
        }

        // These two are closed to every app on Android 11 and later. Stated, never probed.
        skipped += CairoBundle.Skipped("app-data", "blocked-by-android")
        skipped += CairoBundle.Skipped("internal-data", "root-only")

        return AppBundlePlan(
            packageName = packageName,
            label = label,
            versionName = versionName,
            versionCode = versionCode,
            minSdk = minSdk,
            targetSdk = targetSdk,
            apkFiles = apkFiles,
            obbDir = obbDir.takeIf { it.isDirectory },
            obbFiles = obbFiles,
            obbUnreadable = obbUnreadable,
            extraFiles = extra,
            skipped = skipped,
            icon = icon,
        )
    }

    private fun collectFiles(root: File, dir: File, out: MutableList<Pair<String, File>>, depth: Int) {
        if (depth > MAX_EXTRA_DEPTH || out.size >= MAX_EXTRA_FILES) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (out.size >= MAX_EXTRA_FILES) return
            if (out.sumOf { it.second.length() } >= MAX_EXTRA_BYTES) return
            if (child.isDirectory) {
                collectFiles(root, child, out, depth + 1)
            } else if (child.isFile && child.length() <= CairoBundle.MAX_PART_BYTES) {
                val relative = child.absolutePath.removePrefix(root.absolutePath).trimStart(File.separatorChar)
                if (relative.isNotEmpty()) out += relative.replace(File.separatorChar, '/') to child
            }
        }
    }

    internal fun drawableToBitmap(drawable: Drawable?, sizePx: Int): Bitmap? {
        if (drawable == null) return null
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return Bitmap.createScaledBitmap(drawable.bitmap, sizePx, sizePx, true)
        }
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        return bmp
    }
}

/**
 * Builds the container in the app cache, next to the plain `.apks` that the app picker already
 * produces. Nothing is sent until the user has picked a device, so a cancelled share leaves only
 * a cache file behind.
 */
internal object AppBundleWriter {

    private const val FREE_SPACE_HEADROOM = 64L * 1024L * 1024L

    suspend fun build(
        context: Context,
        plan: AppBundlePlan,
        onProgress: (Float) -> Unit = {},
    ): Pair<File, CairoBundle.Bundle>? = withContext(Dispatchers.IO) {
        if (plan.apkFiles.isEmpty()) return@withContext null
        val dir = File(context.cacheDir, "shared_apps").apply { mkdirs() }
        val container = File(
            dir,
            CairoBundle.containerName(plan.label, plan.versionName, plan.packageName),
        )
        val needed = plan.totalBytes + FREE_SPACE_HEADROOM
        if (dir.usableSpace < needed) return@withContext null

        val sources = ArrayList<CairoBundleZip.SourcePart>(plan.partCount + 1)

        iconFile(context, plan)?.let {
            sources += CairoBundleZip.SourcePart(CairoBundle.ICON_ENTRY, CairoBundle.Role.ICON, it)
        }
        plan.apkFiles.forEachIndexed { index, file ->
            val role = if (index == 0) CairoBundle.Role.BASE else CairoBundle.Role.SPLIT
            val name = if (index == 0) "base.apk" else file.name
            sources += CairoBundleZip.SourcePart(CairoBundle.apkEntry(name), role, file)
        }
        plan.obbFiles.forEach { file ->
            sources += CairoBundleZip.SourcePart(
                CairoBundle.obbEntry(plan.packageName, file.name),
                CairoBundle.Role.OBB,
                file,
            )
        }
        plan.extraFiles.forEach { (relative, file) ->
            sources += CairoBundleZip.SourcePart(
                CairoBundle.dataEntry(plan.packageName, relative),
                CairoBundle.Role.EXTRA,
                file,
            )
        }

        val skipped = plan.skipped.toMutableList()
        val bundle = CairoBundleZip.write(
            dest = container,
            packageName = plan.packageName,
            label = plan.label,
            versionCode = plan.versionCode,
            versionName = plan.versionName,
            minSdk = plan.minSdk,
            targetSdk = plan.targetSdk,
            sources = sources,
            skipped = skipped,
            onProgress = { written, total ->
                if (total > 0) onProgress((written.toFloat() / total.toFloat()).coerceIn(0f, 1f))
            },
        ) ?: return@withContext null
        onProgress(1f)
        container to bundle
    }

    private fun iconFile(context: Context, plan: AppBundlePlan): File? {
        val bitmap = plan.icon ?: return null
        val dir = File(context.cacheDir, "shared_apps").apply { mkdirs() }
        val out = File(dir, "icon_${plan.packageName.hashCode()}.png")
        return runCatching {
            FileOutputStream(out).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            out
        }.getOrNull()
    }

    /** Cached icon for a container name, so the queue and history can show the app's own icon. */
    fun cachedIcon(context: Context, containerName: String): File? {
        val safe = containerName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(96)
        val file = File(File(context.cacheDir, "bundle_icons"), "$safe.png")
        return file.takeIf { it.isFile && it.length() > 0 }
    }

    fun iconCacheDir(context: Context): File = File(context.cacheDir, "bundle_icons").apply { mkdirs() }
}
