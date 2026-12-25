package com.github.kr328.clash.core.model

/** What the device is doing, for the core's periodic work. [native] is the value the bridge passes. */
enum class PowerMode(val native: Int) {
    Active(0),

    /** The screen is off: health checks slow down. */
    Background(1),

    /** Doze: health checks and provider refreshes wait. */
    Idle(2),
}
