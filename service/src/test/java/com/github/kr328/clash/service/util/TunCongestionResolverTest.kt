package com.github.kr328.clash.service.util

import kotlin.test.Test
import kotlin.test.assertEquals

class TunCongestionResolverTest {
    private val auto = TunCongestionResolver.AUTO

    private fun config(cc: String) = "tun:\n  enable: true\n  stack: mips\n  congestion-controller: $cc\n"

    @Test fun auto_followsTheSubscription() {
        for (cc in TunCongestionResolver.KNOWN) {
            assertEquals(cc, TunCongestionResolver.resolve(auto, config(cc)))
        }
        assertEquals("bbr3", TunCongestionResolver.resolve(auto, config("BBR3")))
    }

    @Test fun explicitUserPick_winsOverTheSubscription() {
        assertEquals("reno", TunCongestionResolver.resolve("reno", config("bbr")))
        assertEquals("bbr", TunCongestionResolver.resolve("bbr", null))
    }

    @Test fun nothingDeclared_isTheEngineDefault() {
        assertEquals("", TunCongestionResolver.resolve(auto, null))
        assertEquals("", TunCongestionResolver.resolve(auto, "tun:\n  stack: mips\n"))
        assertEquals("", TunCongestionResolver.resolve(auto, "mode: rule\n"))
    }

    @Test fun unknownNames_areIgnored() {
        // mipstack refuses an unknown name and the whole TUN would fail to start.
        assertEquals("", TunCongestionResolver.resolve(auto, config("vegas")))
        assertEquals("cubic", TunCongestionResolver.resolve("vegas", config("cubic")))
        assertEquals("", TunCongestionResolver.resolve(auto, "tun: [broken"))
    }
}
