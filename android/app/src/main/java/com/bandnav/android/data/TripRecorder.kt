// Adapted from https://github.com/just-era/amazfit-balance2-nav (MIT License).
package com.bandnav.android.data

import android.location.Location
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class RecordedTrackPoint(
    val lat: Double,
    val lon: Double,
    val eleM: Double,
    val timestampMs: Long,
    val speedKmh: Float = 0f
)

data class TripSummary(
    val pointCount: Int,
    val distanceMeters: Double,
    val durationSeconds: Long,
    val maxSpeedKmh: Int,
    val climbMeters: Int
)

/**
 * Thread-safe trip recorder with GPX 1.1 export.
 */
object TripRecorder {
    private const val MIN_SEGMENT_DISTANCE_M = 8.0
    private const val MIN_CLIMB_DELTA_M = 2.0
    private const val MAX_CLIMB_DELTA_M = 45.0
    private const val MIN_GRADIENT_DIST_M = 15.0
    private const val MAX_GRADIENT_PCT = 45.0
    private const val MIN_MOVING_SPEED_KMH = 1.5f
    private const val MAX_TICK_GAP_MS = 15_000L
    private const val EARTH_RADIUS_M = 6_371_000.0

    private val lock = Any()
    private val points = mutableListOf<RecordedTrackPoint>()

    @Volatile
    var isRecording: Boolean = false
        private set

    private var startTimeMs: Long = 0L
    private var lastTickMs: Long = 0L
    private var movingMs: Long = 0L
    private var totalDistM: Double = 0.0
    private var maxSpeedKmh: Int = 0
    private var totalClimbM: Double = 0.0
    private var totalDescentM: Double = 0.0
    private var maxEleM: Double = Double.NaN
    private var minEleM: Double = Double.NaN
    private var maxGradientPct: Double = 0.0
    private var lastRefEleM: Double = Double.NaN

    fun start(nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            points.clear()
            totalDistM = 0.0
            maxSpeedKmh = 0
            totalClimbM = 0.0
            totalDescentM = 0.0
            maxEleM = Double.NaN
            minEleM = Double.NaN
            maxGradientPct = 0.0
            lastRefEleM = Double.NaN
            startTimeMs = nowMs
            lastTickMs = nowMs
            movingMs = 0L
            isRecording = true
        }
    }

    fun stop(nowMs: Long = System.currentTimeMillis()): TripSummary {
        synchronized(lock) {
            isRecording = false
            return getSummaryLocked(nowMs)
        }
    }

    fun onLocation(location: Location) {
        if (!isRecording) return
        val speedKmhF = if (location.hasSpeed()) (location.speed * 3.6f).coerceAtLeast(0f) else 0f
        val rawAlt = if (location.hasAltitude()) location.altitude else Double.NaN
        val ele = if (rawAlt.isFinite() && rawAlt != 0.0) rawAlt else Double.NaN
        onPoint(
            lat = location.latitude,
            lon = location.longitude,
            eleM = ele,
            speedKmh = speedKmhF,
            timestampMs = System.currentTimeMillis()
        )
    }

    fun onPoint(
        lat: Double,
        lon: Double,
        eleM: Double = Double.NaN,
        speedKmh: Float = 0f,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        if (!isRecording) return
        if (!lat.isFinite() || !lon.isFinite()) return
        val speedKmhF = if (speedKmh.isFinite()) speedKmh.coerceAtLeast(0f) else 0f
        val speedInt = speedKmhF.roundToInt()
        val ele = if (eleM.isFinite()) eleM else Double.NaN

        synchronized(lock) {
            if (!isRecording) return
            if (speedInt > maxSpeedKmh) maxSpeedKmh = speedInt
            val dtMs = (timestampMs - lastTickMs).coerceIn(0L, MAX_TICK_GAP_MS)
            lastTickMs = timestampMs
            if (speedKmhF >= MIN_MOVING_SPEED_KMH) {
                movingMs += dtMs
            }

            val prev = points.lastOrNull()
            var segDist = 0.0
            if (prev != null) {
                segDist = haversineMeters(prev.lat, prev.lon, lat, lon)
                if (segDist < MIN_SEGMENT_DISTANCE_M) return
                totalDistM += segDist
                if (speedKmhF < MIN_MOVING_SPEED_KMH) {
                    val segDt = (timestampMs - prev.timestampMs).coerceIn(1_000L, MAX_TICK_GAP_MS)
                    movingMs += segDt
                }
            }

            if (!ele.isNaN()) {
                if (maxEleM.isNaN() || ele > maxEleM) maxEleM = ele
                if (minEleM.isNaN() || ele < minEleM) minEleM = ele
                if (lastRefEleM.isNaN()) {
                    lastRefEleM = ele
                } else {
                    val diff = ele - lastRefEleM
                    if (diff in MIN_CLIMB_DELTA_M..MAX_CLIMB_DELTA_M) {
                        totalClimbM += diff
                        if (segDist >= MIN_GRADIENT_DIST_M) {
                            val grad = (diff / segDist) * 100.0
                            if (grad in 0.0..MAX_GRADIENT_PCT && grad > maxGradientPct) {
                                maxGradientPct = grad
                            }
                        }
                        lastRefEleM = ele
                    } else if (diff in -MAX_CLIMB_DELTA_M..-MIN_CLIMB_DELTA_M) {
                        totalDescentM += -diff
                        lastRefEleM = ele
                    } else if (abs(diff) > MAX_CLIMB_DELTA_M) {
                        // Reset baseline on large altitude jump to avoid inflating climb totals.
                        lastRefEleM = ele
                    }
                }
            }

            val effectiveSpeed = if (speedKmhF > 0.2f) {
                speedKmhF
            } else if (prev != null && segDist > 0.0) {
                val segSec = ((timestampMs - prev.timestampMs) / 1000.0).coerceAtLeast(1.0)
                ((segDist / segSec) * 3.6).toFloat().coerceIn(0f, 180f)
            } else {
                0f
            }

            points.add(
                RecordedTrackPoint(
                    lat = lat,
                    lon = lon,
                    eleM = ele,
                    timestampMs = timestampMs,
                    speedKmh = effectiveSpeed
                )
            )
        }
    }

    fun getSummary(nowMs: Long = System.currentTimeMillis()): TripSummary {
        synchronized(lock) {
            return getSummaryLocked(nowMs)
        }
    }

    fun buildTripRecord(
        title: String,
        modeLabel: String,
        endTimeMs: Long = System.currentTimeMillis()
    ): TripRecord? {
        synchronized(lock) {
            if (points.size < 2) return null
            val startMs = if (startTimeMs > 0L) startTimeMs else points.first().timestampMs
            val durSec = ((endTimeMs - startMs) / 1000L).coerceAtLeast(1L)
            val movSec = (movingMs / 1000L).coerceIn(1L, durSec)
            val avgKmh = if (movSec > 0L) (totalDistM / 1000.0) / (movSec / 3600.0) else 0.0
            val snapshot = TripHistoryManager.downsamplePoints(points.toList(), maxPoints = 360)
            return TripRecord(
                id = "trip_$startMs",
                title = title.ifBlank { "Navil Trip" },
                modeLabel = modeLabel.ifBlank { "Navigation" },
                startTimeMs = startMs,
                endTimeMs = endTimeMs,
                distanceMeters = totalDistM,
                durationSeconds = durSec,
                movingSeconds = movSec,
                avgSpeedKmh = avgKmh.coerceIn(0.0, 220.0),
                maxSpeedKmh = maxSpeedKmh.coerceAtLeast(avgKmh.roundToInt()),
                climbMeters = totalClimbM.roundToInt(),
                descentMeters = totalDescentM.roundToInt(),
                maxElevationM = if (maxEleM.isNaN()) 0.0 else maxEleM,
                minElevationM = if (minEleM.isNaN()) 0.0 else minEleM,
                maxGradientPct = maxGradientPct.roundToInt().coerceIn(0, MAX_GRADIENT_PCT.toInt()),
                points = snapshot
            )
        }
    }

    fun exportRecordedGpx(title: String): String? {
        val snapshot = synchronized(lock) { points.toList() }
        return exportPointsToGpx(snapshot, title)
    }

    fun exportPointsToGpx(snapshot: List<RecordedTrackPoint>, title: String): String? {
        if (snapshot.size < 2) return null

        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val safeTitle = escapeXml(title.ifBlank { "Trip Recording" })
        val sb = StringBuilder(snapshot.size * 96 + 512)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"Navil Android\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("  <metadata><name>").append(safeTitle).append("</name></metadata>\n")
        sb.append("  <trk>\n    <name>").append(safeTitle).append("</name>\n    <trkseg>\n")
        for (p in snapshot) {
            sb.append(String.format(Locale.US, "      <trkpt lat=\"%.6f\" lon=\"%.6f\">", p.lat, p.lon))
            if (p.eleM.isFinite()) {
                sb.append(String.format(Locale.US, "<ele>%.1f</ele>", p.eleM))
            }
            sb.append("<time>").append(isoFmt.format(Date(p.timestampMs))).append("</time>")
            sb.append("</trkpt>\n")
        }
        sb.append("    </trkseg>\n  </trk>\n</gpx>\n")
        return sb.toString()
    }

    private fun getSummaryLocked(nowMs: Long): TripSummary {
        val durSec = if (startTimeMs > 0L) ((nowMs - startTimeMs) / 1000L).coerceAtLeast(0L) else 0L
        return TripSummary(
            pointCount = points.size,
            distanceMeters = totalDistM,
            durationSeconds = durSec,
            maxSpeedKmh = maxSpeedKmh,
            climbMeters = totalClimbM.roundToInt()
        )
    }

    private fun escapeXml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    internal fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(rLat1) * cos(rLat2) * sin(dLon / 2) * sin(dLon / 2)
        return 2.0 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }
}
