package com.github.kr328.clash.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.AlarmManagerCompat
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.compat.startForegroundServiceCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.componentName
import com.github.kr328.clash.common.util.setUUID
import com.github.kr328.clash.common.util.uuid
import com.github.kr328.clash.service.data.Imported
import com.github.kr328.clash.service.data.ImportedDao
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.ProfileComposer
import com.github.kr328.clash.service.util.importedDir
import com.github.kr328.clash.service.util.sendProfileUpdateCompleted
import com.github.kr328.clash.service.util.sendProfileUpdateFailed
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

class ProfileReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED -> {
                Global.launch {
                    reset()

                    val service = Intent(Intents.ACTION_PROFILE_SCHEDULE_UPDATES)
                        .setComponent(ProfileWorker::class.componentName)

                    context.startForegroundServiceCompat(service)
                }
            }
            Intents.ACTION_PROFILE_REQUEST_UPDATE -> {
                val redirect = Intent(intent).setComponent(ProfileWorker::class.componentName)

                try {
                    context.startForegroundServiceCompat(redirect)
                } catch (e: IllegalStateException) {
                    // Android 12+ may refuse a foreground-service start from an inexact alarm
                    // (ForegroundServiceStartNotAllowedException). Run the update here instead,
                    // in this :background process, so the timer never silently stops.
                    val uuid = intent.uuid ?: return
                    Log.w("Profile worker start refused, updating $uuid in place: ${e.message}")
                    Global.launch { updateInPlace(context.applicationContext, uuid) }
                }
            }
        }
    }

    companion object {
        private val RETRY_DELAY = TimeUnit.MINUTES.toMillis(30)

        private val lock = Mutex()
        private var initialized: Boolean = false

        suspend fun rescheduleAll(context: Context) = lock.withLock {
            if (initialized)
                return

            initialized = true

            Log.i("Reschedule all profiles update")

            val subscriptions = ImportedDao().queryAll().filter { it.type != Profile.Type.File }
            subscriptions.forEach { scheduleNext(context, it) }

            // 1.2.0 rewrote REALITY nodes inside every stored subscription base; the only way
            // back to the operator's config is a fresh fetch. Once, right after the upgrade.
            if (subscriptions.isNotEmpty() && ServiceStore.consumeRealityCompatRefetch(context)) {
                Log.i("Re-fetching ${subscriptions.size} subscription(s) to drop the 1.2.0 REALITY rewrite")
                subscriptions.forEach { context.sendBroadcast(updateIntentOf(context, it)) }
            }
        }

        fun cancelNext(context: Context, imported: Imported) {
            val intent = pendingIntentOf(context, imported)

            context.getSystemService<AlarmManager>()?.cancel(intent)
        }

        fun schedule(context: Context, imported: Imported) {
            val intent = pendingIntentOf(context, imported)

            context.getSystemService<AlarmManager>()?.cancel(intent)

            intent.send(context, 0, null)
        }

        /**
         * Re-arms the timer after a failed automatic update. Counting from the last successful
         * fetch would fire again at once (it is already overdue), so retry after a fixed delay,
         * never later than the profile's own interval. Without this one failure ended the chain
         * until the process restarted, which for an always-on VPN could be hours or days.
         */
        fun scheduleRetry(context: Context, imported: Imported) {
            val intent = pendingIntentOf(context, imported)

            context.getSystemService<AlarmManager>()?.cancel(intent)

            if (imported.interval < TimeUnit.MINUTES.toMillis(15))
                return

            arm(context, intent, minOf(imported.interval, RETRY_DELAY))
        }

        fun scheduleNext(context: Context, imported: Imported) {
            val intent = pendingIntentOf(context, imported)

            context.getSystemService<AlarmManager>()?.cancel(intent)

            if (imported.interval < TimeUnit.MINUTES.toMillis(15))
                return

            val current = System.currentTimeMillis()
            val last = lastFetchOf(context, imported)

            // file not existed
            if (last <= 0)
                return

            val interval = (imported.interval - (current - last)).coerceAtLeast(0)

            arm(context, intent, interval)
        }

        /**
         * Called once per tunnel start, after the profile loads. Refetches a URL subscription when
         * the timer missed its update (the interval has passed since the last fetch), or on every
         * connect when the operator sent `X-Update-On-Connect: always`. Runs in the background;
         * the connect itself is never delayed.
         */
        fun updateOnConnect(context: Context, imported: Imported) {
            if (imported.type != Profile.Type.Url) return

            val always = ServiceStore(context).subscriptionUpdateOnConnectFor(imported.uuid)
            val last = lastFetchOf(context, imported)
            val overdue = imported.interval >= TimeUnit.MINUTES.toMillis(15) &&
                last > 0 && System.currentTimeMillis() - last >= imported.interval

            if (!always && !overdue) return
            // The Connect tap already refreshes a stale subscription before starting (MainDashboard).
            if (System.currentTimeMillis() - last < TimeUnit.MINUTES.toMillis(1)) return

            Log.i("Updating ${imported.uuid} on connect (${if (always) "operator: always" else "overdue"})")
            schedule(context, imported)
        }

        // Count from the last fetch. subscription.yaml is written only when the subscription
        // is fetched; config.yaml is re-composed on every VPN start and profile load, so timing
        // from it pushed the next update back after every connect and a daily user never got one.
        private fun lastFetchOf(context: Context, imported: Imported): Long {
            val profileDir = context.importedDir.resolve(imported.uuid.toString())
            return File(profileDir, ProfileComposer.SUBSCRIPTION_FILE).takeIf { it.isFile }?.lastModified()
                ?: File(profileDir, "config.yaml").lastModified()
        }

        /**
         * Allow-while-idle: a plain inexact alarm is held back in Doze until a maintenance window,
         * which on an idle device (a TV left on) pushed a 3-hour update past 10 hours.
         */
        private fun arm(context: Context, intent: PendingIntent, delay: Long) {
            context.getSystemService<AlarmManager>()?.let {
                AlarmManagerCompat.setAndAllowWhileIdle(
                    it,
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + delay,
                    intent
                )
            }
        }

        private suspend fun updateInPlace(context: Context, uuid: UUID) {
            val imported = ImportedDao().queryByUUID(uuid) ?: return

            try {
                ProfileProcessor.update(context, uuid, null)
                if (imported.source.startsWith("https://", true)) {
                    SubscriptionHeaderSync(context).updateFlow(imported)
                }

                ImportedDao().queryByUUID(uuid)?.let { scheduleNext(context, it) }
                context.sendProfileUpdateCompleted(uuid)
            } catch (e: Exception) {
                Log.w("Automatic update of $uuid failed: ${e.message}")

                scheduleRetry(context, imported)
                context.sendProfileUpdateFailed(uuid, e.message ?: e.javaClass.simpleName)
            }
        }

        private suspend fun reset() = lock.withLock {
            initialized = false
        }

        private fun updateIntentOf(context: Context, imported: Imported): Intent =
            Intent(Intents.ACTION_PROFILE_REQUEST_UPDATE)
                .setComponent(ProfileReceiver::class.componentName)
                .setUUID(imported.uuid)

        private fun pendingIntentOf(context: Context, imported: Imported): PendingIntent {
            val intent = updateIntentOf(context, imported)

            return PendingIntent.getBroadcast(
                context,
                imported.uuid.hashCode(),
                intent,
                pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
            )
        }
    }
}