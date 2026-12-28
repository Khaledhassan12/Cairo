package cairo.mother.worlds.phone

import java.util.Locale

/**
 * Cairo Complete App Sharing container ("Cairo bundle").
 *
 * The container is a plain ZIP that keeps the `.apks` file name so that an older Cairo build,
 * which only knows how to pull `.apk` entries out of a bundle, still receives something it can
 * install. Everything Cairo-specific lives under the `cairo/` prefix and in [MANIFEST_ENTRY],
 * so nothing about this format is XAPK compatible.
 *
 * Layout:
 * ```
 * apk/base.apk                                  base package
 * apk/<split>.apk                               configuration splits
 * cairo/obb/<package>/main.<versionCode>.<package>.obb
 * cairo/data/<package>/<relative path>          extra files the user can read
 * cairo/icon.png                                the app's own icon
 * cairo.bundle.txt                              the manifest described below
 * ```
 *
 * Manifest (line based, `key value` per line, `part` rows carry five fields):
 * ```
 * cairo-bundle 1
 * package com.example.game
 * label Example%20Game
 * version-code 10405
 * version-name 1.4.5
 * min-sdk 24
 * target-sdk 34
 * skip app-data blocked-by-android
 * part base apk/base.apk 12345 <sha256>
 * part split apk/split_config.arm64_v8a.apk 678 <sha256>
 * part obb cairo/obb/com.example.game/main.10405.com.example.game.obb 999 <sha256>
 * part extra cairo/data/com.example.game/saves/slot1.dat 42 <sha256>
 * part icon cairo/icon.png 2048 <sha256>
 * ```
 *
 * This file holds the format and every rule about it, with no Android dependency, so the rules
 * can be unit tested on the JVM. Destinations are never taken from the sender: they are derived
 * here from the package name and the part role, and anything that does not match is rejected.
 */
internal object CairoBundle {

    /** Kept as `.apks` on purpose: see the class comment about older receivers. */
    const val EXTENSION = "apks"
    const val MANIFEST_ENTRY = "cairo.bundle.txt"
    const val FORMAT_VERSION = 1

    const val APK_PREFIX = "apk/"
    const val OBB_PREFIX = "cairo/obb/"
    const val DATA_PREFIX = "cairo/data/"
    const val ICON_ENTRY = "cairo/icon.png"

    /** Limits for the bundle parts. Separate from the `.apks` limits, which are far too small for OBBs. */
    const val MAX_PARTS = 512
    const val MAX_PART_BYTES = 4L * 1024L * 1024L * 1024L // 4 GB, the largest an OBB may be
    const val MAX_TOTAL_BYTES = 16L * 1024L * 1024L * 1024L // 16 GB for a whole bundle
    const val MAX_MANIFEST_BYTES = 128 * 1024
    const val MAX_RELATIVE_PATH = 240
    const val MAX_NAME_SEGMENT = 100

    private val SHA256 = Regex("^[0-9a-f]{64}$")
    private val CONTROL_AND_BIDI = Regex("[\\u0000-\\u001F\\u007F\\u202A-\\u202E\\u2066-\\u2069]")

    enum class Role(val wire: String) {
        BASE("base"),
        SPLIT("split"),
        OBB("obb"),
        EXTRA("extra"),
        ICON("icon");

        companion object {
            fun of(wire: String): Role? = entries.firstOrNull { it.wire == wire }
        }
    }

    data class Part(
        val entry: String,
        val role: Role,
        val size: Long,
        val sha256: String,
    )

    /** A part of the app that Cairo could not read, kept so the UI can say what is missing. */
    data class Skipped(val kind: String, val reason: String)

    data class Bundle(
        val packageName: String,
        val label: String,
        val versionCode: Long,
        val versionName: String,
        val minSdk: Int,
        val targetSdk: Int,
        val parts: List<Part>,
        val skipped: List<Skipped>,
    ) {
        val totalBytes: Long get() = parts.sumOf { it.size }
        val apkParts: List<Part> get() = parts.filter { it.role == Role.BASE || it.role == Role.SPLIT }
        val obbParts: List<Part> get() = parts.filter { it.role == Role.OBB }
        val extraParts: List<Part> get() = parts.filter { it.role == Role.EXTRA }
        val iconPart: Part? get() = parts.firstOrNull { it.role == Role.ICON }
        val hasExtras: Boolean get() = obbParts.isNotEmpty() || extraParts.isNotEmpty()
    }

    sealed interface Completeness {
        data object Complete : Completeness
        data object MissingBase : Completeness
        data class MissingPart(val entry: String) : Completeness
        data class SizeMismatch(val entry: String) : Completeness
    }

    /** File name shown in the transfer queue and in the receiver's Downloads folder. */
    fun containerName(label: String, versionName: String, packageName: String): String {
        val stem = label
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .ifEmpty { packageName.replace(Regex("[^A-Za-z0-9._-]+"), "_") }
            .take(48)
        val version = versionName
            .replace(Regex("[^A-Za-z0-9._-]+"), "")
            .take(16)
        return if (version.isEmpty()) "$stem.$EXTENSION" else "${stem}_$version.$EXTENSION"
    }

    fun obbEntry(packageName: String, fileName: String): String = "$OBB_PREFIX$packageName/$fileName"

    fun dataEntry(packageName: String, relativePath: String): String = "$DATA_PREFIX$packageName/$relativePath"

    fun apkEntry(fileName: String): String = "$APK_PREFIX${safeSegment(fileName)}"

    /** `main.<versionCode>.<package>.obb`, the name Android expects inside Android/obb/<package>/. */
    fun obbFileName(packageName: String, versionCode: Long, patch: Boolean = false): String =
        (if (patch) "patch" else "main") + ".$versionCode.$packageName.obb"

    /**
     * Destination of an OBB part, relative to `Android/obb/`, or null when the entry does not
     * belong to this package or is not shaped like an OBB.
     */
    fun obbRelativePath(entry: String, packageName: String): String? {
        val prefix = "$OBB_PREFIX$packageName/"
        if (!entry.startsWith(prefix)) return null
        val name = entry.removePrefix(prefix)
        if (name.isEmpty() || name.contains('/')) return null
        val pattern = Regex("^(main|patch)\\.\\d+\\.${Regex.escape(packageName)}\\.obb$")
        return if (pattern.matches(name)) name else null
    }

    /**
     * Destination of an extra data part, relative to `Android/media/<package>/`, or null when the
     * path is unsafe. The caller decides where it actually lands; today that is
     * `Download/Cairo/<label>/`, because Android/data is closed to every app.
     */
    fun extraRelativePath(entry: String, packageName: String): String? {
        val prefix = "$DATA_PREFIX$packageName/"
        if (!entry.startsWith(prefix)) return null
        return safeRelativePath(entry.removePrefix(prefix))
    }

    fun isManifestPart(part: Part, packageName: String): Boolean = when (part.role) {
        Role.BASE, Role.SPLIT -> part.entry.startsWith(APK_PREFIX) &&
            part.entry.lowercase(Locale.ROOT).endsWith(".apk") &&
            safeRelativePath(part.entry.removePrefix(APK_PREFIX)) != null

        Role.OBB -> obbRelativePath(part.entry, packageName) != null
        Role.EXTRA -> extraRelativePath(part.entry, packageName) != null
        Role.ICON -> part.entry == ICON_ENTRY
    }

    /** Install may only proceed when every APK is present and nothing failed verification. */
    fun completeness(bundle: Bundle, verified: Set<String>): Completeness {
        if (bundle.parts.none { it.role == Role.BASE }) return Completeness.MissingBase
        val apks = bundle.apkParts
        val missing = apks.firstOrNull { it.entry !in verified }
        if (missing != null) return Completeness.MissingPart(missing.entry)
        return Completeness.Complete
    }

    fun manifestText(bundle: Bundle): String = buildString {
        appendLine("cairo-bundle $FORMAT_VERSION")
        appendLine("package ${bundle.packageName}")
        appendLine("label ${escape(bundle.label)}")
        appendLine("version-code ${bundle.versionCode}")
        appendLine("version-name ${escape(bundle.versionName)}")
        appendLine("min-sdk ${bundle.minSdk}")
        appendLine("target-sdk ${bundle.targetSdk}")
        bundle.skipped.forEach { appendLine("skip ${escape(it.kind)} ${escape(it.reason)}") }
        bundle.parts.forEach {
            appendLine("part ${it.role.wire} ${it.entry} ${it.size} ${it.sha256}")
        }
    }

    /**
     * Strict parse. Returns null for anything that is not a well formed manifest, so a hostile or
     * corrupted container cannot get a partially trusted bundle into the installer.
     */
    fun parseManifest(text: String): Bundle? {
        if (text.length > MAX_MANIFEST_BYTES) return null
        var format: Int? = null
        var packageName: String? = null
        var label = ""
        var versionCode = 0L
        var versionName = ""
        var minSdk = 0
        var targetSdk = 0
        val parts = ArrayList<Part>()
        val skipped = ArrayList<Skipped>()

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val fields = line.split(' ')
            when (fields.firstOrNull()) {
                "cairo-bundle" -> {
                    if (format != null) return null
                    format = fields.getOrNull(1)?.toIntOrNull() ?: return null
                    if (format != FORMAT_VERSION) return null
                }

                "package" -> {
                    val value = fields.getOrNull(1) ?: return null
                    if (!isPackageName(value)) return null
                    packageName = value
                }

                "label" -> label = unescape(line.removePrefix("label "))
                "version-code" -> versionCode = fields.getOrNull(1)?.toLongOrNull() ?: return null
                "version-name" -> versionName = unescape(line.removePrefix("version-name "))
                "min-sdk" -> minSdk = fields.getOrNull(1)?.toIntOrNull() ?: return null
                "target-sdk" -> targetSdk = fields.getOrNull(1)?.toIntOrNull() ?: return null
                "skip" -> {
                    val kind = fields.getOrNull(1) ?: return null
                    val reason = if (fields.size > 2) {
                        unescape(line.substringAfter("skip ").substringAfter(' '))
                    } else {
                        ""
                    }
                    skipped += Skipped(unescape(kind), reason)
                }

                "part" -> {
                    if (fields.size != 5) return null
                    val role = Role.of(fields[1]) ?: return null
                    val entry = fields[2]
                    val size = fields[3].toLongOrNull() ?: return null
                    val sha = fields[4].lowercase(Locale.ROOT)
                    if (size < 0 || size > MAX_PART_BYTES) return null
                    if (!SHA256.matches(sha)) return null
                    if (parts.any { it.entry == entry }) return null
                    parts += Part(entry, role, size, sha)
                    if (parts.size > MAX_PARTS) return null
                }

                else -> return null
            }
        }

        val pkg = packageName ?: return null
        if (format == null) return null
        if (parts.isEmpty()) return null
        if (parts.sumOf { it.size } > MAX_TOTAL_BYTES) return null
        if (parts.any { !isManifestPart(it, pkg) }) return null
        if (parts.count { it.role == Role.BASE } > 1) return null
        return Bundle(
            packageName = pkg,
            label = label.ifBlank { pkg },
            versionCode = versionCode,
            versionName = versionName,
            minSdk = minSdk,
            targetSdk = targetSdk,
            parts = parts,
            skipped = skipped,
        )
    }

    fun isPackageName(value: String): Boolean =
        value.length in 3..200 &&
            Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$").matches(value)

    private fun safeSegment(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(MAX_NAME_SEGMENT).ifBlank { "part" }

    private fun safeRelativePath(path: String): String? {
        if (path.isEmpty() || path.length > MAX_RELATIVE_PATH) return null
        if (path.startsWith("/") || path.contains('\\')) return null
        if (CONTROL_AND_BIDI.containsMatchIn(path)) return null
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." || it.length > MAX_NAME_SEGMENT }) return null
        return path
    }

    private fun escape(value: String): String = buildString {
        value.forEach { ch ->
            when {
                ch == '%' -> append("%25")
                ch == ' ' -> append("%20")
                ch.code < 0x20 || ch.code == 0x7F -> append('%').append(ch.code.toString(16).padStart(2, '0'))
                else -> append(ch)
            }
        }
    }

    private fun unescape(value: String): String = buildString {
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '%' && i + 2 < value.length) {
                val code = value.substring(i + 1, i + 3).toIntOrNull(16)
                if (code != null) {
                    append(code.toChar())
                    i += 3
                    continue
                }
            }
            append(ch)
            i++
        }
    }
}
