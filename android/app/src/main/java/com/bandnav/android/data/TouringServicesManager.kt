package com.bandnav.android.data

import com.bandnav.android.model.GeoCoord
import com.bandnav.android.service.HostCircuitBreaker
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class PoiCategory(val label: String, val overpassFilter: String) {
    FUEL("Fuel Station", """nwr["amenity"="fuel"]"""),
    MOSQUE("Mosque", """nwr["amenity"="place_of_worship"]["religion"="muslim"]"""),
    REST_CAFE("Rest Area / Cafe", """nwr["amenity"~"cafe|restaurant|fast_food"]"""),
    WORKSHOP("Repair Workshop", """nwr["shop"~"motorcycle|car_repair|bicycle"]"""),
    CLINIC("Clinic / Pharmacy", """nwr["amenity"~"hospital|clinic|pharmacy"]""")
}

data class NearbyPoi(
    val name: String,
    val category: PoiCategory,
    val coord: GeoCoord,
    val distanceMeters: Double
)

data class WeatherSummary(
    val temperatureC: Double,
    val weatherCode: Int,
    val description: String,
    val rainProbabilityPct: Int,
    val windSpeedKmh: Int
) {
    fun formatSummary(): String = String.format(
        Locale.US,
        "%.0f°C %s • Rain %d%% • Wind %d km/h",
        temperatureC,
        description,
        rainProbabilityPct,
        windSpeedKmh
    )
}

/**
 * Keyless touring lookups for nearby OSM POIs (Overpass) and destination weather (Open-Meteo).
 */
object TouringServicesManager {
    private const val OPEN_METEO_HOST = "api.open-meteo.com"
    private val OVERPASS_HOSTS = listOf("overpass-api.de", "overpass.kumi.systems")
    private const val COOLDOWN_MS = 60_000L
    private const val WEATHER_TIMEOUT_MS = 5_000
    private const val OVERPASS_TIMEOUT_MS = 8_000
    private const val EARTH_RADIUS_M = 6_371_000.0

    private val breaker = HostCircuitBreaker(failureThreshold = 2, cooldownMs = COOLDOWN_MS)

    fun fetchWeatherSummary(lat: Double, lon: Double): WeatherSummary? {
        if (!breaker.allows(OPEN_METEO_HOST)) return null
        val url = String.format(
            Locale.US,
            "https://%s/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code,wind_speed_10m&hourly=precipitation_probability&forecast_hours=3&timezone=auto",
            OPEN_METEO_HOST, lat, lon
        )
        return runCatching {
            val body = HttpJsonClient.get(url, timeoutMs = WEATHER_TIMEOUT_MS)
            breaker.recordSuccess(OPEN_METEO_HOST)
            parseOpenMeteoWeatherJson(body)
        }.getOrElse {
            breaker.recordFailure(OPEN_METEO_HOST)
            null
        }
    }

    fun searchNearbyPois(
        lat: Double,
        lon: Double,
        category: PoiCategory,
        radiusM: Int = 3500
    ): List<NearbyPoi> {
        val query = String.format(
            Locale.US,
            "[out:json][timeout:8];(%s(around:%d,%.5f,%.5f););out center 15;",
            category.overpassFilter, radiusM, lat, lon
        )
        val encoded = URLEncoder.encode(query, "UTF-8")
        for (host in OVERPASS_HOSTS) {
            if (!breaker.allows(host)) continue
            val url = "https://$host/api/interpreter?data=$encoded"
            val result = runCatching {
                val body = HttpJsonClient.get(url, timeoutMs = OVERPASS_TIMEOUT_MS)
                breaker.recordSuccess(host)
                parseOverpassPoisJson(body, lat, lon, category)
            }
            if (result.isSuccess) return result.getOrThrow()
            breaker.recordFailure(host)
        }
        return emptyList()
    }

    fun parseOpenMeteoWeatherJson(json: String): WeatherSummary? = runCatching {
        val root = JSONObject(json)
        val current = root.optJSONObject("current") ?: return null
        val temp = current.optDouble("temperature_2m", Double.NaN)
        if (temp.isNaN()) return null

        val code = current.optInt("weather_code", 0)
        val wind = current.optDouble("wind_speed_10m", 0.0)
            .let { if (it.isNaN()) 0 else it.roundToInt() }

        var rainPct = 0
        val hourly = root.optJSONObject("hourly")?.optJSONArray("precipitation_probability")
        if (hourly != null) {
            for (i in 0 until hourly.length()) {
                val p = hourly.optInt(i, 0)
                if (p > rainPct) rainPct = p
            }
        }

        WeatherSummary(
            temperatureC = temp,
            weatherCode = code,
            description = weatherCodeDescription(code),
            rainProbabilityPct = rainPct.coerceIn(0, 100),
            windSpeedKmh = wind.coerceAtLeast(0)
        )
    }.getOrNull()

    fun parseOverpassPoisJson(
        json: String,
        originLat: Double,
        originLon: Double,
        category: PoiCategory,
        maxResults: Int = 12
    ): List<NearbyPoi> = runCatching {
        val elements = JSONObject(json).optJSONArray("elements") ?: return emptyList()
        val seen = HashSet<String>()
        val results = mutableListOf<NearbyPoi>()

        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            val center = el.optJSONObject("center")
            val lat = el.optDouble("lat", center?.optDouble("lat", Double.NaN) ?: Double.NaN)
            val lon = el.optDouble("lon", center?.optDouble("lon", Double.NaN) ?: Double.NaN)
            if (lat.isNaN() || lon.isNaN()) continue

            val tags = el.optJSONObject("tags")
            val name = tags.optNonBlankString("name")
                ?: tags.optNonBlankString("brand")
                ?: category.label

            val dedupKey = String.format(
                Locale.US,
                "%s|%.4f,%.4f",
                name.lowercase(Locale.US),
                lat,
                lon
            )
            if (!seen.add(dedupKey)) continue

            results.add(
                NearbyPoi(
                    name = name,
                    category = category,
                    coord = GeoCoord(latitude = lat, longitude = lon),
                    distanceMeters = haversineMeters(originLat, originLon, lat, lon)
                )
            )
        }

        results.sortedBy { it.distanceMeters }.take(maxResults)
    }.getOrDefault(emptyList())

    private fun JSONObject?.optNonBlankString(key: String): String? {
        if (this == null || isNull(key)) return null
        return optString(key).trim().ifBlank { null }
    }

    internal fun weatherCodeDescription(code: Int): String = when (code) {
        0 -> "Clear"
        1, 2 -> "Partly Cloudy"
        3 -> "Cloudy"
        45, 48 -> "Fog"
        51, 53, 55, 61, 63, 80, 81 -> "Rain"
        65, 82 -> "Heavy Rain"
        95, 96, 99 -> "Thunderstorm"
        else -> "Cloudy"
    }

    internal fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(rLat1) * cos(rLat2) * sin(dLon / 2) * sin(dLon / 2)
        val c = 2 * asin(sqrt(a.coerceIn(0.0, 1.0)))
        return EARTH_RADIUS_M * c
    }
}
