package com.bandnav.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripHistoryManagerTest {

    private fun samplePoints(count: Int, stepLat: Double = 0.002, startMs: Long = 1_700_000_000_000L): List<RecordedTrackPoint> {
        return (0 until count).map { i ->
            RecordedTrackPoint(
                lat = -6.9000 + i * stepLat,
                lon = 107.6000,
                eleM = 700.0 + i * 5.0,
                timestampMs = startMs + i * 10_000L,
                speedKmh = 36f
            )
        }
    }

    @Test
    fun `recorder tracks summary and builds trip record`() {
        val base = 1_700_000_000_000L
        TripRecorder.start(nowMs = base)
        assertTrue(TripRecorder.isRecording)

        TripRecorder.onPoint(lat = -6.9000, lon = 107.6000, eleM = 700.0, speedKmh = 0f, timestampMs = base)
        // Too close (<8m), should be ignored as duplicate trackpoint.
        TripRecorder.onPoint(lat = -6.90001, lon = 107.6000, eleM = 701.0, speedKmh = 5f, timestampMs = base + 2_000L)
        // ~222m north, +10m climb.
        TripRecorder.onPoint(lat = -6.8980, lon = 107.6000, eleM = 710.0, speedKmh = 40f, timestampMs = base + 12_000L)
        // ~222m further north, -5m descent.
        TripRecorder.onPoint(lat = -6.8960, lon = 107.6000, eleM = 705.0, speedKmh = 52f, timestampMs = base + 22_000L)
        // Large elevation spike (>45m) should reset baseline without inflating climb.
        TripRecorder.onPoint(lat = -6.8940, lon = 107.6000, eleM = 900.0, speedKmh = 30f, timestampMs = base + 32_000L)

        val summary = TripRecorder.stop(nowMs = base + 40_000L)
        assertFalse(TripRecorder.isRecording)
        assertEquals(4, summary.pointCount)
        assertTrue(summary.distanceMeters in 600.0..720.0)
        assertEquals(40L, summary.durationSeconds)
        assertEquals(52, summary.maxSpeedKmh)
        assertEquals(10, summary.climbMeters)

        val record = TripRecorder.buildTripRecord(title = "", modeLabel = "", endTimeMs = base + 40_000L)
        assertNotNull(record)
        record!!
        assertEquals("Navil Trip", record.title)
        assertEquals("Navigation", record.modeLabel)
        assertEquals(5, record.descentMeters)
        assertEquals(4, record.points.size)
        assertTrue(record.maxGradientPct > 0)
    }

    @Test
    fun `recorder ignores non-finite coordinates and returns null with fewer than two points`() {
        val base = 1_700_000_000_000L
        TripRecorder.start(nowMs = base)
        TripRecorder.onPoint(Double.NaN, 107.6, 700.0, 10f, base)
        TripRecorder.onPoint(-6.9, Double.POSITIVE_INFINITY, 700.0, 10f, base + 1_000L)
        TripRecorder.onPoint(-6.9, 107.6, Double.NaN, Float.NaN, base + 2_000L)
        TripRecorder.stop(nowMs = base + 5_000L)

        assertNull(TripRecorder.buildTripRecord("Single Point", "Bike"))
        assertNull(TripRecorder.exportRecordedGpx("Single Point"))
    }

    @Test
    fun `exportPointsToGpx formats valid GPX 1_1 and escapes XML`() {
        val pts = listOf(
            RecordedTrackPoint(-6.900000, 107.600000, 712.3, 1_700_000_000_000L, 25f),
            RecordedTrackPoint(-6.898000, 107.601000, Double.NaN, 1_700_000_010_000L, 30f)
        )
        val gpx = TripRecorder.exportPointsToGpx(pts, "Ride & Climb <A> \"B\" 'C'")
        assertNotNull(gpx)
        gpx!!
        assertTrue(gpx.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"))
        assertTrue(gpx.contains("<gpx version=\"1.1\" creator=\"Navil Android\""))
        assertTrue(gpx.contains("Ride &amp; Climb &lt;A&gt; &quot;B&quot; &apos;C&apos;"))
        assertTrue(gpx.contains("<trkpt lat=\"-6.900000\" lon=\"107.600000\"><ele>712.3</ele><time>2023-11-14T22:13:20Z</time></trkpt>"))
        assertTrue(gpx.contains("<trkpt lat=\"-6.898000\" lon=\"107.601000\"><time>2023-11-14T22:13:30Z</time></trkpt>"))
        assertNull(TripRecorder.exportPointsToGpx(pts.take(1), "Too Short"))
    }

    @Test
    fun `downsamplePoints preserves endpoints and handles edge limits`() {
        val pts = samplePoints(500)
        val down = TripHistoryManager.downsamplePoints(pts, maxPoints = 100)
        assertEquals(100, down.size)
        assertEquals(pts.first(), down.first())
        assertEquals(pts.last(), down.last())

        assertEquals(pts, TripHistoryManager.downsamplePoints(pts, maxPoints = 600))
        assertEquals(listOf(pts.first()), TripHistoryManager.downsamplePoints(pts, maxPoints = 1))
        assertTrue(TripHistoryManager.downsamplePoints(pts, maxPoints = 0).isEmpty())
        assertTrue(TripHistoryManager.downsamplePoints(emptyList(), maxPoints = 10).isEmpty())
    }

    @Test
    fun `computeCumulativeMeters grows monotonically`() {
        val pts = samplePoints(5, stepLat = 0.001)
        val cum = TripHistoryManager.computeCumulativeMeters(pts)
        assertEquals(5, cum.size)
        assertEquals(0.0, cum[0], 0.001)
        for (i in 1 until cum.size) {
            assertTrue(cum[i] > cum[i - 1])
        }
        assertTrue(cum.last() in 430.0..460.0)
        assertEquals(0, TripHistoryManager.computeCumulativeMeters(emptyList()).size)
    }

    @Test
    fun `computeKmSplits groups points into roughly 1km segments`() {
        // 0.002 deg lat ~ 222m per step -> 12 steps ~ 2.66km
        val pts = samplePoints(13, stepLat = 0.002)
        val record = TripRecord(
            id = "trip_1",
            title = "Split Test",
            modeLabel = "Cycling",
            startTimeMs = pts.first().timestampMs,
            endTimeMs = pts.last().timestampMs,
            distanceMeters = 2660.0,
            durationSeconds = 120L,
            movingSeconds = 120L,
            avgSpeedKmh = 30.0,
            maxSpeedKmh = 40,
            climbMeters = 60,
            descentMeters = 0,
            maxElevationM = 760.0,
            minElevationM = 700.0,
            maxGradientPct = 5,
            points = pts
        )
        val splits = TripHistoryManager.computeKmSplits(record)
        assertEquals(3, splits.size)
        assertEquals(1, splits[0].kmIndex)
        assertTrue(splits[0].distanceMeters >= 1000.0)
        assertTrue(splits[0].climbMeters > 0)
        assertEquals(2, splits[1].kmIndex)
        assertEquals(3, splits[2].kmIndex)
        assertTrue(splits[2].distanceMeters < 1000.0)
    }

    @Test
    fun `computeBadges handles full metrics and zero duration`() {
        val full = TripRecord(
            id = "trip_badges",
            title = "Mountain Ride",
            modeLabel = "Motorcycle",
            startTimeMs = 0L,
            endTimeMs = 600_000L,
            distanceMeters = 5_000.0,
            durationSeconds = 600L,
            movingSeconds = 480L,
            avgSpeedKmh = 37.5,
            maxSpeedKmh = 64,
            climbMeters = 120,
            descentMeters = 40,
            maxElevationM = 1_250.0,
            minElevationM = 1_130.0,
            maxGradientPct = 9,
            points = emptyList()
        )
        val badges = TripHistoryManager.computeBadges(full)
        assertEquals(4, badges.size)
        assertEquals("Highest Peak", badges[0].title)
        assertEquals("1250 m", badges[0].value)
        assertEquals("Top Speed", badges[1].title)
        assertEquals("64 km/h", badges[1].value)
        assertEquals("Steepest Climb", badges[2].title)
        assertEquals("9% max", badges[2].value)
        assertEquals("Moving Efficiency", badges[3].title)
        assertEquals("80%", badges[3].value)

        val minimal = full.copy(
            maxElevationM = 30.0,
            climbMeters = 5,
            maxGradientPct = 0,
            durationSeconds = 0L,
            movingSeconds = 0L
        )
        val minBadges = TripHistoryManager.computeBadges(minimal)
        assertEquals(2, minBadges.size)
        assertEquals("100%", minBadges[1].value)
    }

    @Test
    fun `formatCompactDuration formats hours minutes and seconds`() {
        assertEquals("0s", TripHistoryManager.formatCompactDuration(-5L))
        assertEquals("42s", TripHistoryManager.formatCompactDuration(42L))
        assertEquals("5m 03s", TripHistoryManager.formatCompactDuration(303L))
        assertEquals("2h 07m", TripHistoryManager.formatCompactDuration(2 * 3600L + 7 * 60L + 59L))
    }

    @Test
    fun `json round-trip preserves trip record and skips bad input`() {
        val pts = listOf(
            RecordedTrackPoint(-6.90, 107.60, 710.0, 1_700_000_000_000L, 20f),
            RecordedTrackPoint(-6.89, 107.61, Double.NaN, 1_700_000_060_000L, 35f)
        )
        val rec = TripRecord(
            id = "trip_json",
            title = "JSON Test",
            modeLabel = "Car",
            startTimeMs = 1_700_000_000_000L,
            endTimeMs = 1_700_000_060_000L,
            distanceMeters = 1560.5,
            durationSeconds = 60L,
            movingSeconds = 55L,
            avgSpeedKmh = 42.3,
            maxSpeedKmh = 60,
            climbMeters = 12,
            descentMeters = 4,
            maxElevationM = 710.0,
            minElevationM = 700.0,
            maxGradientPct = 6,
            points = pts
        )
        val encoded = TripHistoryManager.encodeTripsJson(listOf(rec))
        val parsed = TripHistoryManager.parseTripsJson(encoded)
        assertEquals(1, parsed.size)
        assertEquals(rec.id, parsed[0].id)
        assertEquals(rec.title, parsed[0].title)
        assertEquals(2, parsed[0].points.size)
        assertEquals(710.0, parsed[0].points[0].eleM, 0.001)
        assertTrue(parsed[0].points[1].eleM.isNaN())

        assertTrue(TripHistoryManager.parseTripsJson("").isEmpty())
        assertTrue(TripHistoryManager.parseTripsJson("{bad").isEmpty())
    }
}
