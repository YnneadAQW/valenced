package app.valenced.xposed.tweaks.base

import android.app.Activity
import android.app.AndroidAppHelper
import android.app.Application
import android.content.Context
import android.os.Bundle
import app.valenced.xposed.Tweak
import app.valenced.xposed.hook
import app.valenced.xposed.method
import app.valenced.xposed.tweak
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

@Volatile
private var contextRef = WeakReference<Context>(null)

@Volatile
private var activityRef = WeakReference<Activity>(null)

/** Guards both subscriber lists so a concurrent subscribe can't be lost mid-drain. */
private val subscriberLock = Any()
private val contextSubscribers = mutableListOf<(Context) -> Unit>()
private val activitySubscribers = mutableListOf<(Activity) -> Unit>()

private val activityHooked = AtomicBoolean(false)

/**
 * Captures [Context] (from the host Application's `attachBaseContext`) and [Activity] (from the launcher activity's
 * `onCreate`), so other tweaks can use [withAppContext]/[withAppActivity] to await them.
 *
 * The launcher activity is resolved from the package manager, since its class name isn't stable across Discord versions.
 *
 * Neither capture may depend on a hook alone, see [ensureAppContext] and [LauncherActivityCallbacks].
 */
val lifecycleSupport by tweak {
    // Since we updated LSPatch, dexopt now compiles the host's code, inlining ContextWrapper.attachBaseContext into its super calls, so the hook never fires.
    // We need to hook the host's own override, since the framework reaches it through a virtual call, so it won't be inlined.
    val appClass = appInfo.className?.let { classLoader.loadClass(it) } ?: Application::class.java
    val attachBaseContext = generateSequence(appClass) { it.superclass }
        .firstNotNullOf { runCatching { it.method("attachBaseContext", Context::class.java) }.getOrNull() }

    log.d("Hooking ${attachBaseContext.declaringClass.name}.attachBaseContext")
    attachBaseContext.hook {
        after { onContext(thisObject as Context) }
    }
}

private fun Tweak.onContext(ctx: Context) {
    contextRef = WeakReference(ctx)
    log.i("Got Context")
    drainContextSubscribers(ctx)

    if (activityHooked.compareAndSet(false, true)) {
        try {
            hookLauncherActivity(ctx)
        } catch (e: Throwable) {
            log.e("Failed to hook the launcher activity", e)
        }
    }
}

/**
 * Captures the running Application as [Context] if the `attachBaseContext` hook never fired.
 *
 * Bridge methods registered in [withAppContext] must exist before the host's JS runs. JS that calls a missing one
 * throws while the host bundle loads, and the app stays on its splash screen.
 *
 * Only valid once the host created its Application. Subscribers run on the calling thread.
 */
internal fun Tweak.ensureAppContext() {
    if (contextRef.get() != null) return

    val app = runCatching { AndroidAppHelper.currentApplication() }.getOrNull()
    if (app == null) {
        log.e("No Context, and no Application to take it from")
        return
    }

    log.w("attachBaseContext hook never fired, using the current Application")
    onContext(app)
}

private fun Tweak.onActivity(act: Activity) {
    if (activityRef.get() === act) return

    activityRef = WeakReference(act)
    log.i("Got Activity")

    if (contextRef.get() == null) {
        contextRef = WeakReference(act)
        log.w("Activity created before Context; process may have been recreated")
        drainContextSubscribers(act)
    }
    drainActivitySubscribers(act)
}

/**
 * Captures the launcher activity through the framework, for when its `onCreate` hook doesn't fire.
 *
 * `onActivityPostCreated` runs right after `onCreate` returns, at the same point as the hook. It only exists on API 29+,
 * so `onActivityStarted` covers older versions, and activities created before registration.
 */
private class LauncherActivityCallbacks(
    private val name: String,
    private val onLauncherActivity: (Activity) -> Unit,
) : Application.ActivityLifecycleCallbacks {
    private fun capture(activity: Activity) {
        if (activity.javaClass.name == name) onLauncherActivity(activity)
    }

    override fun onActivityPostCreated(activity: Activity, savedInstanceState: Bundle?) = capture(activity)
    override fun onActivityStarted(activity: Activity) = capture(activity)
    override fun onActivityResumed(activity: Activity) = capture(activity)

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}

private fun Tweak.hookLauncherActivity(ctx: Context) {
    val name = try {
        launcherActivityName(ctx)
    } catch (e: Throwable) {
        log.e("Unable to resolve the launcher activity", e)
        return
    }

    // During attachBaseContext, the Application is the Context itself, and applicationContext is still null.
    val app = ctx as? Application ?: ctx.applicationContext as? Application
    if (app != null) app.registerActivityLifecycleCallbacks(LauncherActivityCallbacks(name) { onActivity(it) })
    else log.w("No Application to register activity callbacks on")

    // The nearest declaration may belong to a superclass, so filter by the exact class.
    var cls: Class<*>? = classLoader.loadClass(name)
    var onCreate: Method? = null
    while (cls != null && onCreate == null) {
        val current = cls
        onCreate = runCatching { current.method("onCreate", Bundle::class.java) }.getOrNull()
        cls = current.superclass
    }

    if (onCreate == null) {
        log.e("No onCreate found for launcher activity $name")
        return
    }

    log.i("Hooking launcher activity $name (onCreate in ${onCreate.declaringClass.name})")
    onCreate.hook {
        after {
            if (thisObject?.javaClass?.name != name) return@after
            onActivity(thisObject as Activity)
        }
    }
}

/** Returns the class name of the activity that the launcher intent resolves to, following activity aliases. */
private fun launcherActivityName(ctx: Context): String {
    val pm = ctx.packageManager
    val intent = pm.getLaunchIntentForPackage(ctx.packageName)
        ?: error("No launch intent for ${ctx.packageName}")
    val info = pm.resolveActivity(intent, 0)?.activityInfo
        ?: error("Launch intent for ${ctx.packageName} doesn't resolve")
    return info.targetActivity ?: info.name
}

// Subscribers are removed before they run, so one throwing must not skip the rest.
private fun Tweak.drainContextSubscribers(ctx: Context) {
    val pending = synchronized(subscriberLock) {
        val copy = contextSubscribers.toList()
        contextSubscribers.clear()
        copy
    }
    for (s in pending) {
        try {
            s(ctx)
        } catch (e: Throwable) {
            log.e("Context subscriber threw", e)
        }
    }
}

private fun Tweak.drainActivitySubscribers(act: Activity) {
    val pending = synchronized(subscriberLock) {
        val copy = activitySubscribers.toList()
        activitySubscribers.clear()
        copy
    }
    for (s in pending) {
        try {
            s(act)
        } catch (e: Throwable) {
            log.e("Activity subscriber threw", e)
        }
    }
}

/** Tweak or plugin code should use [app.valenced.xposed.api.HostScope.withAppContext] instead. */
fun withAppContext(block: (Context) -> Unit) {
    val ctx = synchronized(subscriberLock) {
        contextRef.get() ?: run {
            contextSubscribers += block
            return
        }
    }
    block(ctx)
}

/** The launcher activity, if this process created it yet. */
internal val appActivity: Activity? get() = activityRef.get()

/** Tweak or plugin code should use [app.valenced.xposed.api.HostScope.withAppActivity] instead. */
fun withAppActivity(block: (Activity) -> Unit) {
    val act = synchronized(subscriberLock) {
        activityRef.get() ?: run {
            activitySubscribers += block
            return
        }
    }
    block(act)
}
