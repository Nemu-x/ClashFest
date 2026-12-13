package com.github.kr328.clash

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.componentName
import com.github.kr328.clash.service.StatusProvider
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.AutoConnectPolicy
import com.github.kr328.clash.util.startClashService

/**
 * "Connect when the device starts". Unlike [RestartReceiver] (Auto Restart), which only brings
 * the VPN back when it was running at shutdown, this connects on every boot. A TV switched off
 * from the remote stops the service cleanly first, so Auto Restart alone never fired there.
 */
class AutoConnectReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!AutoConnectPolicy.onBoot(ServiceStore(context))) return

        val restartEnabled = context.packageManager.getComponentEnabledSetting(
            RestartReceiver::class.componentName
        ) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        // Auto Restart starts it already; don't start twice.
        if (restartEnabled && StatusProvider.shouldStartClashOnBoot) return

        if (context.startClashService() != null) {
            Log.w("Connect on boot skipped: VPN permission not granted yet (open the app and connect once)")
        }
    }
}
