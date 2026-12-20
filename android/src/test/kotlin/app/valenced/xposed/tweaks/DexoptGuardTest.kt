package app.valenced.xposed.tweaks

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import kotlin.test.*

/**
 * The dexopt profile block and the cache purge against the real filesystem, laid out like LSPatch's cache directory.
 */
class DexoptGuardTest {
    private val dataDir: File = Files.createTempDirectory("valenced-dexopt-test").toFile()
    private val originDir = File(dataDir, "cache/lspatch/origin").apply { mkdirs() }
    private val apk = File(originDir, "123.apk").apply { writeText("apk") }
    private val oatDir = File(originDir, "oat")
    private val profile = File(oatDir, "123.apk.cur.prof")

    /** A superuser can write read-only files, so no profile ever looks blocked to it. */
    private val superuser = File(dataDir, "probe").run {
        createNewFile()
        setWritable(false, false)
        canWrite().also { delete() }
    }

    @AfterTest
    fun cleanup() {
        dataDir.deleteRecursively()
    }

    private fun compile() {
        File(oatDir, "arm64").mkdirs()
        File(oatDir, "arm64/123.odex").writeText("code")
        File(oatDir, "123.apk.prof").writeText("reference")
        profile.writeText("current")
    }

    @Test
    fun `replaces the profile with an empty read-only file`() {
        assertTrue(blockDexProfile(apk))

        assertTrue(profile.isFile)
        assertEquals(0, profile.length())
        assertEquals(setOf(PosixFilePermission.OWNER_READ), Files.getPosixFilePermissions(profile.toPath()))
    }

    @Test
    fun `deletes the code compiled with the profile`() {
        compile()

        assertTrue(blockDexProfile(apk))

        assertEquals(listOf("123.apk.cur.prof"), oatDir.list()?.toList())
        assertEquals(0, profile.length())
        assertTrue(apk.isFile)
    }

    @Test
    fun `leaves a blocked profile and later dexopt output alone`() {
        if (superuser) return
        blockDexProfile(apk)
        File(oatDir, "arm64").mkdirs()
        val verified = File(oatDir, "arm64/123.vdex").apply { writeText("verified") }

        assertFalse(blockDexProfile(apk))
        assertTrue(verified.isFile)
    }

    @Test
    fun `purge deletes the Valenced caches and compiled code only`() {
        compile()
        val moduleOat = File(dataDir, "cache/lspatch/app.valenced/oat/arm64").apply { mkdirs() }
        val moduleApk = File(dataDir, "cache/lspatch/app.valenced/456.apk").apply { writeText("apk") }
        val valencedCache = File(dataDir, "cache/valenced").apply { mkdirs() }
        File(valencedCache, "modules.358015").writeText("cache")
        val other = File(dataDir, "cache/http/entry").apply { parentFile!!.mkdirs(); writeText("discord") }

        purgeCaches(dataDir, apk)

        assertFalse(valencedCache.exists())
        assertFalse(moduleOat.parentFile!!.exists())
        assertEquals(listOf("123.apk.cur.prof"), oatDir.list()?.toList())
        assertTrue(apk.isFile)
        assertTrue(moduleApk.isFile)
        assertTrue(other.isFile)
    }

    @Test
    fun `purge leaves the profile of an installed host alone`() {
        val installed = File(Files.createTempDirectory("valenced-installed").toFile(), "base.apk")
        try {
            purgeCaches(dataDir, installed)
            assertFalse(File(installed.parentFile, "oat").exists())
        } finally {
            installed.parentFile!!.deleteRecursively()
        }
    }
}
