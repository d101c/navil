package com.bandnav.android.service

import com.bandnav.android.model.formatDistanceMeters
import com.bandnav.android.model.formatHudStatus
import com.bandnav.android.model.formatSpeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class NavCustomizationPoliciesTest {
    @Test
    fun directionalVibrationPatternsMatchManeuver() {
        val left = TurnVibrationPolicy()
        assertEquals("double", left.resolve(48.0, "TURN_LEFT_A", speedKmh = 0, maneuver = "TURN_LEFT", directionalPatterns = true))
        val right = TurnVibrationPolicy()
        assertEquals("long", right.resolve(48.0, "TURN_RIGHT_A", speedKmh = 0, maneuver = "TURN_RIGHT", directionalPatterns = true))
        val uturn = TurnVibrationPolicy()
        assertEquals("triple", uturn.resolve(48.0, "U_TURN_A", speedKmh = 0, maneuver = "U_TURN", directionalPatterns = true))
        val straight = TurnVibrationPolicy()
        assertEquals("short", straight.resolve(48.0, "STRAIGHT_A", speedKmh = 0, maneuver = "STRAIGHT", directionalPatterns = true))
    }

    @Test
    fun customVibrationThresholdsAreRespected() {
        val policy = TurnVibrationPolicy()
        assertEquals("", policy.resolve(95.0, "TURN_LEFT_A", speedKmh = 0, shortThresholdMeters = 80.0, longThresholdMeters = 45.0))
        assertEquals("short", policy.resolve(75.0, "TURN_LEFT_A", speedKmh = 0, shortThresholdMeters = 80.0, longThresholdMeters = 45.0))
        assertEquals("long", policy.resolve(40.0, "TURN_LEFT_A", speedKmh = 20, shortThresholdMeters = 80.0, longThresholdMeters = 45.0))
    }

    @Test
    fun overspeedPolicyRespectsToleranceAndCooldown() {
        val policy = OverspeedPolicy(cooldownMs = 15_000L)
        assertFalse(policy.isOverspeed(62, limitKmh = 60))
        assertTrue(policy.isOverspeed(63, limitKmh = 60))
        assertFalse(policy.isOverspeed(100, limitKmh = 0))
        assertTrue(policy.shouldBuzz(1_000L, 70, 60))
        assertFalse(policy.shouldBuzz(5_000L, 70, 60))
        assertTrue(policy.shouldBuzz(16_500L, 70, 60))
    }

    @Test
    fun imperialFormattingWorksForSpeedDistanceAndStatus() {
        assertEquals(62, formatSpeed(100, imperial = true))
        assertEquals(100, formatSpeed(100, imperial = false))
        assertEquals("330 ft", formatDistanceMeters(100.0, imperial = true))
        assertEquals("1.0 mi", formatDistanceMeters(1609.344, imperial = true))
        assertEquals(
            "Off route · 200 ft",
            formatHudStatus(0.0, 0.0, isOffRoute = true, offRouteMeters = 60, timeZone = TimeZone.getTimeZone("UTC"), imperial = true)
        )
    }

    @Test
    fun parseMaxspeedHandlesMetricImperialAndPresets() {
        assertEquals(60, RoadSpeedLimitService.parseMaxspeedKmh("60"))
        assertEquals(40, RoadSpeedLimitService.parseMaxspeedKmh("40 km/h"))
        assertEquals(48, RoadSpeedLimitService.parseMaxspeedKmh("30 mph"))
        assertEquals(50, RoadSpeedLimitService.parseMaxspeedKmh("ID:urban"))
        assertNull(RoadSpeedLimitService.parseMaxspeedKmh("none"))
        assertNull(RoadSpeedLimitService.parseMaxspeedKmh("999"))
    }
}
