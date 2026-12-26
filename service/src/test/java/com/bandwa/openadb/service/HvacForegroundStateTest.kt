package com.bandwa.openadb.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HvacForegroundStateTest {
    @Test
    fun update_dedupesRepeatedEffectiveValues() {
        val received = mutableListOf<Boolean>()
        val state = HvacForegroundState { received.add(it) }

        state.update(shouldHook = true, foreground = true)
        state.update(shouldHook = true, foreground = true)
        state.update(shouldHook = true, foreground = false)
        state.update(shouldHook = true, foreground = false)

        assertTrue(state.foreground.not())
        assertEquals(listOf(true, false), received)
    }

    @Test
    fun update_gatesBySwitch() {
        val received = mutableListOf<Boolean>()
        val state = HvacForegroundState { received.add(it) }

        state.update(shouldHook = false, foreground = true)
        assertTrue(state.foreground)
        assertTrue(received.isEmpty())

        state.update(shouldHook = true, foreground = true)
        assertEquals(listOf(true), received)

        state.update(shouldHook = false, foreground = true)
        assertEquals(listOf(true, false), received)
    }

    @Test
    fun disable_forcesOffAndClearsForeground() {
        val received = mutableListOf<Boolean>()
        val state = HvacForegroundState { received.add(it) }

        state.update(shouldHook = true, foreground = true)
        state.disable()
        state.disable()

        assertFalse(state.foreground)
        assertEquals(listOf(true, false), received)
    }
}
