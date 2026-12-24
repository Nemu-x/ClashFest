package com.github.kr328.clash.service.util

import com.github.kr328.clash.core.model.PowerMode
import kotlin.test.Test
import kotlin.test.assertEquals

class PowerModePolicyTest {
    private fun mode(interactive: Boolean, dozing: Boolean = false, tv: Boolean = false, enabled: Boolean = true) =
        PowerModePolicy.resolve(enabled = enabled, interactive = interactive, dozing = dozing, television = tv)

    @Test
    fun phone() {
        assertEquals(PowerMode.Active, mode(interactive = true))
        assertEquals(PowerMode.Background, mode(interactive = false))
        assertEquals(PowerMode.Idle, mode(interactive = false, dozing = true))
        // The screen comes on before the broadcast that Doze has ended.
        assertEquals(PowerMode.Active, mode(interactive = true, dozing = true))
    }

    @Test
    fun televisionKeepsWorkingWithTheScreenOff() {
        assertEquals(PowerMode.Active, mode(interactive = true, tv = true))
        assertEquals(PowerMode.Active, mode(interactive = false, tv = true))
        assertEquals(PowerMode.Background, mode(interactive = false, dozing = true, tv = true))
    }

    @Test
    fun switchedOff() {
        for (interactive in listOf(true, false)) for (dozing in listOf(true, false)) {
            assertEquals(PowerMode.Active, mode(interactive, dozing, enabled = false))
        }
    }

    @Test
    fun valuesMatchTheCore() {
        // component/powersave: Active = 0, Background = 1, Idle = 2
        assertEquals(listOf(0, 1, 2), PowerMode.values().map { it.native })
    }
}
