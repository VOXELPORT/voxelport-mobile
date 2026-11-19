package com.voxelport.android

import org.junit.Assert.assertEquals
import org.junit.Test

class NameRegionTest {
    @Test fun withoutAnAddressTheClosestRelayIsUsed() {
        assertEquals("auto", NameRegion.forStart("", ""))
        assertEquals("auto", NameRegion.forStart("  ", "eu"))
    }

    @Test fun anAddressStartsTheTunnelOnTheRelayThatMadeIt() {
        assertEquals("eu", NameRegion.forStart("mycraft", "eu"))
        assertEquals("la", NameRegion.forStart("mycraft", "la"))
        assertEquals("in", NameRegion.forStart("mycraft", "in"))
    }

    @Test fun addressesMadeBeforeRegionsWereRememberedAreOnIndia() {
        assertEquals("in", NameRegion.forStart("mycraft", ""))
        assertEquals("in", NameRegion.forStart("mycraft", "mars"))
    }

    @Test fun theRegionOfAConfirmedAddressIsTheRegionTheTunnelIsIn() {
        assertEquals("la", NameRegion.toRemember("mycraft", "la", ""))
        assertEquals("eu", NameRegion.toRemember("mycraft", "eu", "in"))
        assertEquals("in", NameRegion.toRemember("mycraft", "", "in"))
    }

    @Test fun nothingIsRememberedOnceTheAddressIsGone() {
        assertEquals("", NameRegion.toRemember("", "eu", "eu"))
    }
}
