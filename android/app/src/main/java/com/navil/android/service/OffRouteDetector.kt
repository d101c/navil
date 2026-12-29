package com.navil.android.service

import com.navil.android.BandConstants
import com.navil.android.model.GeoCoord
import com.navil.android.util.GeoMath

/**
 * Pure geometry and debounce logic for detecting when a rider leaves the active route polyline.
 */
object OffRouteDetector {
    /**
     * Minimum perpendicular distance in meters from [point] to any segment of [polyline].
     */
    fun distanceToPolylineMeters(point: GeoCoord, polyline: List<GeoCoord>): Double =
        GeoMath.distanceToPolylineMeters(point, polyline)
}

class OffRouteTracker(
    private val thresholdMeters: Double = BandConstants.OFF_ROUTE_ALERT_METERS,
    private val maxGpsAccuracyMeters: Float = 40f,
    private val requiredStreak: Int = 2,
    private val cooldownMs: Long = 12_000L
) {
    private var offRouteStreak: Int = 0
    private var lastRerouteMs: Long = 0L

    fun reset() {
        offRouteStreak = 0
    }

    fun resetAll() {
        offRouteStreak = 0
        lastRerouteMs = 0L
    }

    fun shouldTriggerReroute(
        point: GeoCoord,
        polyline: List<GeoCoord>,
        accuracyMeters: Float?,
        nowMs: Long,
        isRerouting: Boolean,
        precomputedDistanceMeters: Double? = null
    ): Boolean {
        if (isRerouting || polyline.size < 2) return false
        if (accuracyMeters != null && accuracyMeters > maxGpsAccuracyMeters) return false

        val dist = precomputedDistanceMeters ?: OffRouteDetector.distanceToPolylineMeters(point, polyline)
        if (dist <= thresholdMeters) {
            offRouteStreak = 0
            return false
        }

        offRouteStreak++
        if (offRouteStreak < requiredStreak) return false
        if (lastRerouteMs > 0L && (nowMs - lastRerouteMs) < cooldownMs) return false

        offRouteStreak = 0
        lastRerouteMs = nowMs
        return true
    }
}
