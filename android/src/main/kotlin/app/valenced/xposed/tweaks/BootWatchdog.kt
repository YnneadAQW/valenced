package app.valenced.xposed.tweaks

import android.app.ActivityManager
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import app.valenced.reloadApp
import app.valenced.xposed.BuildConfig
import app.valenced.xposed.ValencedConstants
import app.valenced.xposed.api.registerNativeMethod
import app.valenced.xposed.tweak
import app.valenced.xposed.tweaks.base.appActivity
import app.valenced.xposed.tweaks.base.registerScriptInjector
import app.valenced.xposed.tweaks.plugins.internal.showRecoveryAlert
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Seconds in the foreground that the host's JS gets to run the app. A normal start takes a few. */
private const val STALL_SECONDS = 20

/** Seconds to keep watching a start that stays in the background. */
private const val WATCH_SECONDS = 600

/**
 * Recovers from a start where the host's JS never runs the app, which leaves the splash screen up forever.
 *
 * Clearing the app cache fixes such a start, so the first stall does that with [purgeCaches] and restarts.
 * A second stall in a row shows the recovery options instead, so a start that stays broken can't loop.
 *
 * JS reports a good start with `valenced.app.started`. Only time in the foreground with the launcher activity counts,
 * since the host may load its JS in the background, or for another activity, and run the app much later.
 *
 * Must be the last script injector, so the wait for a development bundle doesn't count.
 */
val bootWatchdog by tweak {
    // Development bundles may predate the report.
    if (BuildConfig.DEBUG) return@tweak

    // Present until a start proves that the purge helped.
    val purged = File(appInfo.dataDir, "${ValencedConstants.FILES_DIR}/stalled_boot")
    val handler = Handler(Looper.getMainLooper())

    val started = AtomicBoolean()
    val foreground = AtomicInteger()
    val watched = AtomicInteger()

    val tick = object : Runnable {
        override fun run() {
            if (started.get()) return

            val act = appActivity?.takeUnless { it.isFinishing }
            val stalled = act != null && isForeground() && foreground.incrementAndGet() >= STALL_SECONDS
            if (!stalled) {
                if (watched.incrementAndGet() < WATCH_SECONDS) handler.postDelayed(this, 1000)
                return
            }

            if (purged.exists()) {
                log.e("Start stalled again after purging caches")
                runCatching {
                    AlertDialog.Builder(act)
                        .setTitle("Valenced")
                        .setMessage("Valenced did not finish starting, and clearing its caches did not help.")
                        .setPositiveButton("Recovery Options") { _, _ -> showRecoveryAlert(act) }
                        .setNegativeButton(android.R.string.cancel) { d, _ -> d.dismiss() }
                        .show()
                }.onFailure { log.e("Unable to show the stalled start dialog", it) }
                return
            }

            log.e("Start stalled, purging caches and restarting")
            try {
                purged.parentFile?.mkdirs()
                purged.createNewFile()
                purgeCaches(File(appInfo.dataDir), File(appInfo.sourceDir))
                reloadApp()
            } catch (e: Throwable) {
                log.e("Unable to recover from the stalled start", e)
            }
        }
    }

    registerNativeMethod("valenced.app.started") {
        started.set(true)
        purged.delete()
        null
    }

    // Runs for every JS load, reloads included. Resets here and not on the main thread, so it can't undo the report.
    registerScriptInjector {
        started.set(false)
        foreground.set(0)
        watched.set(0)
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 1000)
    }
}

private fun isForeground(): Boolean {
    val state = ActivityManager.RunningAppProcessInfo()
    ActivityManager.getMyMemoryState(state)
    return state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
}
