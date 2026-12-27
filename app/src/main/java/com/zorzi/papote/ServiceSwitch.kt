package com.zorzi.papote

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityManager

/**
 * Keeps the accessibility service on. Android turns it off after an update, a
 * crash, or when an OEM battery manager kills the app; with WRITE_SECURE_SETTINGS
 * (granted once over adb) Papote writes it back into the secure settings.
 */
object ServiceSwitch {
    /** How long Android may take to bind a service once listed, longer at boot or after an update. */
    private const val GRACE_MS = 5_000L

    /** Android reads the setting when notified, so two writes in a row can look like none to it. */
    private const val GAP_MS = 1_000L

    /** How long Android takes to bind the service again after a restart, with some margin. */
    private const val BIND_MS = 2_000L

    private val main = Handler(Looper.getMainLooper())

    /** Callers waiting for the check under way; empty when none is. Main thread only. */
    private val waiting = mutableListOf<() -> Unit>()

    private fun component(context: Context) = ComponentName(context, DictationService::class.java)

    /** Compares components, not strings: the setting may hold the short or the long form. */
    private fun isMe(context: Context, name: String?) =
        name != null && ComponentName.unflattenFromString(name) == component(context)

    /** The setting's entries as written, so other services keep their form and their order. */
    private fun entries(context: Context): List<String> =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').filter { it.isNotBlank() }

    private fun write(context: Context, list: List<String>) {
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.joinToString(":"))
    }

    /** Writes [list], with the service added at the end unless it holds it already. */
    private fun switchOn(context: Context, list: List<String> = entries(context)) {
        write(context, if (list.any { isMe(context, it) }) list else list + component(context).flattenToString())
        Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
    }

    private fun isListed(context: Context) = entries(context).any { isMe(context, it) }

    /** The manager lists only the services Android is bound to. */
    private fun isRunning(context: Context) =
        context.getSystemService(AccessibilityManager::class.java)
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { isMe(context, it.id) }

    /** Listed and bound: after a crash, Android can leave the service listed and never bind it again. */
    fun isOn(context: Context) = isListed(context) && isRunning(context)

    fun canSwitchOn(context: Context) =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /**
     * True when the service is on, or is being switched back on. [done] runs on the main thread once
     * that has settled, for callers that read [isOn] again or keep the process alive until then.
     * Main thread only.
     */
    fun ensureOn(context: Context, done: () -> Unit = {}): Boolean {
        if (isOn(context)) {
            done()
            return true
        }
        if (!canSwitchOn(context)) {
            done()
            return false
        }
        waiting += done
        if (waiting.size > 1) return true // a check is already under way
        val app = context.applicationContext
        return try {
            if (!isListed(app)) switchOn(app)
            // Android binds a listed service by itself, a moment later: at boot, after an update, or
            // just after the write above. Restarting it before then would only undo a bind under way.
            later(GRACE_MS) { if (isListed(app) && !isRunning(app)) restart(app) else settle() }
            true
        } catch (e: SecurityException) {
            settle()
            false
        }
    }

    /**
     * Restarts the service even when it looks on: Android can keep it bound but cut off, never
     * showing the bubble, and [isOn] can't tell. False without the permission to. [done] runs on
     * the main thread once Android has had time to bind it again. Main thread only.
     */
    fun forceRestart(context: Context, done: () -> Unit): Boolean {
        if (!canSwitchOn(context)) return false
        waiting += done
        if (waiting.size > 1) return true // a check is already under way, and restarts it if need be
        return try {
            restart(context.applicationContext)
            true
        } catch (e: SecurityException) {
            waiting.clear()
            false
        }
    }

    /**
     * Unlists the service, then lists it again in its place, as switching it off and on in the
     * Accessibility settings does: Android binds it afresh, even after giving up on it after a crash.
     */
    private fun restart(app: Context) {
        val before = entries(app)
        val others = before.filterNot { isMe(app, it) }
        write(app, others)
        later(GAP_MS) {
            // Back as it was, unless something else changed the setting meanwhile.
            val now = entries(app)
            switchOn(app, if (now == others) before else now)
            // Settled once bound, so that callers read it as on.
            later(BIND_MS) { settle() }
        }
    }

    /** Runs in the service's process: an exception there would crash the service, so it ends the check. */
    private fun later(delay: Long, block: () -> Unit) {
        main.postDelayed({
            try {
                block()
            } catch (e: RuntimeException) {
                settle()
            }
        }, delay)
    }

    private fun settle() {
        val callers = waiting.toList()
        waiting.clear()
        callers.forEach { it() }
    }
}

/** Every 15 minutes, switches the service back on if it was turned off. */
class Watchdog : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        // Keeps the process alive until the check settles: a restart cut halfway leaves the service off.
        ServiceSwitch.ensureOn(this) { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private const val JOB_ID = 1

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(JOB_ID) != null) return
            scheduler.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(context, Watchdog::class.java))
                    .setPeriodic(15 * 60 * 1000L)
                    .setPersisted(true)
                    .build()
            )
        }
    }
}

/** After a reboot or an update, the moments Android most often drops the service. */
class StartupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        // No goAsync: Android itself binds listed services again after a reboot or an update, so the
        // check rarely restarts anything here, and it would hold up the other apps' boot receivers.
        ServiceSwitch.ensureOn(context)
        Watchdog.schedule(context)
    }

    private companion object {
        val ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}
