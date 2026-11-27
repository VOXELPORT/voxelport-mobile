package com.voxelport.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkSwitchTest {
    @Test fun `the network the tunnel started on is not a change`() {
        val s = NetworkSwitch()
        assertFalse(s.available(100))
        assertFalse(s.available(100))
    }

    @Test fun `moving to another network is a change, each time`() {
        val s = NetworkSwitch()
        s.available(100) // Wi-Fi
        assertTrue(s.available(101)) // mobile data
        assertTrue(s.available(102)) // Wi-Fi again: Android gives it a new id
        assertFalse(s.available(102))
    }
}
