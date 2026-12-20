package app.valenced.xposed.tweaks

import android.app.ActivityManager
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import java.util.concurrent.atomic.AtomicLong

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

    val purged = File(appInfo.dataDir, "${ValencedConstants.FILES_DIR}/stalled_boot")
    val handler = Handler(Looper.getMainLooper())
    val clock = StartClock(STALL_SECONDS, WATCH_SECONDS)
    val loadedAt = AtomicLong()

    val tick = object : Runnable {
        override fun run() {
            val act = appActivity?.takeUnless { it.isFinishing }
            when (clock.tick(act != null && isForeground())) {
                StartState.Done -> return
                StartState.Waiting -> {
                    handler.postDelayed(this, 1000)
                    return
                }
                StartState.Stalled -> {}
            }

            try {
                if (!purged.markStalled()) {
                    log.e("Start stalled, purging caches and restarting")
                    purgeCaches(File(appInfo.dataDir), File(appInfo.sourceDir))
                    reloadApp()
                    return
                }

                log.e("Start stalled again after purging caches")
                AlertDialog.Builder(act)
                    .setTitle("Valenced")
                    .setMessage("Valenced did not finish starting, and clearing its caches did not help.")
                    .setPositiveButton("Recovery Options") { _, _ -> showRecoveryAlert(act!!) }
                    .setNegativeButton(android.R.string.cancel) { d, _ -> d.dismiss() }
                    .show()
            } catch (e: Throwable) {
                log.e("Unable to recover from the stalled start", e)
            }
        }
    }

    registerNativeMethod("valenced.app.started") {
        clock.markStarted()
        purged.delete()
        log.d("Started ${SystemClock.elapsedRealtime() - loadedAt.get()} ms after the JS load")
        null
    }

    // Runs for every JS load, reloads included. Resets here and not on the main thread, so it can't undo the report.
    registerScriptInjector {
        clock.reset()
        loadedAt.set(SystemClock.elapsedRealtime())
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 1000)
    }
}

internal enum class StartState { Waiting, Stalled, Done }

/**
 * Counts the seconds of one JS load, one [tick] per second.
 *
 * Only foreground seconds count toward a stall. The watch ends after [watchSeconds] of any kind.
 */
internal class StartClock(private val stallSeconds: Int, private val watchSeconds: Int) {
    private val started = AtomicBoolean()
    private val foreground = AtomicInteger()
    private val watched = AtomicInteger()

    /** Starts over for a new JS load. */
    fun reset() {
        started.set(false)
        foreground.set(0)
        watched.set(0)
    }

    /** Ends the watch, JS ran the app. */
    fun markStarted() = started.set(true)

    fun tick(inForeground: Boolean): StartState = when {
        started.get() -> StartState.Done
        inForeground && foreground.incrementAndGet() >= stallSeconds -> StartState.Stalled
        watched.incrementAndGet() < watchSeconds -> StartState.Waiting
        else -> StartState.Done
    }
}

/**
 * Creates the marker of a start that stalled and purged the caches. A good start deletes it.
 *
 * @return Whether the stalled start before this one left the marker, so the purge didn't help.
 */
internal fun File.markStalled(): Boolean {
    if (exists()) return true

    parentFile?.mkdirs()
    createNewFile()
    return false
}

private fun isForeground(): Boolean {
    val state = ActivityManager.RunningAppProcessInfo()
    ActivityManager.getMyMemoryState(state)
    return state.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
}
