package cairo.mother.worlds.phone

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Reading and writing the Cairo bundle container described in [CairoBundle].
 *
 * No Android dependency here on purpose: the container rules are the part that must be proven by
 * tests, and they are proven on the JVM.
 */
internal object CairoBundleZip {

    private const val BUFFER = 64 * 1024
    private const val MAX_ENTRIES = CairoBundle.MAX_PARTS * 2 + 32

    data class SourcePart(
        val entry: String,
        val role: CairoBundle.Role,
        val file: File,
    )

    data class ExtractResult(
        /** Declared parts that were extracted and verified, keyed by their entry name. */
        val files: Map<String, File>,
        /** Entries whose size and SHA-256 both matched the manifest. */
        val verified: Set<String>,
    )

    /** Reads just the manifest out of a container, without touching the rest of the archive. */
    fun readManifest(input: InputStream): CairoBundle.Bundle? {
        var bytes: ByteArray? = null
        ZipInputStream(input.buffered(BUFFER)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.isDirectory) {
                    zis.closeEntry()
                    continue
                }
                if (entry.name == CairoBundle.MANIFEST_ENTRY) {
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(BUFFER)
                    var read = 0L
                    while (true) {
                        val n = zis.read(buf)
                        if (n <= 0) break
                        read += n
                        if (read > CairoBundle.MAX_MANIFEST_BYTES) return null
                        out.write(buf, 0, n)
                    }
                    bytes = out.toByteArray()
                    break
                }
                zis.closeEntry()
            }
        }
        val text = bytes?.toString(Charsets.UTF_8) ?: return null
        return CairoBundle.parseManifest(text)
    }

    fun readManifest(file: File): CairoBundle.Bundle? = runCatching {
        FileInputStream(file).use { readManifest(it) }
    }.getOrNull()

    /**
     * Writes the container. Entries are streamed one at a time, each one hashed as it is written,
     * and the manifest is written last because it carries those hashes.
     *
     * Returns the manifest that was written, or null when anything failed (the half written
     * container is removed in that case).
     */
    fun write(
        dest: File,
        packageName: String,
        label: String,
        versionCode: Long,
        versionName: String,
        minSdk: Int,
        targetSdk: Int,
        sources: List<SourcePart>,
        skipped: List<CairoBundle.Skipped>,
        onProgress: (written: Long, total: Long) -> Unit = { _, _ -> },
    ): CairoBundle.Bundle? {
        if (sources.isEmpty()) return null
        val total = sources.sumOf { it.file.length().coerceAtLeast(0L) }
        if (total > CairoBundle.MAX_TOTAL_BYTES) return null
        dest.parentFile?.mkdirs()
        val parts = ArrayList<CairoBundle.Part>(sources.size)
        var written = 0L
        var result: CairoBundle.Bundle? = null
        try {
            ZipOutputStream(FileOutputStream(dest).buffered(BUFFER)).use { zos ->
                val buf = ByteArray(BUFFER)
                for (source in sources) {
                    if (!source.file.isFile) continue
                    val digest = MessageDigest.getInstance("SHA-256")
                    var size = 0L
                    zos.putNextEntry(ZipEntry(source.entry))
                    FileInputStream(source.file).use { ins ->
                        while (true) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            size += n
                            if (size > CairoBundle.MAX_PART_BYTES) throw IOException("part too large")
                            digest.update(buf, 0, n)
                            zos.write(buf, 0, n)
                            written += n
                            onProgress(written, total)
                        }
                    }
                    zos.closeEntry()
                    parts += CairoBundle.Part(
                        entry = source.entry,
                        role = source.role,
                        size = size,
                        sha256 = digest.digest().toHex(),
                    )
                }
                if (parts.none { it.role == CairoBundle.Role.BASE }) throw IOException("no base apk")
                val bundle = CairoBundle.Bundle(
                    packageName = packageName,
                    label = label,
                    versionCode = versionCode,
                    versionName = versionName,
                    minSdk = minSdk,
                    targetSdk = targetSdk,
                    parts = parts,
                    skipped = skipped,
                )
                val manifest = CairoBundle.manifestText(bundle).toByteArray(Charsets.UTF_8)
                if (manifest.size > CairoBundle.MAX_MANIFEST_BYTES) throw IOException("manifest too large")
                zos.putNextEntry(ZipEntry(CairoBundle.MANIFEST_ENTRY))
                zos.write(manifest)
                zos.closeEntry()
                result = bundle
            }
            return result
        } catch (_: Throwable) {
            runCatching { dest.delete() }
            return null
        }
    }

    /**
     * Extracts only the parts the manifest declares, verifying each one's size and SHA-256 as it
     * is written. Anything else in the archive is drained and ignored, so a container cannot smuggle
     * extra files past the manifest. Returns null when the archive itself is unusable.
     */
    fun extract(input: InputStream, destDir: File, bundle: CairoBundle.Bundle): ExtractResult? {
        if (!destDir.exists() && !destDir.mkdirs()) return null
        val declared = bundle.parts.associateBy { it.entry }
        val files = LinkedHashMap<String, File>()
        val verified = LinkedHashSet<String>()
        var entryCount = 0
        var totalWritten = 0L
        val buf = ByteArray(BUFFER)
        try {
            ZipInputStream(input.buffered(BUFFER)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (++entryCount > MAX_ENTRIES) throw IOException("too many entries")
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }
                    val part = declared[entry.name]
                    if (part == null) {
                        // Not declared by the manifest: drain without writing.
                        while (zis.read(buf) > 0) {
                            // discard
                        }
                        zis.closeEntry()
                        continue
                    }
                    val target = File(destDir, safeLocalName(entry.name))
                    target.parentFile?.mkdirs()
                    val digest = MessageDigest.getInstance("SHA-256")
                    var size = 0L
                    FileOutputStream(target).use { out ->
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            size += n
                            if (size > part.size) throw IOException("part larger than declared")
                            totalWritten += n
                            if (totalWritten > CairoBundle.MAX_TOTAL_BYTES) throw IOException("bundle too large")
                            digest.update(buf, 0, n)
                            out.write(buf, 0, n)
                        }
                    }
                    zis.closeEntry()
                    if (size == part.size && digest.digest().toHex() == part.sha256) {
                        files[entry.name] = target
                        verified += entry.name
                    } else {
                        runCatching { target.delete() }
                    }
                }
            }
            return ExtractResult(files, verified)
        } catch (_: Throwable) {
            return null
        }
    }

    /**
     * Pulls just the icon out of a container and stops reading as soon as it has it, so a 2 GB
     * bundle does not have to be read to the end to draw one row in the queue.
     */
    fun readIcon(input: InputStream, bundle: CairoBundle.Bundle, dest: File): Boolean {
        val iconPart = bundle.iconPart ?: return false
        val buf = ByteArray(BUFFER)
        try {
            ZipInputStream(input.buffered(BUFFER)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: return false
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }
                    if (entry.name != iconPart.entry) {
                        zis.closeEntry()
                        continue
                    }
                    dest.parentFile?.mkdirs()
                    var size = 0L
                    FileOutputStream(dest).use { out ->
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            size += n
                            if (size > iconPart.size) return false
                            out.write(buf, 0, n)
                        }
                    }
                    return size == iconPart.size
                }
            }
        } catch (_: Throwable) {
            return false
        }
    }

    /** Flat, collision free name inside the temp folder; the manifest entry is what identifies it. */
    private fun safeLocalName(entry: String): String =
        entry.replace(Regex("[^A-Za-z0-9._-]"), "_").take(96)

    private fun ByteArray.toHex(): String = buildString(size * 2) {
        for (b in this@toHex) {
            val v = b.toInt() and 0xFF
            append(HEX[v ushr 4])
            append(HEX[v and 0x0F])
        }
    }

    private val HEX = "0123456789abcdef".toCharArray()
}
