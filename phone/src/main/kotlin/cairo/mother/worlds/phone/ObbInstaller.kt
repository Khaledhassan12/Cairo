package cairo.mother.worlds.phone

import android.content.Context
import android.os.Environment
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

internal sealed interface ObbOutcome {
    data object NothingToPlace : ObbOutcome
    data object Placed : ObbOutcome

    /** Android refused the plain write and no privileged backend was available. */
    data class NeedsManual(
        val packageName: String,
        val reason: String,
        val files: List<String>,
        val triedShizuku: Boolean,
        val triedRoot: Boolean,
    ) : ObbOutcome

    data class Failed(val reason: String) : ObbOutcome
}

/**
 * Puts an app's expansion files where the app expects them: `Android/obb/<package>/`.
 *
 * The ladder is the one the reference installers use, in the same order:
 * 1. a plain write, verified by reading the size back;
 * 2. the same copy through Shizuku or root, which is the only path Android does not block;
 * 3. the truth, handed back to the UI so it can walk the user through doing it by hand.
 */
internal object ObbInstaller {

    fun destinationDir(packageName: String): File =
        File(Environment.getExternalStorageDirectory(), "Android/obb/$packageName")

    suspend fun place(
        context: Context,
        packageName: String,
        obbFiles: List<File>,
        useRoot: Boolean,
        useShizuku: Boolean,
    ): ObbOutcome = withContext(Dispatchers.IO) {
        if (obbFiles.isEmpty()) return@withContext ObbOutcome.NothingToPlace
        if (!CairoBundle.isPackageName(packageName)) {
            return@withContext ObbOutcome.Failed("invalid package name")
        }
        val dest = destinationDir(packageName)

        if (plainCopy(dest, obbFiles)) return@withContext ObbOutcome.Placed

        val privileged = useShizuku || useRoot
        if (privileged && shellCopy(dest, obbFiles, useShizuku)) return@withContext ObbOutcome.Placed

        val reason = when {
            privileged -> "privileged-copy-failed"
            else -> "blocked-by-android"
        }
        ObbOutcome.NeedsManual(
            packageName = packageName,
            reason = reason,
            files = obbFiles.map { it.name },
            triedShizuku = useShizuku,
            triedRoot = useRoot,
        )
    }

    private fun plainCopy(dest: File, files: List<File>): Boolean {
        val created = dest.isDirectory || dest.mkdirs()
        if (!created) return false
        for (file in files) {
            val target = File(dest, file.name)
            val copied = runCatching {
                FileInputStream(file).use { ins ->
                    FileOutputStream(target).use { out -> ins.copyTo(out, 256 * 1024) }
                }
                target.length() == file.length()
            }.getOrDefault(false)
            if (!copied) {
                runCatching { target.delete() }
                return false
            }
        }
        return true
    }

    /**
     * Copies through `sh` running as shell (Shizuku) or root.
     *
     * The bytes are streamed into `cat > path` rather than passed to `cp`: the shell user cannot
     * read Cairo's private cache, so a `cp` from the cache would fail no matter how correct the
     * destination is. Each file is verified by asking the shell for its size afterwards, because
     * the app cannot read the destination to check it itself.
     */
    private fun shellCopy(dest: File, files: List<File>, useShizuku: Boolean): Boolean {
        val dir = quote(dest.absolutePath)
        for (file in files) {
            val target = quote(File(dest, file.name).absolutePath)
            val process = startProcess("mkdir -p $dir && cat > $target && stat -c %s $target", useShizuku)
                ?: return false
            val streamed = runCatching {
                FileInputStream(file).use { ins ->
                    process.outputStream.use { os -> ins.copyTo(os, 256 * 1024) }
                }
                true
            }.getOrDefault(false)
            val output = runCatching { process.inputStream.bufferedReader().readText() }.getOrDefault("")
            val code = runCatching { process.waitFor() }.getOrDefault(-1)
            if (!streamed || code != 0) {
                android.util.Log.w("CairoBundle", "privileged copy failed for ${file.name} (exit=$code)")
                runCatching { process.destroy() }
                return false
            }
            val written = output.lineSequence().mapNotNull { it.trim().toLongOrNull() }.lastOrNull()
            if (written != file.length()) {
                android.util.Log.w("CairoBundle", "privileged copy size mismatch for ${file.name}")
                return false
            }
        }
        return true
    }

    private fun startProcess(script: String, useShizuku: Boolean): Process? = runCatching {
        if (useShizuku) {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java,
            )
            method.isAccessible = true
            method.invoke(null, arrayOf("sh", "-c", script), null, null) as Process
        } else {
            Runtime.getRuntime().exec(arrayOf("su", "-c", script))
        }
    }.getOrNull()

    private fun quote(path: String): String = "'" + path.replace("'", "") + "'"
}
