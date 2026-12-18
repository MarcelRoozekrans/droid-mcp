package io.github.droidmcp.server

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetTest {
    @Test fun theCgnatRangeIsRecognised() {
        assertTrue(Net.isCgnat("100.64.0.1"))
        assertTrue(Net.isCgnat("100.101.1.2"))
        assertTrue(Net.isCgnat("100.127.255.255"))
    }

    @Test fun neighboursOfTheRangeAreNot() {
        assertFalse(Net.isCgnat("100.63.255.255"))
        assertFalse(Net.isCgnat("100.128.0.0"))
    }

    @Test fun ordinaryAddressesAreNot() {
        assertFalse(Net.isCgnat("192.168.1.20"))
        assertFalse(Net.isCgnat("127.0.0.1"))
        assertFalse(Net.isCgnat("8.8.8.8"))
    }

    @Test fun malformedInputIsRejectedInsteadOfCrashing() {
        assertFalse(Net.isCgnat("100.64"))
        assertFalse(Net.isCgnat("100.64.0.1.5"))
        assertFalse(Net.isCgnat("100.64.0"))
        assertFalse(Net.isCgnat(""))
        assertFalse(Net.isCgnat("::1"))
        assertFalse(Net.isCgnat("a.b.c.d"))
    }
}
