package com.github.kr328.clash.service.util

/**
 * Resolves the TCP congestion control for the TUN stack. Only mihomo's own `mips` stack
 * (metacubex/mipstack) has one; the system, gVisor and mixed stacks ignore the value.
 *
 * Precedence (highest first), the same model as [TunStackResolver]:
 *  1. **User setting** — an explicit `cubic` / `reno` / `bbr` / `bbr3`.
 *  2. **[AUTO]** (default) — the subscription's `tun.congestion-controller`.
 *  3. Empty: the engine default (cubic).
 */
object TunCongestionResolver {
    const val AUTO = "auto"

    /** What mipstack registers. The core checks the name again before starting the TUN. */
    val KNOWN = listOf("cubic", "reno", "bbr", "bbr3")

    fun resolve(setting: String, configYaml: String?): String {
        val user = setting.trim().lowercase()
        if (user in KNOWN) return user
        return declared(configYaml) ?: ""
    }

    private fun declared(configYaml: String?): String? = runCatching {
        val root = configYaml?.let { MihomoConfigDocument.parse(it)?.root }
        (root?.get("tun") as? Map<*, *>)?.get("congestion-controller")?.toString()?.trim()?.lowercase()
    }.getOrNull()?.takeIf { it in KNOWN }
}
