package com.erelay.relay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceTest {
    @Test fun aPhoneIsNotATelevision() =
        assertFalse(Device.isTv(leanback = false, fire = false, television = false, touch = true))

    @Test fun anyOneMarkIsEnough() {
        assertTrue(Device.isTv(leanback = true, fire = false, television = false, touch = true))
        assertTrue(Device.isTv(leanback = false, fire = true, television = false, touch = true))
        assertTrue(Device.isTv(leanback = false, fire = false, television = true, touch = true))
    }

    /** A cheap box that carries no television mark, and no touch screen either. */
    @Test fun nothingToTouchIsATelevision() =
        assertTrue(Device.isTv(leanback = false, fire = false, television = false, touch = false))
}
