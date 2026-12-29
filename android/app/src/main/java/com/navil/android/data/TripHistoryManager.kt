// Adapted from https://github.com/just-era/amazfit-balance2-nav (MIT License).
package com.navil.android.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

data class TripRecord(
    val id: String,
    val title: String,
    val modeLabel: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val distanceMeters: Double,
    val durationSeconds: Long,
    val movingSeconds: Long,
    val avgSpeedKmh: Double,
    val maxSpeedKmh: Int,
    val climbMeters: Int,
    val descentMeters: Int,
    val maxElevationM: Double,
    val minElevationM: Double,
    val maxGradientPct: Int,
    val points: List<RecordedTrackPoint>
)

data class KmSplit(
    val kmIndex: Int,
    val distanceMeters: Double,
    val durationSeconds: Long,
    val avgSpeedKmh: Double,
    val climbMeters: Int
)

data class TripBadge(
    val icon: String,
    val title: String,
    val value: String,
    val subtitle: String,
    val accentColorHex: String
)

/**
 * Local JSON persistence for completed trips, per-km splits, and trip badges.
 */
object TripHistoryManager {
    private const val FILE_NAME = "trip_history_v1.json"
    private const val MAX_TRIPS = 30
    private val lock = Any()

    fun saveTrip(context: Context, record: TripRecord) {
        synchronized(lock) {
            val list = loadTripsLocked(context).toMutableList()
            list.removeAll { it.id == record.id }
            list.add(0, record)
            val trimmed = if (list.size > MAX_TRIPS) list.subList(0, MAX_TRIPS) else list
            persistLocked(context, trimmed)
        }
    }

    fun updateTitle(context: Context, tripId: String, newTitle: String) {
        val clean = newTitle.trim()
        if (clean.isBlank()) return
        synchronized(lock) {
            val list = loadTripsLocked(context).map {
                if (it.id == tripId) it.copy(title = clean) else it
            }
            persistLocked(context, list)
        }
    }

    fun deleteTrip(context: Context, tripId: String) {
        synchronized(lock) {
            val list = loadTripsLocked(context).filterNot { it.id == tripId }
            persistLocked(context, list)
        }
    }

    fun loadTrips(context: Context): List<TripRecord> {
        synchronized(lock) {
            return loadTripsLocked(context)
        }
    }

    fun getTripById(context: Context, tripId: String): TripRecord? {
        synchronized(lock) {
            return loadTripsLocked(context).firstOrNull { it.id == tripId }
        }
    }

    fun downsamplePoints(points: List<RecordedTrackPoint>, maxPoints: Int = 360): List<RecordedTrackPoint> {
        if (maxPoints <= 0 || points.isEmpty()) return emptyList()
        if (points.size <= maxPoints) return points
        if (maxPoints == 1) return listOf(points.first())
        val out = ArrayList<RecordedTrackPoint>(maxPoints)
        val step = (points.size - 1).toDouble() / (maxPoints - 1).toDouble()
        for (i in 0 until maxPoints) {
            val idx = (i * step).roundToInt().coerceIn(0, points.lastIndex)
            out.add(points[idx])
        }
        return out
    }

    fun computeCumulativeMeters(points: List<RecordedTrackPoint>): DoubleArray {
        val cum = DoubleArray(points.size)
        var acc = 0.0
        for (i in 1 until points.size) {
            val prev = points[i - 1]
            val curr = points[i]
            acc += TripRecorder.haversineMeters(prev.lat, prev.lon, curr.lat, curr.lon)
            cum[i] = acc
        }
        return cum
    }

    fun computeKmSplits(record: TripRecord): List<KmSplit> {
        val pts = record.points
        if (pts.size < 2) return emptyList()
        val splits = mutableListOf<KmSplit>()
        var kmIdx = 1
        var segDist = 0.0
        var segClimb = 0.0
        var segStartTime = pts.first().timestampMs
        var lastEle = pts.first().eleM

        for (i in 1 until pts.size) {
            val d = TripRecorder.haversineMeters(
                pts[i - 1].lat,
                pts[i - 1].lon,
                pts[i].lat,
                pts[i].lon
            )
            segDist += d
            val ele = pts[i].eleM
            if (ele.isFinite() && lastEle.isFinite()) {
                val diff = ele - lastEle
                if (diff in 1.5..45.0) segClimb += diff
            }
            if (ele.isFinite()) lastEle = ele

            if (segDist >= 1000.0 || i == pts.lastIndex) {
                if (segDist >= 80.0 || splits.isEmpty()) {
                    val dtSec = ((pts[i].timestampMs - segStartTime) / 1000L).coerceAtLeast(1L)
                    val spd = ((segDist / 1000.0) / (dtSec / 3600.0)).coerceIn(0.0, 220.0)
                    splits.add(
                        KmSplit(
                            kmIndex = kmIdx++,
                            distanceMeters = segDist,
                            durationSeconds = dtSec,
                            avgSpeedKmh = spd,
                            climbMeters = segClimb.roundToInt()
                        )
                    )
                }
                segDist = 0.0
                segClimb = 0.0
                segStartTime = pts[i].timestampMs
            }
        }
        return splits
    }

    fun computeBadges(record: TripRecord): List<TripBadge> {
        val badges = mutableListOf<TripBadge>()
        if (record.maxElevationM > 50.0) {
            badges.add(
                TripBadge(
                    icon = "⛰",
                    title = "Highest Peak",
                    value = "${record.maxElevationM.roundToInt()} m",
                    subtitle = "Range ${record.minElevationM.roundToInt()}–${record.maxElevationM.roundToInt()} m",
                    accentColorHex = "#FF7043"
                )
            )
        }
        badges.add(
            TripBadge(
                icon = "⚡",
                title = "Top Speed",
                value = "${record.maxSpeedKmh} km/h",
                subtitle = String.format(Locale.US, "Avg %.1f km/h", record.avgSpeedKmh),
                accentColorHex = "#00E5FF"
            )
        )
        if (record.climbMeters > 10 || record.maxGradientPct > 2) {
            val gradLabel = if (record.maxGradientPct > 0) "${record.maxGradientPct}% max" else "+${record.climbMeters} m"
            badges.add(
                TripBadge(
                    icon = "↗",
                    title = "Steepest Climb",
                    value = gradLabel,
                    subtitle = "Climb +${record.climbMeters} m • Descent -${record.descentMeters} m",
                    accentColorHex = "#FFB300"
                )
            )
        }
        val efficiencyPct = if (record.durationSeconds > 0L) {
            ((record.movingSeconds * 100L) / record.durationSeconds).coerceIn(1L, 100L)
        } else {
            100L
        }
        badges.add(
            TripBadge(
                icon = "⏱",
                title = "Moving Efficiency",
                value = "$efficiencyPct%",
                subtitle = "Moving ${formatCompactDuration(record.movingSeconds)} of ${formatCompactDuration(record.durationSeconds)}",
                accentColorHex = "#00E676"
            )
        )
        return badges
    }

    fun formatCompactDuration(seconds: Long): String {
        val s = seconds.coerceAtLeast(0L)
        val h = s / 3600L
        val m = (s % 3600L) / 60L
        val sec = s % 60L
        return when {
            h > 0L -> String.format(Locale.US, "%dh %02dm", h, m)
            m > 0L -> String.format(Locale.US, "%dm %02ds", m, sec)
            else -> "${sec}s"
        }
    }

    private fun loadTripsLocked(context: Context): List<TripRecord> {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return emptyList()
        return try {
            parseTripsJson(file.readText())
        } catch (e: Exception) {
            logWarn("Failed to load trip history: ${e.message}")
            emptyList()
        }
    }

    private fun persistLocked(context: Context, list: List<TripRecord>) {
        try {
            val payload = encodeTripsJson(list)
            val file = File(context.filesDir, FILE_NAME)
            val tmp = File(context.filesDir, "$FILE_NAME.tmp")
            tmp.writeText(payload)
            if (!tmp.renameTo(file)) {
                file.writeText(payload)
                tmp.delete()
            }
        } catch (e: Exception) {
            logWarn("Failed to persist trip history: ${e.message}")
        }
    }

    private fun logWarn(msg: String) {
        runCatching { android.util.Log.w("TripHistory", msg) }
    }

    internal fun encodeTripsJson(list: List<TripRecord>): String {
        val arr = JSONArray()
        for (rec in list) {
            val obj = JSONObject()
            obj.put("id", rec.id)
            obj.put("title", rec.title)
            obj.put("mode", rec.modeLabel)
            obj.put("startMs", rec.startTimeMs)
            obj.put("endMs", rec.endTimeMs)
            obj.put("distM", rec.distanceMeters)
            obj.put("durSec", rec.durationSeconds)
            obj.put("movSec", rec.movingSeconds)
            obj.put("avgKmh", rec.avgSpeedKmh)
            obj.put("maxKmh", rec.maxSpeedKmh)
            obj.put("climbM", rec.climbMeters)
            obj.put("descentM", rec.descentMeters)
            obj.put("maxEle", rec.maxElevationM)
            obj.put("minEle", rec.minElevationM)
            obj.put("maxGrad", rec.maxGradientPct)

            val ptsArr = JSONArray()
            for (p in rec.points) {
                val po = JSONObject()
                po.put("a", p.lat)
                po.put("o", p.lon)
                if (p.eleM.isFinite()) po.put("e", p.eleM)
                po.put("t", p.timestampMs)
                po.put("s", p.speedKmh.toDouble())
                ptsArr.put(po)
            }
            obj.put("points", ptsArr)
            arr.put(obj)
        }
        return arr.toString()
    }

    internal fun parseTripsJson(raw: String): List<TripRecord> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<TripRecord>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val ptsArr = obj.optJSONArray("points") ?: JSONArray()
                val pts = ArrayList<RecordedTrackPoint>(ptsArr.length())
                for (j in 0 until ptsArr.length()) {
                    val p = ptsArr.optJSONObject(j) ?: continue
                    val lat = p.optDouble("a", Double.NaN)
                    val lon = p.optDouble("o", Double.NaN)
                    if (!lat.isFinite() || !lon.isFinite()) continue
                    pts.add(
                        RecordedTrackPoint(
                            lat = lat,
                            lon = lon,
                            eleM = p.optDouble("e", Double.NaN),
                            timestampMs = p.optLong("t", 0L),
                            speedKmh = p.optDouble("s", 0.0).toFloat()
                        )
                    )
                }
                if (pts.size < 2) continue
                out.add(
                    TripRecord(
                        id = obj.optString("id", "trip_$i"),
                        title = obj.optString("title", "Trip"),
                        modeLabel = obj.optString("mode", "Navigation"),
                        startTimeMs = obj.optLong("startMs", 0L),
                        endTimeMs = obj.optLong("endMs", 0L),
                        distanceMeters = obj.optDouble("distM", 0.0),
                        durationSeconds = obj.optLong("durSec", 0L),
                        movingSeconds = obj.optLong("movSec", 0L),
                        avgSpeedKmh = obj.optDouble("avgKmh", 0.0),
                        maxSpeedKmh = obj.optInt("maxKmh", 0),
                        climbMeters = obj.optInt("climbM", 0),
                        descentMeters = obj.optInt("descentM", 0),
                        maxElevationM = obj.optDouble("maxEle", 0.0),
                        minElevationM = obj.optDouble("minEle", 0.0),
                        maxGradientPct = obj.optInt("maxGrad", 0),
                        points = pts
                    )
                )
            }
            out
        } catch (e: Exception) {
            logWarn("Failed to parse trip history JSON: ${e.message}")
            emptyList()
        }
    }
}
