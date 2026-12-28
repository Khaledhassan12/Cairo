package cairo.mother.worlds.phone

import java.io.File
import java.io.FileInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CairoBundleTest {

    private fun sample(
        packageName: String = "com.example.game",
        parts: List<CairoBundle.Part> = listOf(
            CairoBundle.Part("apk/base.apk", CairoBundle.Role.BASE, 1_000L, "a".repeat(64)),
            CairoBundle.Part(
                "apk/split_config.arm64_v8a.apk",
                CairoBundle.Role.SPLIT,
                500L,
                "b".repeat(64),
            ),
            CairoBundle.Part(
                "cairo/obb/com.example.game/main.10405.com.example.game.obb",
                CairoBundle.Role.OBB,
                2_000L,
                "c".repeat(64),
            ),
            CairoBundle.Part(
                "cairo/data/com.example.game/saves/slot1.dat",
                CairoBundle.Role.EXTRA,
                42L,
                "d".repeat(64),
            ),
            CairoBundle.Part(CairoBundle.ICON_ENTRY, CairoBundle.Role.ICON, 2_048L, "e".repeat(64)),
        ),
        skipped: List<CairoBundle.Skipped> = listOf(
            CairoBundle.Skipped("app-data", "blocked-by-android"),
        ),
    ) = CairoBundle.Bundle(
        packageName = packageName,
        label = "Example Game",
        versionCode = 10_405L,
        versionName = "1.4.5",
        minSdk = 24,
        targetSdk = 34,
        parts = parts,
        skipped = skipped,
    )

    @Test
    fun `manifest round trips`() {
        val original = sample()
        val text = CairoBundle.manifestText(original)
        val parsed = CairoBundle.parseManifest(text)

        assertNotNull(parsed)
        requireNotNull(parsed)
        assertEquals(original.packageName, parsed.packageName)
        assertEquals(original.label, parsed.label)
        assertEquals(original.versionCode, parsed.versionCode)
        assertEquals(original.versionName, parsed.versionName)
        assertEquals(original.minSdk, parsed.minSdk)
        assertEquals(original.targetSdk, parsed.targetSdk)
        assertEquals(original.parts, parsed.parts)
        assertEquals(original.skipped, parsed.skipped)
        assertEquals(5_590L, parsed.totalBytes)
        assertEquals(2, parsed.apkParts.size)
        assertEquals(1, parsed.obbParts.size)
        assertEquals(1, parsed.extraParts.size)
        assertEquals(CairoBundle.ICON_ENTRY, parsed.iconPart?.entry)
        assertTrue(parsed.hasExtras)
    }

    @Test
    fun `label with spaces and percent survives the round trip`() {
        val bundle = sample().copy(label = "100% Game Play")
        val parsed = CairoBundle.parseManifest(CairoBundle.manifestText(bundle))
        assertEquals("100% Game Play", parsed?.label)
    }

    @Test
    fun `manifest without a version line is rejected`() {
        val text = CairoBundle.manifestText(sample())
            .lineSequence()
            .filterNot { it.startsWith("cairo-bundle") }
            .joinToString("\n")
        assertNull(CairoBundle.parseManifest(text))
    }

    @Test
    fun `manifest from another format version is rejected`() {
        val text = CairoBundle.manifestText(sample()).replaceFirst("cairo-bundle 1", "cairo-bundle 2")
        assertNull(CairoBundle.parseManifest(text))
    }

    @Test
    fun `unknown role is rejected`() {
        val text = CairoBundle.manifestText(sample())
            .replaceFirst("part extra", "part payload")
        assertNull(CairoBundle.parseManifest(text))
    }

    @Test
    fun `bad hash is rejected`() {
        val text = CairoBundle.manifestText(sample())
            .replaceFirst("a".repeat(64), "not-a-hash")
        assertNull(CairoBundle.parseManifest(text))
    }

    @Test
    fun `duplicate part entry is rejected`() {
        val text = CairoBundle.manifestText(sample()) +
            "part split apk/base.apk 10 ${"f".repeat(64)}\n"
        assertNull(CairoBundle.parseManifest(text))
    }

    @Test
    fun `part above the size limit is rejected`() {
        val text = CairoBundle.manifestText(sample())
            .replaceFirst(" 2000 ", " ${CairoBundle.MAX_PART_BYTES + 1} ")
        assertNull(CairoBundle.parseManifest(text))
    }

    @Test
    fun `too many parts are rejected`() {
        val parts = (0 until CairoBundle.MAX_PARTS + 1).map {
            CairoBundle.Part("apk/split_$it.apk", CairoBundle.Role.SPLIT, 1L, "b".repeat(64))
        }
        val text = CairoBundle.manifestText(sample(parts = parts))
        assertNull(CairoBundle.parseManifest(text))
    }

    @Test
    fun `obb of another package is rejected`() {
        val text = CairoBundle.manifestText(sample())
            .replaceFirst(
                "cairo/obb/com.example.game/main.10405.com.example.game.obb",
                "cairo/obb/com.other.game/main.10405.com.other.game.obb",
            )
        assertNull(CairoBundle.parseManifest(text))
    }

    @Test
    fun `obb with a traversing name is rejected`() {
        assertNull(
            CairoBundle.obbRelativePath(
                "cairo/obb/com.example.game/../com.example.game/main.1.com.example.game.obb",
                "com.example.game",
            ),
        )
        assertNull(
            CairoBundle.obbRelativePath(
                "cairo/obb/com.example.game/../../main.1.com.example.game.obb",
                "com.example.game",
            ),
        )
    }

    @Test
    fun `obb destination keeps only the plain file name`() {
        assertEquals(
            "main.10405.com.example.game.obb",
            CairoBundle.obbRelativePath(
                "cairo/obb/com.example.game/main.10405.com.example.game.obb",
                "com.example.game",
            ),
        )
        assertEquals(
            "patch.10405.com.example.game.obb",
            CairoBundle.obbRelativePath(
                "cairo/obb/com.example.game/patch.10405.com.example.game.obb",
                "com.example.game",
            ),
        )
        assertNull(
            CairoBundle.obbRelativePath(
                "cairo/obb/com.example.game/notes.obb",
                "com.example.game",
            ),
        )
    }

    @Test
    fun `extra data path cannot escape its package folder`() {
        assertEquals(
            "saves/slot1.dat",
            CairoBundle.extraRelativePath(
                "cairo/data/com.example.game/saves/slot1.dat",
                "com.example.game",
            ),
        )
        assertNull(
            CairoBundle.extraRelativePath(
                "cairo/data/com.example.game/../../shared_prefs/x.xml",
                "com.example.game",
            ),
        )
        assertNull(
            CairoBundle.extraRelativePath(
                "cairo/data/com.example.game//etc/passwd",
                "com.example.game",
            ),
        )
        assertNull(
            CairoBundle.extraRelativePath(
                "cairo/data/com.example.game/",
                "com.example.game",
            ),
        )
        assertNull(
            CairoBundle.extraRelativePath(
                "cairo/data/com.other.game/saves/slot1.dat",
                "com.example.game",
            ),
        )
    }

    @Test
    fun `manifest with a traversing apk entry is rejected`() {
        val text = CairoBundle.manifestText(sample())
            .replaceFirst("apk/base.apk", "apk/../../base.apk")
        assertNull(CairoBundle.parseManifest(text))
    }

    @Test
    fun `install needs the base apk`() {
        val bundle = sample().copy(
            parts = listOf(
                CairoBundle.Part("apk/split_config.arm64_v8a.apk", CairoBundle.Role.SPLIT, 1L, "b".repeat(64)),
            ),
        )
        assertEquals(CairoBundle.Completeness.MissingBase, CairoBundle.completeness(bundle, emptySet()))
    }

    @Test
    fun `install needs every split verified`() {
        val bundle = sample()
        val onlyBase = setOf("apk/base.apk")
        assertEquals(
            CairoBundle.Completeness.MissingPart("apk/split_config.arm64_v8a.apk"),
            CairoBundle.completeness(bundle, onlyBase),
        )
        assertEquals(
            CairoBundle.Completeness.Complete,
            CairoBundle.completeness(bundle, setOf("apk/base.apk", "apk/split_config.arm64_v8a.apk")),
        )
    }

    @Test
    fun `container name is safe and carries the version`() {
        assertEquals(
            "Example_Game_1.4.5.cairo",
            CairoBundle.containerName("Example Game", "1.4.5", "com.example.game"),
        )
        assertEquals(
            "com.example.game.cairo",
            CairoBundle.containerName("***", "", "com.example.game"),
        )
    }

    @Test
    fun `obb file name follows the Android convention`() {
        assertEquals(
            "main.10405.com.example.game.obb",
            CairoBundle.obbFileName("com.example.game", 10_405L),
        )
        assertEquals(
            "patch.10405.com.example.game.obb",
            CairoBundle.obbFileName("com.example.game", 10_405L, patch = true),
        )
    }

    @Test
    fun `package names are validated`() {
        assertTrue(CairoBundle.isPackageName("com.example.game"))
        assertTrue(!CairoBundle.isPackageName("game"))
        assertTrue(!CairoBundle.isPackageName("com.example.game/../x"))
        assertTrue(!CairoBundle.isPackageName("com..game"))
    }

    @Test
    fun `container round trip keeps the parts and verifies them`() {
        val dir = kotlin.io.path.createTempDirectory("cairo-bundle").toFile()
        val base = File(dir, "base.apk").apply { writeBytes(ByteArray(4_096) { it.toByte() }) }
        val split = File(dir, "split_config.arm64_v8a.apk").apply { writeBytes(ByteArray(1_024) { 7 }) }
        val obb = File(dir, "main.10405.com.example.game.obb").apply { writeBytes(ByteArray(8_192) { 3 }) }
        val container = File(dir, "Example.cairo")

        val written = CairoBundleZip.write(
            dest = container,
            packageName = "com.example.game",
            label = "Example Game",
            versionCode = 10_405L,
            versionName = "1.4.5",
            minSdk = 24,
            targetSdk = 34,
            sources = listOf(
                CairoBundleZip.SourcePart(CairoBundle.apkEntry("base.apk"), CairoBundle.Role.BASE, base),
                CairoBundleZip.SourcePart(CairoBundle.apkEntry(split.name), CairoBundle.Role.SPLIT, split),
                CairoBundleZip.SourcePart(
                    CairoBundle.obbEntry("com.example.game", obb.name),
                    CairoBundle.Role.OBB,
                    obb,
                ),
            ),
            skipped = listOf(CairoBundle.Skipped("app-data", "blocked-by-android")),
        )

        assertNotNull(written)
        requireNotNull(written)
        assertEquals(3, written.parts.size)
        assertEquals(13_312L, written.totalBytes)

        val manifest = CairoBundleZip.readManifest(container)
        requireNotNull(manifest)
        assertEquals("com.example.game", manifest.packageName)
        assertEquals(1, manifest.skipped.size)

        val out = File(dir, "out")
        val extracted = FileInputStream(container).use { CairoBundleZip.extract(it, out, manifest) }
        requireNotNull(extracted)
        assertEquals(3, extracted.verified.size)
        assertEquals(
            CairoBundle.Completeness.Complete,
            CairoBundle.completeness(manifest, extracted.verified),
        )
        assertEquals(8_192L, extracted.files[CairoBundle.obbEntry("com.example.game", obb.name)]?.length())
    }

    @Test
    fun `a part that does not match its hash is not verified`() {
        val dir = kotlin.io.path.createTempDirectory("cairo-bundle-tamper").toFile()
        val base = File(dir, "base.apk").apply { writeBytes(ByteArray(1_024) { 1 }) }
        val container = File(dir, "Tampered.cairo")
        val written = CairoBundleZip.write(
            dest = container,
            packageName = "com.example.game",
            label = "Example Game",
            versionCode = 1L,
            versionName = "1.0",
            minSdk = 24,
            targetSdk = 34,
            sources = listOf(
                CairoBundleZip.SourcePart(CairoBundle.apkEntry("base.apk"), CairoBundle.Role.BASE, base),
            ),
            skipped = emptyList(),
        )
        requireNotNull(written)

        val lying = written.copy(parts = written.parts.map { it.copy(sha256 = "0".repeat(64)) })
        val out = File(dir, "out")
        val extracted = FileInputStream(container).use { CairoBundleZip.extract(it, out, lying) }
        requireNotNull(extracted)
        assertTrue(extracted.verified.isEmpty())
        assertEquals(
            CairoBundle.Completeness.MissingPart(CairoBundle.apkEntry("base.apk")),
            CairoBundle.completeness(lying, extracted.verified),
        )
    }
}
