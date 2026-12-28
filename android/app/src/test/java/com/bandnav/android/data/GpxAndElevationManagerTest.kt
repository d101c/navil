package com.bandnav.android.data

import com.bandnav.android.model.GeoCoord
import com.bandnav.android.model.TravelMode
import com.bandnav.android.model.TurnManeuver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class GpxAndElevationManagerTest {

    private val sampleGpx = """
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" creator="Test">
          <metadata><name>Ridge Loop &amp; Summit</name></metadata>
          <wpt lat="-6.901000" lon="107.601000"><ele>820.0</ele><name>Water Spring</name></wpt>
          <wpt lat="-6.905000" lon="107.601000"><ele>950.0</ele><name>Summit Camp</name></wpt>
          <trk>
            <name>Ridge Loop &amp; Summit</name>
            <trkseg>
              <trkpt lat="-6.900000" lon="107.601000"><ele>800.0</ele></trkpt>
              <trkpt lat="-6.901000" lon="107.601000"><ele>820.0</ele></trkpt>
              <trkpt lat="-6.902000" lon="107.601000"><ele>855.0</ele></trkpt>
              <trkpt lat="-6.903000" lon="107.601000"><ele>890.0</ele></trkpt>
              <trkpt lat="-6.904000" lon="107.601000"><ele>920.0</ele></trkpt>
              <trkpt lat="-6.905000" lon="107.601000"><ele>950.0</ele></trkpt>
              <trkpt lat="-6.906000" lon="107.601000"><ele>910.0</ele></trkpt>
            </trkseg>
          </trk>
        </gpx>
    """.trimIndent()

    @Test
    fun parseGpx_readsTrackElevationsWaypointsAndSteps() {
        val track = GpxAndElevationManager.parseGpx(
            ByteArrayInputStream(sampleGpx.toByteArray()),
            fallbackName = "fallback.gpx",
            targetMode = TravelMode.HIKE
        )
        assertNotNull(track)
        track!!
        assertEquals("Ridge Loop & Summit", track.name)
        assertEquals(TravelMode.HIKE, track.mode)
        assertEquals(7, track.geometry.size)
        assertEquals(7, track.elevations.size)
        assertEquals(800.0, track.elevations.first(), 0.01)
        assertEquals(910.0, track.elevations.last(), 0.01)
        assertEquals(2, track.waypoints.size)
        assertEquals("Water Spring", track.waypoints[0].name)
        assertEquals(1, track.waypoints[0].shapeIndex)
        assertEquals("Summit Camp", track.waypoints[1].name)
        assertEquals(5, track.waypoints[1].shapeIndex)
        assertTrue(track.totalDistanceMeters > 600.0)
        assertTrue(track.steps.isNotEmpty())
        assertEquals(TurnManeuver.STRAIGHT, track.steps.first().maneuver)
        assertEquals(TurnManeuver.ARRIVE, track.steps.last().maneuver)
    }

    @Test
    fun parseGpx_handlesRoutePointsAndFallbackName() {
        val rteGpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1">
              <rte>
                <rtept lat="-6.9000" lon="107.6000" />
                <rtept lat="-6.9010" lon="107.6000" />
              </rte>
            </gpx>
        """.trimIndent()

        val track = GpxAndElevationManager.parseGpx(
            ByteArrayInputStream(rteGpx.toByteArray()),
            fallbackName = "morning-trail.gpx",
            targetMode = TravelMode.WALK
        )
        assertNotNull(track)
        assertEquals("morning-trail", track!!.name)
        assertEquals(2, track.geometry.size)
        assertEquals(0, track.elevations.size)
    }

    @Test
    fun parseGpx_returnsNullOnInvalidOrTooShortInput() {
        assertNull(
            GpxAndElevationManager.parseGpx(
                ByteArrayInputStream("<not-valid".toByteArray()),
                fallbackName = "bad.gpx"
            )
        )
        assertNull(
            GpxAndElevationManager.parseGpx(
                ByteArrayInputStream("""<gpx><trk><trkseg><trkpt lat="0.0" lon="0.0"/></trkseg></trk></gpx>""".toByteArray()),
                fallbackName = "one.gpx"
            )
        )
    }

    @Test
    fun exportAndParseGpx_roundtripsGeometryElevationAndWaypoints() {
        val original = GpxAndElevationManager.parseGpx(
            ByteArrayInputStream(sampleGpx.toByteArray()),
            fallbackName = "fallback.gpx"
        )!!
        val xml = GpxAndElevationManager.exportRouteToGpx(original, "Exported & Saved <Trail>")
        assertTrue(xml.contains("Exported &amp; Saved &lt;Trail&gt;"))

        val reparsed = GpxAndElevationManager.parseGpx(
            ByteArrayInputStream(xml.toByteArray()),
            fallbackName = "reparse.gpx"
        )!!
        assertEquals("Exported & Saved <Trail>", reparsed.name)
        assertEquals(original.geometry.size, reparsed.geometry.size)
        assertEquals(original.elevations.size, reparsed.elevations.size)
        assertEquals(original.waypoints.size, reparsed.waypoints.size)
        for (i in original.geometry.indices) {
            assertEquals(original.geometry[i].latitude, reparsed.geometry[i].latitude, 1e-5)
            assertEquals(original.geometry[i].longitude, reparsed.geometry[i].longitude, 1e-5)
            assertEquals(original.elevations[i], reparsed.elevations[i], 0.2)
        }
    }

    @Test
    fun computeElevationAhead_returnsClimbDescentAnd20Bins() {
        val track = GpxAndElevationManager.parseGpx(
            ByteArrayInputStream(sampleGpx.toByteArray()),
            fallbackName = "sample.gpx"
        )!!
        val info = GpxAndElevationManager.computeElevationAhead(track, closestIdx = 0)
        assertTrue(info.hasElevation)
        assertEquals(800, info.currentEleM)
        assertEquals(150, info.climbAheadM)
        assertEquals(40, info.descentAheadM)
        assertEquals(40, info.bins.size)
        for (b in 0 until 20) {
            val heightPct = info.bins[b * 2]
            val gradeCode = info.bins[b * 2 + 1]
            assertTrue("heightPct out of range: $heightPct", heightPct in 8..100)
            assertTrue("gradeCode out of range: $gradeCode", gradeCode in 1..4)
        }
    }

    @Test
    fun computeElevationAhead_handlesMissingElevation() {
        val geom = listOf(GeoCoord(-6.9, 107.6), GeoCoord(-6.901, 107.6))
        val track = GpxTrack(
            name = "Flat",
            geometry = geom,
            cumulativeMeters = GpxAndElevationManager.computeCumulativeMeters(geom),
            totalDistanceMeters = 111.0,
            totalDurationSeconds = 100.0
        )
        val info = GpxAndElevationManager.computeElevationAhead(track, 0)
        assertFalse(info.hasElevation)
        assertEquals(0, info.bins.size)
    }

    @Test
    fun computeNextWaypoint_findsUpcomingWaypointWithClimb() {
        val track = GpxAndElevationManager.parseGpx(
            ByteArrayInputStream(sampleGpx.toByteArray()),
            fallbackName = "sample.gpx"
        )!!
        val next = GpxAndElevationManager.computeNextWaypoint(track, closestIdx = 0)
        assertNotNull(next)
        // Index 1 is within closestIdx + 2, so next waypoint is Summit Camp at index 5
        assertEquals("Summit Camp", next!!.name)
        assertEquals(150, next.climbM)
        assertTrue(next.distanceM > 500)

        assertNull(GpxAndElevationManager.computeNextWaypoint(track, closestIdx = 4))
    }

    @Test
    fun buildHeadingBackRoute_reversesPrefixAndAddsStartWaypoint() {
        val track = GpxAndElevationManager.parseGpx(
            ByteArrayInputStream(sampleGpx.toByteArray()),
            fallbackName = "sample.gpx"
        )!!
        val back = GpxAndElevationManager.buildHeadingBackRoute(track, currentClosestIdx = 5)
        assertTrue(back.isHeadingBack)
        assertEquals("Heading back → Start", back.name)
        assertEquals(6, back.geometry.size)
        assertEquals(track.geometry[5], back.geometry.first())
        assertEquals(track.geometry[0], back.geometry.last())
        assertEquals(950.0, back.elevations.first(), 0.01)
        assertEquals(800.0, back.elevations.last(), 0.01)
        assertTrue(back.waypoints.any { it.name == "Start" && it.shapeIndex == back.geometry.lastIndex })
        assertTrue(back.waypoints.any { it.name == "Water Spring" && it.shapeIndex == 4 })
    }

    @Test
    fun gpxOffRouteDistanceMeters_detectsOnAndOffRouteRelativeTo55mThreshold() {
        assertEquals(55.0, GPX_OFF_ROUTE_THRESHOLD_M, 0.0)
        val track = GpxAndElevationManager.parseGpx(
            ByteArrayInputStream(sampleGpx.toByteArray()),
            fallbackName = "sample.gpx"
        )!!
        val onTrack = GeoCoord(-6.9025, 107.6010)
        assertTrue(GpxAndElevationManager.gpxOffRouteDistanceMeters(onTrack, track) < 1.0)

        // ~0.0009 deg longitude at lat -6.9 is ~99m (> 55m threshold)
        val offTrack = GeoCoord(-6.9025, 107.6019)
        val dist = GpxAndElevationManager.gpxOffRouteDistanceMeters(offTrack, track)
        assertTrue("Expected > 55m, got $dist", dist > GPX_OFF_ROUTE_THRESHOLD_M)
        assertTrue("Expected < 120m, got $dist", dist < 120.0)
    }

    @Test
    fun autoDetectSummitWaypoint_triggersWhenNoWaypointsAnd40mGain() {
        val gpxNoWpt = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1">
              <trk><name>Peak</name><trkseg>
                <trkpt lat="-6.900" lon="107.600"><ele>1000</ele></trkpt>
                <trkpt lat="-6.901" lon="107.600"><ele>1015</ele></trkpt>
                <trkpt lat="-6.902" lon="107.600"><ele>1030</ele></trkpt>
                <trkpt lat="-6.903" lon="107.600"><ele>1060</ele></trkpt>
                <trkpt lat="-6.904" lon="107.600"><ele>1020</ele></trkpt>
              </trkseg></trk>
            </gpx>
        """.trimIndent()
        val track = GpxAndElevationManager.parseGpx(
            ByteArrayInputStream(gpxNoWpt.toByteArray()),
            fallbackName = "peak.gpx"
        )!!
        assertEquals(1, track.waypoints.size)
        assertEquals("Summit", track.waypoints[0].name)
        assertEquals(3, track.waypoints[0].shapeIndex)
        assertEquals(1060.0, track.waypoints[0].elevationM, 0.01)
    }

    @Test
    fun parseGpx_generatesTurnStepOnSharpCorner() {
        val cornerGpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1">
              <trk><name>L-Bend</name><trkseg>
                <trkpt lat="-6.9000" lon="107.6000"/>
                <trkpt lat="-6.9004" lon="107.6000"/>
                <trkpt lat="-6.9008" lon="107.6000"/>
                <trkpt lat="-6.9008" lon="107.6004"/>
                <trkpt lat="-6.9008" lon="107.6008"/>
              </trkseg></trk>
            </gpx>
        """.trimIndent()
        val track = GpxAndElevationManager.parseGpx(
            ByteArrayInputStream(cornerGpx.toByteArray()),
            fallbackName = "bend.gpx"
        )!!
        assertTrue(track.steps.any { it.maneuver == TurnManeuver.TURN_LEFT })
    }

    @Test
    fun boundsGuards_handleOutOfRangeAndShortTracks() {
        val track = GpxAndElevationManager.parseGpx(
            ByteArrayInputStream(sampleGpx.toByteArray()),
            fallbackName = "sample.gpx"
        )!!
        val negativeIdxWp = GpxAndElevationManager.computeNextWaypoint(track, closestIdx = -5)
        assertNotNull(negativeIdxWp)
        assertEquals("Summit Camp", negativeIdxWp!!.name)
        assertNull(GpxAndElevationManager.computeNextWaypoint(track, closestIdx = 99))

        val emptyTrack = GpxTrack(
            name = "Empty",
            geometry = emptyList(),
            cumulativeMeters = DoubleArray(0),
            totalDistanceMeters = 0.0,
            totalDurationSeconds = 0.0
        )
        assertNull(GpxAndElevationManager.computeNextWaypoint(emptyTrack, 0))
        assertTrue(GpxAndElevationManager.buildHeadingBackRoute(emptyTrack, 0).isHeadingBack)

        val singleTrack = GpxTrack(
            name = "Single",
            geometry = listOf(GeoCoord(-6.9, 107.6)),
            cumulativeMeters = doubleArrayOf(0.0),
            totalDistanceMeters = 0.0,
            totalDurationSeconds = 0.0
        )
        val singleBack = GpxAndElevationManager.buildHeadingBackRoute(singleTrack, 0)
        assertTrue(singleBack.isHeadingBack)
        assertEquals(1, singleBack.geometry.size)
    }
}
