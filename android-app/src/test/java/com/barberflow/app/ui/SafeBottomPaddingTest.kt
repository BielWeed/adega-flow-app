package com.barberflow.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SafeBottomPaddingTest {
    @Test
    fun `dialog window reaching the screen bottom gets the navigation bar height as padding`() {
        // Owner's phone: dialog drawn down to the screen bottom (2400 px), gesture bar 63 px.
        assertEquals(63, bottomOverlapPx(barBottomOnScreen = 2400, hostBottomOnScreen = 2400, hostNavigationInset = 63))
    }

    @Test
    fun `dialog window that already stops above the navigation bar gets no extra padding`() {
        // Emulator: the dialog window ends where the gesture bar starts.
        assertEquals(0, bottomOverlapPx(barBottomOnScreen = 2094, hostBottomOnScreen = 2220, hostNavigationInset = 126))
    }

    @Test
    fun `bar above the safe area never produces negative padding`() {
        assertEquals(0, bottomOverlapPx(barBottomOnScreen = 1500, hostBottomOnScreen = 2220, hostNavigationInset = 126))
    }

    @Test
    fun `closed keyboard keeps the larger of own nav inset and host overlap`() {
        assertEquals(63, effectiveBottomInsetPx(ownNavInset = 0, hostNavOverlap = 63, imeInset = 0))
        assertEquals(126, effectiveBottomInsetPx(ownNavInset = 126, hostNavOverlap = 0, imeInset = 0))
    }

    @Test
    fun `open keyboard never stacks navigation bar height on top of ime inset`() {
        // Android 11-15 already include the navigation bar height inside WindowInsets.ime.
        assertEquals(900, effectiveBottomInsetPx(ownNavInset = 126, hostNavOverlap = 126, imeInset = 900))
    }

    @Test
    fun `host overlap larger than partial ime animation frame wins without stacking`() {
        assertEquals(126, effectiveBottomInsetPx(ownNavInset = 0, hostNavOverlap = 126, imeInset = 40))
    }
}
