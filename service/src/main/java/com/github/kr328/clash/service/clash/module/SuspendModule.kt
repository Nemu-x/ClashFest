package com.github.kr328.clash.service.clash.module

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.PowerMode
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.PowerModePolicy
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext

/**
 * Tells the core what the device is doing, so its health checks and provider refreshes slow down or
 * wait while nobody looks (core patch 0044). Traffic, open connections and the checks after a
 * network switch are not affected; what became overdue runs when the device is used again.
 */
class SuspendModule(service: Service) : Module<Unit>(service) {
    private val power = service.getSystemService<PowerManager>()
    private val television = service.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    private val enabled = ServiceStore(service).powerSave

    override suspend fun run() {
        // Registered before the first look at the state: a change in between is an event.
        val changes = receiveBroadcast(false, Channel.CONFLATED) {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        }

        var current = PowerMode.Active
        try {
            while (true) {
                // The state now rather than the one the broadcast announces: they can arrive late.
                val mode = PowerModePolicy.resolve(
                    enabled = enabled,
                    interactive = power?.isInteractive ?: true,
                    dozing = power?.isDeviceIdleMode ?: false,
                    television = television,
                )
                if (mode != current) {
                    current = mode
                    Clash.setPowerMode(mode)
                    Log.d("Power mode $mode")
                }
                changes.receive()
            }
        } finally {
            withContext(NonCancellable) {
                Clash.setPowerMode(PowerMode.Active)
            }
        }
    }
}
