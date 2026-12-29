package com.navil.android.service

import com.navil.android.data.HttpJsonClient
import com.navil.android.model.GeoCoord
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Best-effort lookup of OSM `maxspeed` tags via Overpass, cached per ~220 m grid cell
 * and guarded by a circuit breaker so it never slows navigation.
 */
object RoadSpeedLimitService {
    private val OVERPASS_HOSTS = listOf("overpass-api.de", "overpass.kumi.systems")
    private const val COOLDOWN_MS = 60_000L
    private const val SEARCH_RADIUS_M = 30
    private val breaker = HostCircuitBreaker(failureThreshold = 2, cooldownMs = COOLDOWN_MS)
    private val cache = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean = size > 64
    }

    fun parseMaxspeedKmh(tag: String?): Int? {
        val raw = tag?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            raw.endsWith("mph") -> raw.removeSuffix("mph").trim().toDoubleOrNull()?.let { (it * 1.60934).roundToInt() }
            raw.endsWith("km/h") -> raw.removeSuffix("km/h").trim().toDoubleOrNull()?.roundToInt()
            raw == "id:urban" || raw == "urban" -> 50
            raw == "id:rural" || raw == "rural" -> 80
            raw == "id:motorway" -> 100
            else -> raw.toDoubleOrNull()?.roundToInt()
        }?.takeIf { it in 10..200 }
    }

    internal fun parseOverpassMaxspeed(json: String): Int? {
        val elements = JSONObject(json).optJSONArray("elements") ?: return null
        for (i in 0 until elements.length()) {
            val tags = elements.optJSONObject(i)?.optJSONObject("tags") ?: continue
            parseMaxspeedKmh(tags.optString("maxspeed"))?.let { return it }
        }
        return null
    }

    fun lookupKmh(coord: GeoCoord, allowNetwork: Boolean = true): Int? {
        val key = String.format(Locale.US, "%.3f,%.3f", coord.latitude, coord.longitude)
        synchronized(cache) {
            cache[key]?.let { return it.takeIf { v -> v > 0 } }
        }
        if (!allowNetwork) return null
        val query = String.format(
            Locale.US,
            "[out:json][timeout:4];way(around:%d,%.5f,%.5f)[\"maxspeed\"];out tags 3;",
            SEARCH_RADIUS_M, coord.latitude, coord.longitude
        )
        val encoded = URLEncoder.encode(query, "UTF-8")
        for (host in OVERPASS_HOSTS) {
            if (!breaker.allows(host)) continue
            val url = "https://$host/api/interpreter?data=$encoded"
            val result = runCatching {
                val body = HttpJsonClient.get(url, timeoutMs = 4_000)
                breaker.recordSuccess(host)
                val limit = parseOverpassMaxspeed(body) ?: 0
                synchronized(cache) { cache[key] = limit }
                limit.takeIf { it > 0 }
            }
            if (result.isSuccess) return result.getOrNull()
            breaker.recordFailure(host)
        }
        return null
    }

    fun clearCache() {
        synchronized(cache) { cache.clear() }
    }
}
