package com.bandnav.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouringServicesManagerTest {

    @Test
    fun parseOverpassPoisSortsByDistanceAndSupportsWayCenters() {
        val json = """
            {
              "elements": [
                { "type": "node", "lat": -6.2200, "lon": 106.8166, "tags": { "name": "Far Fuel" } },
                { "type": "way", "center": { "lat": -6.2010, "lon": 106.8166 }, "tags": { "name": "Near Fuel" } },
                { "type": "node", "lat": -6.2050, "lon": 106.8166, "tags": { "brand": "Pertamina" } },
                { "type": "node", "tags": { "name": "Missing Coords" } }
              ]
            }
        """.trimIndent()

        val pois = TouringServicesManager.parseOverpassPoisJson(
            json = json,
            originLat = -6.2000,
            originLon = 106.8166,
            category = PoiCategory.FUEL
        )

        assertEquals(3, pois.size)
        assertEquals("Near Fuel", pois[0].name)
        assertEquals("Pertamina", pois[1].name)
        assertEquals("Far Fuel", pois[2].name)
        assertTrue(pois[0].distanceMeters < pois[1].distanceMeters)
        assertTrue(pois[1].distanceMeters < pois[2].distanceMeters)
    }

    @Test
    fun parseOverpassPoisDeduplicatesAndFallsBackToCategoryLabel() {
        val json = """
            {
              "elements": [
                { "type": "node", "lat": -6.2005, "lon": 106.8166, "tags": { "name": "Al-Ikhlas" } },
                { "type": "way", "center": { "lat": -6.20051, "lon": 106.81661 }, "tags": { "name": "al-ikhlas" } },
                { "type": "node", "lat": -6.2020, "lon": 106.8166, "tags": {} }
              ]
            }
        """.trimIndent()

        val pois = TouringServicesManager.parseOverpassPoisJson(
            json = json,
            originLat = -6.2000,
            originLon = 106.8166,
            category = PoiCategory.MOSQUE
        )

        assertEquals(2, pois.size)
        assertEquals("Al-Ikhlas", pois[0].name)
        assertEquals(PoiCategory.MOSQUE.label, pois[1].name)
    }

    @Test
    fun parseOpenMeteoWeatherExtractsTempCodeRainAndWind() {
        val json = """
            {
              "current": {
                "temperature_2m": 28.4,
                "weather_code": 61,
                "wind_speed_10m": 12.6
              },
              "hourly": {
                "precipitation_probability": [20, 65, 40]
              }
            }
        """.trimIndent()

        val summary = TouringServicesManager.parseOpenMeteoWeatherJson(json)
        assertNotNull(summary)
        summary!!
        assertEquals(28.4, summary.temperatureC, 0.01)
        assertEquals(61, summary.weatherCode)
        assertEquals("Rain", summary.description)
        assertEquals(65, summary.rainProbabilityPct)
        assertEquals(13, summary.windSpeedKmh)
        assertEquals("28°C Rain • Rain 65% • Wind 13 km/h", summary.formatSummary())
    }

    @Test
    fun parseOpenMeteoWeatherReturnsNullWhenCurrentMissingOrTempNan() {
        assertNull(TouringServicesManager.parseOpenMeteoWeatherJson("""{"hourly":{}}"""))
        assertNull(TouringServicesManager.parseOpenMeteoWeatherJson("""{"current":{"weather_code":0}}"""))
        assertNull(TouringServicesManager.parseOpenMeteoWeatherJson("not-json"))
    }

    @Test
    fun parseOverpassPoisHandlesMalformedJsonAndNullTags() {
        assertEquals(
            emptyList<NearbyPoi>(),
            TouringServicesManager.parseOverpassPoisJson("{invalid", -6.2, 106.8, PoiCategory.FUEL)
        )
        val json = """
            {
              "elements": [
                { "type": "node", "lat": -6.2010, "lon": 106.8166, "tags": { "name": null, "brand": null } }
              ]
            }
        """.trimIndent()
        val pois = TouringServicesManager.parseOverpassPoisJson(json, -6.2, 106.8166, PoiCategory.CLINIC)
        assertEquals(1, pois.size)
        assertEquals(PoiCategory.CLINIC.label, pois[0].name)
    }
}
