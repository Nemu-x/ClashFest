package com.github.kr328.clash.service.util

import com.github.kr328.clash.core.model.PowerMode

/** Which [PowerMode] the state of the device asks for. */
object PowerModePolicy {
    /**
     * @param interactive the screen is on (or dreaming)
     * @param dozing deep Doze, `PowerManager.isDeviceIdleMode`
     * @param television a TV has no battery and its "screen off" is often only the HDMI sink: other
     *        devices may still use the box, so only Doze slows it down, and it never goes Idle
     */
    fun resolve(enabled: Boolean, interactive: Boolean, dozing: Boolean, television: Boolean): PowerMode = when {
        !enabled || interactive -> PowerMode.Active
        television -> if (dozing) PowerMode.Background else PowerMode.Active
        dozing -> PowerMode.Idle
        else -> PowerMode.Background
    }
}
