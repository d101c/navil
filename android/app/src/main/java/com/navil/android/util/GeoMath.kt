package com.navil.android.util

import com.navil.android.model.GeoCoord
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shared pure-Kotlin geodesic math helpers (no Android Location dependency so JVM unit tests run cleanly).
 */
object GeoMath {
    const val EARTH_RADIUS_M = 6_371_000.0

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val h = sin(dLat / 2.0) * sin(dLat / 2.0) +
            cos(rLat1) * cos(rLat2) * sin(dLon / 2.0) * sin(dLon / 2.0)
        return 2.0 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    fun haversineMeters(a: GeoCoord, b: GeoCoord): Double =
        haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude)

    /** Equirectangular approximation, accurate at local navigation scales. */
    fun planarMetersBetween(a: GeoCoord, b: GeoCoord): Double {
        val radPerDeg = PI / 180.0
        val x = (b.longitude - a.longitude) * radPerDeg * cos((a.latitude + b.latitude) * 0.5 * radPerDeg)
        val y = (b.latitude - a.latitude) * radPerDeg
        return hypot(x, y) * EARTH_RADIUS_M
    }

    fun bearingDegrees(from: GeoCoord, to: GeoCoord): Double {
        val lat1 = Math.toRadians(from.latitude)
        val lat2 = Math.toRadians(to.latitude)
        val dLon = Math.toRadians(to.longitude - from.longitude)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    fun projectForward(origin: GeoCoord, headingDegrees: Double, distanceMeters: Double): GeoCoord {
        if (distanceMeters <= 0.0) return origin
        val bearing = Math.toRadians(headingDegrees)
        val dLat = (distanceMeters * cos(bearing)) / EARTH_RADIUS_M
        val cosLat = cos(Math.toRadians(origin.latitude)).coerceAtLeast(1e-6)
        val dLon = (distanceMeters * sin(bearing)) / (EARTH_RADIUS_M * cosLat)
        return GeoCoord(
            latitude = origin.latitude + Math.toDegrees(dLat),
            longitude = origin.longitude + Math.toDegrees(dLon)
        )
    }

    data class PolylineProjection(
        val segmentIndex: Int,
        val t: Double,
        val distanceMeters: Double
    )

    fun closestSegment(point: GeoCoord, polyline: List<GeoCoord>): PolylineProjection? {
        if (polyline.size < 2) return null
        val cosLat = cos(Math.toRadians(point.latitude))
        var bestIdx = 0
        var bestT = 0.0
        var minDist = Double.POSITIVE_INFINITY

        for (i in 0 until polyline.lastIndex) {
            val a = polyline[i]
            val b = polyline[i + 1]
            val ax = Math.toRadians(a.longitude - point.longitude) * cosLat * EARTH_RADIUS_M
            val ay = Math.toRadians(a.latitude - point.latitude) * EARTH_RADIUS_M
            val bx = Math.toRadians(b.longitude - point.longitude) * cosLat * EARTH_RADIUS_M
            val by = Math.toRadians(b.latitude - point.latitude) * EARTH_RADIUS_M
            val vx = bx - ax
            val vy = by - ay
            val lenSq = vx * vx + vy * vy
            val t = if (lenSq > 1e-6) (-(ax * vx + ay * vy) / lenSq).coerceIn(0.0, 1.0) else 0.0
            val dist = hypot(ax + t * vx, ay + t * vy)
            if (dist < minDist) {
                minDist = dist
                bestIdx = i
                bestT = t
            }
        }
        return PolylineProjection(bestIdx, bestT, minDist)
    }

    fun distanceToPolylineMeters(point: GeoCoord, polyline: List<GeoCoord>): Double {
        if (polyline.isEmpty()) return Double.POSITIVE_INFINITY
        if (polyline.size == 1) return planarMetersBetween(point, polyline[0])
        return closestSegment(point, polyline)?.distanceMeters ?: Double.POSITIVE_INFINITY
    }
}
