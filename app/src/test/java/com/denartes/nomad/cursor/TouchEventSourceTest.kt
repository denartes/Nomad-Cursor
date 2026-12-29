package com.denartes.nomad.cursor

import android.view.InputDevice
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchEventSourceTest {
    @Test
    fun acceptsTouchscreenSource() {
        assertTrue(TouchEventSource.isPhysicalTouchscreen(InputDevice.SOURCE_TOUCHSCREEN))
    }

    @Test
    fun excludesMouseSource() {
        assertFalse(TouchEventSource.isPhysicalTouchscreen(InputDevice.SOURCE_MOUSE))
    }
}
