package app.valenced.xposed.tweaks

import app.valenced.xposed.tweak
import java.io.File

/**
 * Stops dexopt from compiling the host's code.
 *
 * LSPatch runs the host from an APK it unpacks into the cache directory, and the system treats that APK as a secondary
 * dex file. Background dexopt compiles it with the profile next to it, and compiled callers inline hooked methods, so
 * those hooks stop firing. LSPatch only blocks the primary profile.
 *
 * Code compiled before the block stays loaded until the next launch.
 */
val dexoptGuard by tweak {
    val apk = File(appInfo.sourceDir)
    if (!apk.isUnpackedIn(File(appInfo.dataDir))) return@tweak

    if (blockDexProfile(apk)) log.i("Blocked the dexopt profile of ${apk.name}")
}

/** Whether LSPatch unpacked this APK. The system owns the profiles of an installed one. */
private fun File.isUnpackedIn(dataDir: File) = path.startsWith(dataDir.path + File.separator)

/**
 * Replaces the secondary dex profile of [apk] with an empty read-only file, like LSPatch does for the primary one.
 * Without a profile, dexopt verifies the APK and compiles nothing.
 *
 * Deletes the whole `oat` directory first, since it also holds the reference profile and the code compiled with it.
 *
 * @return Whether the profile had to be blocked.
 */
internal fun blockDexProfile(apk: File): Boolean {
    val oatDir = File(apk.parentFile, "oat")
    val profile = File(oatDir, "${apk.name}.cur.prof")
    if (profile.isFile && profile.length() == 0L && !profile.canWrite()) return false

    oatDir.deleteRecursively()
    oatDir.mkdirs()
    profile.createNewFile()
    profile.setWritable(false, false)
    profile.setReadable(false, false)
    profile.setReadable(true, true)
    return true
}
