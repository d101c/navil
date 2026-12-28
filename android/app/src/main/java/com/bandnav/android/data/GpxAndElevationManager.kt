package com.bandnav.android.data

import com.bandnav.android.model.GeoCoord
import com.bandnav.android.model.NavStep
import com.bandnav.android.model.RouteData
import com.bandnav.android.model.TravelMode
import com.bandnav.android.model.TurnManeuver
import com.bandnav.android.service.OffRouteDetector
import org.json.JSONArray
import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import javax.xml.parsers.SAXParserFactory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

const val GPX_OFF_ROUTE_THRESHOLD_M = 55.0

data class RouteWaypoint(
    val name: String,
    val location: GeoCoord,
    val elevationM: Double = Double.NaN,
    val shapeIndex: Int = 0
)

data class ElevationAheadInfo(
    val climbAheadM: Int,
    val descentAheadM: Int,
    val currentEleM: Int,
    val hasElevation: Boolean,
    val bins: IntArray // 20 pairs: [heightPct (0..100), gradeCode (1..4)]
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ElevationAheadInfo) return false
        return climbAheadM == other.climbAheadM &&
            descentAheadM == other.descentAheadM &&
            currentEleM == other.currentEleM &&
            hasElevation == other.hasElevation &&
            bins.contentEquals(other.bins)
    }

    override fun hashCode(): Int {
        var result = climbAheadM
        result = 31 * result + descentAheadM
        result = 31 * result + currentEleM
        result = 31 * result + hasElevation.hashCode()
        result = 31 * result + bins.contentHashCode()
        return result
    }
}

data class NextWaypointInfo(
    val name: String,
    val distanceM: Int,
    val climbM: Int
)

data class GpxTrack(
    val name: String,
    val mode: TravelMode = TravelMode.HIKE,
    val geometry: List<GeoCoord>,
    val cumulativeMeters: DoubleArray,
    val elevations: DoubleArray = DoubleArray(0),
    val waypoints: List<RouteWaypoint> = emptyList(),
    val steps: List<NavStep> = emptyList(),
    val totalDistanceMeters: Double,
    val totalDurationSeconds: Double,
    val isHeadingBack: Boolean = false
) {
    fun toRouteData(): RouteData = RouteData(
        destinationName = name,
        geometry = geometry,
        steps = steps,
        totalDistanceMeters = totalDistanceMeters,
        totalDurationSeconds = totalDurationSeconds
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GpxTrack) return false
        return name == other.name &&
            mode == other.mode &&
            geometry == other.geometry &&
            cumulativeMeters.contentEquals(other.cumulativeMeters) &&
            elevations.contentEquals(other.elevations) &&
            waypoints == other.waypoints &&
            steps == other.steps &&
            totalDistanceMeters == other.totalDistanceMeters &&
            totalDurationSeconds == other.totalDurationSeconds &&
            isHeadingBack == other.isHeadingBack
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + mode.hashCode()
        result = 31 * result + geometry.hashCode()
        result = 31 * result + cumulativeMeters.contentHashCode()
        result = 31 * result + elevations.contentHashCode()
        result = 31 * result + waypoints.hashCode()
        result = 31 * result + steps.hashCode()
        result = 31 * result + totalDistanceMeters.hashCode()
        result = 31 * result + totalDurationSeconds.hashCode()
        result = 31 * result + isHeadingBack.hashCode()
        return result
    }
}

/**
 * Handles GPX trail import/export (tracks, routes, waypoints, elevation),
 * Open-Meteo elevation enrichment, steepness-binned elevation ahead profiles,
 * next waypoint lookup, route reversal for Heading Back guidance, and off-route distance.
 *
 * Adapted from amazfit-balance2-nav GpxAndElevationManager (MIT License).
 */
object GpxAndElevationManager {
    private const val USER_AGENT = "Navil/1.0 (GPX Elevation)"
    private const val PROFILE_BINS = 20
    private const val EARTH_RADIUS_M = 6_371_000.0
    private const val MAX_DOWNSAMPLE_TARGET = 1200
    private const val WAYPOINT_SNAP_MAX_M = 350.0
    private const val ELE_HYSTERESIS_M = 1.5
    private const val LOOKAHEAD_MAX_M = 5000.0
    private const val ELEVATION_ENDPOINT = "https://api.open-meteo.com/v1/elevation"

    /**
     * Parses a GPX stream (<trkpt>, <rtept>, <wpt>) into a [GpxTrack].
     * Returns null on malformed XML or if fewer than two track points are present.
     */
    fun parseGpx(
        inputStream: InputStream,
        fallbackName: String,
        targetMode: TravelMode = TravelMode.HIKE
    ): GpxTrack? {
        val trackPts = mutableListOf<GeoCoord>()
        val trackEles = mutableListOf<Double>()
        val rawWaypoints = mutableListOf<RouteWaypoint>()
        var trackName = ""

        try {
            val factory = SAXParserFactory.newInstance().apply {
                isNamespaceAware = false
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            }
            val parser = factory.newSAXParser()
            parser.parse(inputStream, object : DefaultHandler() {
                private var inTrkPt = false
                private var inWpt = false
                private var inMetadata = false
                private var curLat = Double.NaN
                private var curLon = Double.NaN
                private var curEle = Double.NaN
                private var curName = ""
                private val textBuf = StringBuilder()

                override fun startElement(
                    uri: String?,
                    localName: String?,
                    qName: String?,
                    attributes: Attributes?
                ) {
                    textBuf.setLength(0)
                    val tag = qName?.lowercase(Locale.US) ?: return
                    when (tag) {
                        "metadata" -> inMetadata = true
                        "trkpt", "rtept" -> {
                            curLat = attributes?.getValue("lat")?.toDoubleOrNull() ?: Double.NaN
                            curLon = attributes?.getValue("lon")?.toDoubleOrNull() ?: Double.NaN
                            curEle = Double.NaN
                            inTrkPt = !curLat.isNaN() && !curLon.isNaN()
                        }
                        "wpt" -> {
                            curLat = attributes?.getValue("lat")?.toDoubleOrNull() ?: Double.NaN
                            curLon = attributes?.getValue("lon")?.toDoubleOrNull() ?: Double.NaN
                            curEle = Double.NaN
                            curName = ""
                            inWpt = !curLat.isNaN() && !curLon.isNaN()
                        }
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    textBuf.append(ch, start, length)
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    val tag = qName?.lowercase(Locale.US) ?: return
                    when (tag) {
                        "ele" -> {
                            val value = textBuf.toString().trim().toDoubleOrNull()
                            if (value != null && (inTrkPt || inWpt)) {
                                curEle = value
                            }
                        }
                        "name" -> {
                            val text = textBuf.toString().trim()
                            if (inWpt && text.isNotEmpty()) {
                                curName = text
                            } else if (!inTrkPt && !inWpt && trackName.isEmpty() && text.isNotEmpty()) {
                                trackName = text
                            } else if (inMetadata && trackName.isEmpty() && text.isNotEmpty()) {
                                trackName = text
                            }
                        }
                        "metadata" -> inMetadata = false
                        "trkpt", "rtept" -> {
                            if (inTrkPt) {
                                trackPts.add(GeoCoord(curLat, curLon))
                                trackEles.add(curEle)
                            }
                            inTrkPt = false
                        }
                        "wpt" -> {
                            if (inWpt) {
                                rawWaypoints.add(
                                    RouteWaypoint(
                                        name = curName.ifBlank { "Waypoint ${rawWaypoints.size + 1}" },
                                        location = GeoCoord(curLat, curLon),
                                        elevationM = curEle
                                    )
                                )
                            }
                            inWpt = false
                        }
                    }
                    textBuf.setLength(0)
                }
            })
        } catch (_: Exception) {
            return null
        }

        if (trackPts.size < 2) return null

        val stepStride = max(1, trackPts.size / MAX_DOWNSAMPLE_TARGET)
        val geom = mutableListOf<GeoCoord>()
        val eles = mutableListOf<Double>()
        for (i in trackPts.indices step stepStride) {
            geom.add(trackPts[i])
            eles.add(trackEles[i])
        }
        if (geom.last() != trackPts.last()) {
            geom.add(trackPts.last())
            eles.add(trackEles.last())
        }

        val cum = computeCumulativeMeters(geom)
        val totalDist = cum.lastOrNull() ?: 0.0
        val eleArray = DoubleArray(eles.size) { eles[it] }
        val hasValidEle = eleArray.any { !it.isNaN() }
        if (hasValidEle) {
            fillMissingElevations(eleArray)
        }

        val label = trackName.ifBlank { fallbackName.removeSuffix(".gpx").removeSuffix(".GPX") }
        val projectedWps = projectWaypoints(rawWaypoints, geom, eleArray, hasValidEle)
        val steps = generateTrailTurnSteps(geom, cum, label)
        val totalClimb = if (hasValidEle) computeTotalClimb(eleArray) else 0.0
        val durationSec = estimateDurationSeconds(totalDist, totalClimb, targetMode)

        return GpxTrack(
            name = label,
            mode = targetMode,
            geometry = geom,
            cumulativeMeters = cum,
            elevations = if (hasValidEle) eleArray else DoubleArray(0),
            waypoints = projectedWps,
            steps = steps,
            totalDistanceMeters = totalDist,
            totalDurationSeconds = durationSec
        )
    }

    /**
     * Exports a [GpxTrack] (with waypoints and elevations) as a GPX 1.1 XML string.
     */
    fun exportRouteToGpx(track: GpxTrack, title: String = track.name): String {
        val safeTitle = escapeXml(title.ifBlank { "Navil Route" })
        val sb = StringBuilder(track.geometry.size * 64 + 512)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"Navil\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("  <metadata><name>").append(safeTitle).append("</name></metadata>\n")

        for (wp in track.waypoints) {
            sb.append(
                String.format(
                    Locale.US,
                    "  <wpt lat=\"%.6f\" lon=\"%.6f\">",
                    wp.location.latitude,
                    wp.location.longitude
                )
            )
            if (!wp.elevationM.isNaN()) {
                sb.append(String.format(Locale.US, "<ele>%.1f</ele>", wp.elevationM))
            }
            sb.append("<name>").append(escapeXml(wp.name)).append("</name></wpt>\n")
        }

        sb.append("  <trk>\n    <name>").append(safeTitle).append("</name>\n    <trkseg>\n")
        val hasEle = track.elevations.size == track.geometry.size
        for (i in track.geometry.indices) {
            val pt = track.geometry[i]
            sb.append(
                String.format(
                    Locale.US,
                    "      <trkpt lat=\"%.6f\" lon=\"%.6f\">",
                    pt.latitude,
                    pt.longitude
                )
            )
            if (hasEle && !track.elevations[i].isNaN()) {
                sb.append(String.format(Locale.US, "<ele>%.1f</ele>", track.elevations[i]))
            }
            sb.append("</trkpt>\n")
        }
        sb.append("    </trkseg>\n  </trk>\n</gpx>\n")
        return sb.toString()
    }

    /**
     * Exports a standard Navil [RouteData] as a GPX 1.1 XML string.
     */
    fun exportRouteToGpx(route: RouteData, title: String = route.destinationName): String {
        val cum = computeCumulativeMeters(route.geometry)
        return exportRouteToGpx(
            GpxTrack(
                name = title,
                geometry = route.geometry,
                cumulativeMeters = cum,
                steps = route.steps,
                totalDistanceMeters = route.totalDistanceMeters,
                totalDurationSeconds = route.totalDurationSeconds
            ),
            title = title
        )
    }

    /**
     * Enriches a [GpxTrack] with terrain elevation from Open-Meteo Elevation API.
     * Returns the original track unchanged if elevation is already present or on network failure.
     */
    fun enrichRouteWithElevation(
        track: GpxTrack,
        endpointBaseUrl: String = ELEVATION_ENDPOINT
    ): GpxTrack {
        if (track.elevations.size == track.geometry.size && track.elevations.isNotEmpty()) {
            val wps = if (track.waypoints.isEmpty()) {
                autoDetectSummitWaypoint(track.geometry, track.elevations)
            } else {
                track.waypoints
            }
            return track.copy(waypoints = wps)
        }
        val geom = track.geometry
        if (geom.size < 2) return track

        val sampleCount = min(75, geom.size)
        val sampleIndices = IntArray(sampleCount) { i ->
            if (sampleCount == 1) 0 else ((i.toDouble() / (sampleCount - 1)) * (geom.size - 1)).roundToInt()
        }

        val lats = sampleIndices.joinToString(",") { String.format(Locale.US, "%.5f", geom[it].latitude) }
        val lons = sampleIndices.joinToString(",") { String.format(Locale.US, "%.5f", geom[it].longitude) }
        val urlStr = "$endpointBaseUrl?latitude=$lats&longitude=$lons"

        var conn: HttpURLConnection? = null
        val sampledEles = DoubleArray(sampleCount) { Double.NaN }
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
                connectTimeout = 5000
                readTimeout = 6000
            }
            if (conn.responseCode in 200..299) {
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val arr = JSONObject(text).optJSONArray("elevation")
                if (arr != null && arr.length() == sampleCount) {
                    for (i in 0 until sampleCount) {
                        sampledEles[i] = arr.optDouble(i, Double.NaN)
                    }
                }
            }
        } catch (_: Exception) {
            return track
        } finally {
            conn?.disconnect()
        }

        if (sampledEles.all { it.isNaN() }) return track
        fillMissingElevations(sampledEles)

        val fullEle = DoubleArray(geom.size)
        for (s in 0 until sampleCount - 1) {
            val idx0 = sampleIndices[s]
            val idx1 = sampleIndices[s + 1]
            val e0 = sampledEles[s]
            val e1 = sampledEles[s + 1]
            val span = (idx1 - idx0).coerceAtLeast(1)
            for (k in idx0..idx1) {
                val t = (k - idx0).toDouble() / span
                fullEle[k] = e0 + (e1 - e0) * t
            }
        }
        fullEle[geom.lastIndex] = sampledEles.last()

        val wps = if (track.waypoints.isEmpty()) {
            autoDetectSummitWaypoint(geom, fullEle)
        } else {
            track.waypoints
        }
        return track.copy(elevations = fullEle, waypoints = wps)
    }

    /**
     * Reverses the traversed prefix of [original] up to [currentClosestIdx] for Heading Back guidance.
     */
    fun buildHeadingBackRoute(original: GpxTrack, currentClosestIdx: Int): GpxTrack {
        if (original.geometry.size < 2) return original.copy(isHeadingBack = true)
        val sliceEnd = currentClosestIdx.coerceIn(1, original.geometry.lastIndex)
        val revGeom = original.geometry.subList(0, sliceEnd + 1).reversed()
        val cum = computeCumulativeMeters(revGeom)
        val totalDist = cum.lastOrNull() ?: 0.0

        val revEles = if (original.elevations.size == original.geometry.size) {
            DoubleArray(revGeom.size) { i -> original.elevations[sliceEnd - i] }
        } else {
            DoubleArray(0)
        }

        val revWps = mutableListOf<RouteWaypoint>()
        for (wp in original.waypoints) {
            if (wp.shapeIndex in 1 until sliceEnd) {
                revWps.add(wp.copy(shapeIndex = sliceEnd - wp.shapeIndex))
            }
        }
        revWps.add(
            RouteWaypoint(
                name = "Start",
                location = revGeom.last(),
                elevationM = revEles.lastOrNull() ?: Double.NaN,
                shapeIndex = revGeom.lastIndex
            )
        )
        revWps.sortBy { it.shapeIndex }

        val steps = generateTrailTurnSteps(revGeom, cum, "Start")
        val speedMs = when (original.mode) {
            TravelMode.HIKE -> 1.05
            TravelMode.WALK -> 1.25
            TravelMode.BIKE -> 5.2
            TravelMode.MOTOR -> 13.3
            TravelMode.CAR -> 12.0
        }

        return GpxTrack(
            name = "Heading back → Start",
            mode = original.mode,
            geometry = revGeom,
            cumulativeMeters = cum,
            elevations = revEles,
            waypoints = revWps,
            steps = steps,
            totalDistanceMeters = totalDist,
            totalDurationSeconds = totalDist / speedMs,
            isHeadingBack = true
        )
    }

    /**
     * Computes elevation gain/loss and 20 steepness-coded profile bins ahead of [closestIdx].
     * Each bin pair encodes `[heightPct (0..100), gradeCode (1..4)]`:
     * 1 = easy/flat/descent (<2%), 2 = moderate (2-6%), 3 = steep (6-11%), 4 = very steep (>=11%).
     */
    fun computeElevationAhead(track: GpxTrack, closestIdx: Int): ElevationAheadInfo {
        val eles = track.elevations
        val cum = track.cumulativeMeters
        if (eles.size != track.geometry.size || eles.size < 2) {
            return ElevationAheadInfo(0, 0, 0, false, IntArray(0))
        }

        val startIdx = closestIdx.coerceIn(0, eles.lastIndex)
        var climb = 0.0
        var descent = 0.0
        var refEle = eles[startIdx]
        for (i in (startIdx + 1) until eles.size) {
            val diff = eles[i] - refEle
            if (diff >= ELE_HYSTERESIS_M) {
                climb += diff
                refEle = eles[i]
            } else if (diff <= -ELE_HYSTERESIS_M) {
                descent += -diff
                refEle = eles[i]
            }
        }

        val startDist = cum.getOrElse(startIdx) { 0.0 }
        val totalDist = cum.lastOrNull() ?: startDist
        val remaining = (totalDist - startDist).coerceAtLeast(1.0)
        val windowDist = min(remaining, LOOKAHEAD_MAX_M)

        val binEles = DoubleArray(PROFILE_BINS)
        var cursor = startIdx
        for (b in 0 until PROFILE_BINS) {
            val targetD = startDist + (windowDist * b / (PROFILE_BINS - 1).coerceAtLeast(1))
            while (cursor < cum.lastIndex && cum[cursor] < targetD) {
                cursor++
            }
            binEles[b] = eles[cursor]
        }

        val minEle = binEles.minOrNull() ?: eles[startIdx]
        val maxEle = binEles.maxOrNull() ?: eles[startIdx]
        val spanEle = (maxEle - minEle).coerceAtLeast(15.0)
        val stepDist = (windowDist / (PROFILE_BINS - 1).coerceAtLeast(1)).coerceAtLeast(10.0)

        val outBins = IntArray(PROFILE_BINS * 2)
        for (b in 0 until PROFILE_BINS) {
            val hPct = (((binEles[b] - minEle) / spanEle) * 82.0 + 14.0).roundToInt().coerceIn(8, 100)
            val prevE = if (b > 0) binEles[b - 1] else binEles[b]
            val nextE = if (b < PROFILE_BINS - 1) binEles[b + 1] else binEles[b]
            val localDist = if (b == 0 || b == PROFILE_BINS - 1) stepDist else stepDist * 2.0
            val gradePct = ((nextE - prevE) / localDist) * 100.0

            val gradeCode = when {
                gradePct < 2.0 -> 1
                gradePct < 6.0 -> 2
                gradePct < 11.0 -> 3
                else -> 4
            }
            outBins[b * 2] = hPct
            outBins[b * 2 + 1] = gradeCode
        }

        return ElevationAheadInfo(
            climbAheadM = climb.roundToInt(),
            descentAheadM = descent.roundToInt(),
            currentEleM = eles[startIdx].roundToInt(),
            hasElevation = true,
            bins = outBins
        )
    }

    /**
     * Finds the next waypoint ahead of [closestIdx] with remaining distance and climb.
     */
    fun computeNextWaypoint(track: GpxTrack, closestIdx: Int): NextWaypointInfo? {
        if (track.waypoints.isEmpty() || track.geometry.isEmpty()) return null
        val startIdx = closestIdx.coerceIn(0, track.geometry.lastIndex)
        val cum = track.cumulativeMeters
        val eles = track.elevations
        val curDist = cum.getOrElse(startIdx) { 0.0 }

        val wp = track.waypoints.firstOrNull { it.shapeIndex > startIdx + 2 } ?: return null
        val wpDist = (cum.getOrElse(wp.shapeIndex) { curDist } - curDist).coerceAtLeast(0.0)

        var climbToWp = 0.0
        if (eles.size == track.geometry.size && wp.shapeIndex > startIdx) {
            var ref = eles[startIdx]
            for (i in (startIdx + 1)..wp.shapeIndex.coerceAtMost(eles.lastIndex)) {
                val diff = eles[i] - ref
                if (diff >= ELE_HYSTERESIS_M) {
                    climbToWp += diff
                    ref = eles[i]
                } else if (diff <= -ELE_HYSTERESIS_M) {
                    ref = eles[i]
                }
            }
        }

        return NextWaypointInfo(
            name = wp.name,
            distanceM = wpDist.roundToInt(),
            climbM = climbToWp.roundToInt()
        )
    }

    /**
     * Minimum perpendicular distance in meters from [point] to the [track] polyline.
     * Compare against [GPX_OFF_ROUTE_THRESHOLD_M] (55m).
     */
    fun gpxOffRouteDistanceMeters(point: GeoCoord, track: GpxTrack): Double =
        OffRouteDetector.distanceToPolylineMeters(point, track.geometry)

    /**
     * Minimum perpendicular distance in meters from [point] to [polyline].
     * Compare against [GPX_OFF_ROUTE_THRESHOLD_M] (55m).
     */
    fun gpxOffRouteDistanceMeters(point: GeoCoord, polyline: List<GeoCoord>): Double =
        OffRouteDetector.distanceToPolylineMeters(point, polyline)

    fun binsToJsonArray(bins: IntArray): JSONArray {
        val arr = JSONArray()
        for (v in bins) arr.put(v)
        return arr
    }

    private fun escapeXml(s: String): String =
        s.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

    private fun estimateDurationSeconds(totalDist: Double, totalClimb: Double, mode: TravelMode): Double =
        when (mode) {
            TravelMode.MOTOR -> totalDist / 13.3
            TravelMode.CAR -> totalDist / 15.0
            TravelMode.BIKE -> (totalDist / 5.2) + (totalClimb / 450.0) * 1800.0
            TravelMode.WALK -> totalDist / 1.3
            TravelMode.HIKE -> (totalDist / 0.97) + (totalClimb / 600.0) * 3600.0
        }

    internal fun computeCumulativeMeters(geom: List<GeoCoord>): DoubleArray {
        val cum = DoubleArray(geom.size)
        var acc = 0.0
        for (i in 1 until geom.size) {
            acc += haversineMeters(geom[i - 1], geom[i])
            cum[i] = acc
        }
        return cum
    }

    internal fun haversineMeters(a: GeoCoord, b: GeoCoord): Double {
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val sinLat = sin(dLat / 2.0)
        val sinLon = sin(dLon / 2.0)
        val h = sinLat * sinLat + cos(lat1) * cos(lat2) * sinLon * sinLon
        return 2.0 * EARTH_RADIUS_M * atan2(sqrt(h), sqrt((1.0 - h).coerceAtLeast(0.0)))
    }

    internal fun bearingDegrees(from: GeoCoord, to: GeoCoord): Double {
        val lat1 = Math.toRadians(from.latitude)
        val lat2 = Math.toRadians(to.latitude)
        val dLon = Math.toRadians(to.longitude - from.longitude)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    private fun findClosestPoint(point: GeoCoord, geom: List<GeoCoord>): Pair<Int, Double> {
        var bestIdx = 0
        var bestDist = Double.MAX_VALUE
        for (i in geom.indices) {
            val d = haversineMeters(point, geom[i])
            if (d < bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        return bestIdx to bestDist
    }

    private fun fillMissingElevations(arr: DoubleArray) {
        var lastValid = arr.firstOrNull { !it.isNaN() } ?: 0.0
        for (i in arr.indices) {
            if (arr[i].isNaN()) {
                arr[i] = lastValid
            } else {
                lastValid = arr[i]
            }
        }
    }

    private fun computeTotalClimb(eles: DoubleArray): Double {
        if (eles.size < 2) return 0.0
        var climb = 0.0
        var ref = eles[0]
        for (i in 1 until eles.size) {
            val d = eles[i] - ref
            if (d >= ELE_HYSTERESIS_M) {
                climb += d
                ref = eles[i]
            } else if (d <= -ELE_HYSTERESIS_M) {
                ref = eles[i]
            }
        }
        return climb
    }

    private fun projectWaypoints(
        raw: List<RouteWaypoint>,
        geom: List<GeoCoord>,
        eles: DoubleArray,
        hasEle: Boolean
    ): List<RouteWaypoint> {
        val out = mutableListOf<RouteWaypoint>()
        for (wp in raw) {
            val (idx, dist) = findClosestPoint(wp.location, geom)
            if (dist <= WAYPOINT_SNAP_MAX_M) {
                val ele = if (!wp.elevationM.isNaN()) wp.elevationM else if (hasEle) eles[idx] else Double.NaN
                out.add(wp.copy(shapeIndex = idx, elevationM = ele))
            }
        }
        if (out.isEmpty() && hasEle) {
            out.addAll(autoDetectSummitWaypoint(geom, eles))
        }
        return out.sortedBy { it.shapeIndex }
    }

    private fun autoDetectSummitWaypoint(geom: List<GeoCoord>, eles: DoubleArray): List<RouteWaypoint> {
        if (geom.size < 4 || eles.size != geom.size) return emptyList()
        var maxIdx = 0
        var maxEle = eles[0]
        var minEle = eles[0]
        for (i in eles.indices) {
            if (eles[i] > maxEle) {
                maxEle = eles[i]
                maxIdx = i
            }
            if (eles[i] < minEle) minEle = eles[i]
        }
        if (maxEle - minEle < 40.0 || maxIdx <= 2) return emptyList()
        return listOf(
            RouteWaypoint(
                name = "Summit",
                location = geom[maxIdx],
                elevationM = maxEle,
                shapeIndex = maxIdx
            )
        )
    }

    private fun generateTrailTurnSteps(
        geom: List<GeoCoord>,
        cum: DoubleArray,
        destLabel: String
    ): List<NavStep> {
        val steps = mutableListOf<NavStep>()
        steps.add(
            NavStep(
                maneuver = TurnManeuver.STRAIGHT,
                distanceMeters = 0.0,
                streetName = destLabel,
                endCoord = geom.first()
            )
        )

        var lastStepCum = 0.0
        for (i in 2 until geom.size - 2) {
            if (cum[i] - lastStepCum < 65.0) continue
            var backIdx = i - 1
            while (backIdx > 0 && cum[i] - cum[backIdx] < 25.0) backIdx--
            var fwdIdx = i + 1
            while (fwdIdx < geom.lastIndex && cum[fwdIdx] - cum[i] < 25.0) fwdIdx++

            val bIn = bearingDegrees(geom[backIdx], geom[i])
            val bOut = bearingDegrees(geom[i], geom[fwdIdx])
            val delta = (bOut - bIn + 540.0) % 360.0 - 180.0
            if (abs(delta) >= 42.0) {
                val maneuver = when {
                    delta <= -42.0 -> TurnManeuver.TURN_LEFT
                    else -> TurnManeuver.TURN_RIGHT
                }
                val segDist = cum[i] - lastStepCum
                steps.add(
                    NavStep(
                        maneuver = maneuver,
                        distanceMeters = segDist,
                        streetName = destLabel,
                        endCoord = geom[i]
                    )
                )
                lastStepCum = cum[i]
            }
        }

        val finalSeg = (cum.lastOrNull() ?: 0.0) - lastStepCum
        steps.add(
            NavStep(
                maneuver = TurnManeuver.ARRIVE,
                distanceMeters = finalSeg.coerceAtLeast(0.0),
                streetName = destLabel,
                endCoord = geom.last()
            )
        )
        return steps
    }
}
