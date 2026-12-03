package com.kriyanshtech.bodycam.kiosk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KioskPolicyAndTapTest {

    @Test
    fun kioskPolicyEnforcesCorrectlyPerFlavorDeviceOwnerAndBypass() {
        // Dev phone (dev flavor, not device owner) stays normal
        assertFalse(
            KioskPolicy.shouldEnforceKiosk(
                buildConfigEnabled = false,
                isDeviceOwner = false,
                isOemHardware = false,
                isDefaultHome = false,
                adminBypassActive = false
            )
        )

        // Dev flavor even on MCS8 stays non-kiosk unless Device Owner
        assertFalse(
            KioskPolicy.shouldEnforceKiosk(
                buildConfigEnabled = false,
                isDeviceOwner = false,
                isOemHardware = true,
                isDefaultHome = false,
                adminBypassActive = false
            )
        )

        // Prod flavor on MCS8 or when set as default Home enforces kiosk
        assertTrue(
            KioskPolicy.shouldEnforceKiosk(
                buildConfigEnabled = true,
                isDeviceOwner = false,
                isOemHardware = true,
                isDefaultHome = false,
                adminBypassActive = false
            )
        )
        assertTrue(
            KioskPolicy.shouldEnforceKiosk(
                buildConfigEnabled = true,
                isDeviceOwner = false,
                isOemHardware = false,
                isDefaultHome = true,
                adminBypassActive = false
            )
        )

        // Device Owner always enforces kiosk unless admin bypass is active
        assertTrue(
            KioskPolicy.shouldEnforceKiosk(
                buildConfigEnabled = false,
                isDeviceOwner = true,
                isOemHardware = false,
                isDefaultHome = false,
                adminBypassActive = false
            )
        )

        // Admin 7-tap bypass pauses kiosk even when Device Owner + prod + OEM
        assertFalse(
            KioskPolicy.shouldEnforceKiosk(
                buildConfigEnabled = true,
                isDeviceOwner = true,
                isOemHardware = true,
                isDefaultHome = true,
                adminBypassActive = true
            )
        )
    }

    @Test
    fun secretTapDetectorTriggersOnSeventhRapidTapAndResetsAfterGap() {
        var nowMs = 10_000L
        val detector = SecretTapDetector(
            requiredTaps = 7,
            maxTapGapMs = 1_200L,
            clockMs = { nowMs }
        )

        // 5 rapid taps -> not yet triggered
        repeat(5) {
            assertFalse(detector.onTap())
            nowMs += 200L
        }

        // Wait longer than maxTapGapMs -> counter resets to 1
        nowMs += 1_500L
        assertFalse(detector.onTap()) // count = 1

        // 5 more rapid taps (counts 2..6) -> still false
        repeat(5) {
            nowMs += 250L
            assertFalse(detector.onTap())
        }

        // 7th tap within gap -> triggers true and resets
        nowMs += 250L
        assertTrue(detector.onTap())

        // Subsequent tap starts fresh from 1
        nowMs += 100L
        assertFalse(detector.onTap())
    }

    @Test
    fun kioskApplicabilitySuppressesNormalDevPhonesButRemainsActiveDuringBypass() {
        assertFalse(
            KioskPolicy.isKioskApplicable(
                buildConfigEnabled = false,
                isDeviceOwner = false,
                isOemHardware = true,
                isDefaultHome = false,
                adminBypassActive = false
            )
        )
        assertTrue(
            KioskPolicy.isKioskApplicable(
                buildConfigEnabled = true,
                isDeviceOwner = false,
                isOemHardware = true,
                isDefaultHome = false,
                adminBypassActive = false
            )
        )
        assertTrue(
            KioskPolicy.isKioskApplicable(
                buildConfigEnabled = true,
                isDeviceOwner = false,
                isOemHardware = true,
                isDefaultHome = false,
                adminBypassActive = true
            )
        )
    }
}
