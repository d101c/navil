package com.bandnav.android.data

import android.content.Context
import com.bandnav.android.model.GeoCoord
import com.bandnav.android.model.PlaceResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class SavedPlacesModel(
    val home: PlaceResult? = null,
    val work: PlaceResult? = null,
    val favorites: List<PlaceResult> = emptyList(),
    val recents: List<PlaceResult> = emptyList()
) {
    fun withHome(place: PlaceResult?): SavedPlacesModel = copy(home = place)

    fun withWork(place: PlaceResult?): SavedPlacesModel = copy(work = place)

    fun isFavorite(place: PlaceResult): Boolean = favorites.any { it.matchesPlace(place) }

    fun toggleFavorite(place: PlaceResult): SavedPlacesModel {
        val next = if (isFavorite(place)) {
            favorites.filterNot { it.matchesPlace(place) }
        } else {
            listOf(place) + favorites
        }
        return copy(favorites = next)
    }

    fun removeFavorite(place: PlaceResult): SavedPlacesModel =
        copy(favorites = favorites.filterNot { it.matchesPlace(place) })

    fun withRecent(place: PlaceResult): SavedPlacesModel {
        val deduped = recents.filterNot { it.matchesPlace(place) }
        return copy(recents = (listOf(place) + deduped).take(MAX_RECENTS))
    }

    fun toJson(): String = JSONObject().apply {
        home?.let { put("home", it.toJsonObject()) }
        work?.let { put("work", it.toJsonObject()) }
        put("favorites", JSONArray().apply { favorites.forEach { put(it.toJsonObject()) } })
        put("recents", JSONArray().apply { recents.forEach { put(it.toJsonObject()) } })
    }.toString()

    companion object {
        const val MAX_RECENTS = 8
        const val DEDUP_DISTANCE_METERS = 20.0

        fun fromJson(raw: String?): SavedPlacesModel {
            if (raw.isNullOrBlank()) return SavedPlacesModel()
            return runCatching {
                val root = JSONObject(raw)
                SavedPlacesModel(
                    home = root.optJSONObject("home")?.toPlaceResult(),
                    work = root.optJSONObject("work")?.toPlaceResult(),
                    favorites = root.optJSONArray("favorites").toPlaceList(),
                    recents = root.optJSONArray("recents").toPlaceList().take(MAX_RECENTS)
                )
            }.getOrDefault(SavedPlacesModel())
        }

        private fun PlaceResult.matchesPlace(other: PlaceResult): Boolean =
            name.trim().equals(other.name.trim(), ignoreCase = true) &&
                haversineMeters(coord, other.coord) <= DEDUP_DISTANCE_METERS

        // Pure Kotlin haversine so unit tests run without android.location.Location stubs.
        private fun haversineMeters(a: GeoCoord, b: GeoCoord): Double {
            val earthRadiusM = 6_371_000.0
            val dLat = Math.toRadians(b.latitude - a.latitude)
            val dLon = Math.toRadians(b.longitude - a.longitude)
            val lat1 = Math.toRadians(a.latitude)
            val lat2 = Math.toRadians(b.latitude)
            val h = sin(dLat / 2) * sin(dLat / 2) +
                cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
            return 2.0 * earthRadiusM * asin(sqrt(h.coerceIn(0.0, 1.0)))
        }

        private fun PlaceResult.toJsonObject(): JSONObject = JSONObject().apply {
            put("name", name)
            put("subtitle", subtitle)
            put("lat", coord.latitude)
            put("lon", coord.longitude)
        }

        private fun JSONObject.toPlaceResult(): PlaceResult? {
            val name = optString("name").takeIf { it.isNotBlank() } ?: return null
            val lat = optDouble("lat", Double.NaN)
            val lon = optDouble("lon", Double.NaN)
            if (!lat.isFinite() || !lon.isFinite()) return null
            return PlaceResult(name = name, subtitle = optString("subtitle"), coord = GeoCoord(lat, lon))
        }

        private fun JSONArray?.toPlaceList(): List<PlaceResult> {
            if (this == null) return emptyList()
            return (0 until length()).mapNotNull { idx -> optJSONObject(idx)?.toPlaceResult() }
        }
    }
}

class SavedPlacesStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(SavedPlacesModel.fromJson(prefs.getString(KEY_MODEL, null)))
    val state: StateFlow<SavedPlacesModel> = _state.asStateFlow()

    fun setHome(place: PlaceResult?) = update { it.withHome(place) }

    fun setWork(place: PlaceResult?) = update { it.withWork(place) }

    fun toggleFavorite(place: PlaceResult): Boolean {
        var nowFavorite = false
        update { model ->
            val next = model.toggleFavorite(place)
            nowFavorite = next.isFavorite(place)
            next
        }
        return nowFavorite
    }

    fun removeFavorite(place: PlaceResult) = update { it.removeFavorite(place) }

    fun recordRecent(place: PlaceResult) = update { it.withRecent(place) }

    fun clearRecents() = update { it.copy(recents = emptyList()) }

    private fun update(transform: (SavedPlacesModel) -> SavedPlacesModel) {
        val next = transform(_state.value)
        _state.value = next
        prefs.edit().putString(KEY_MODEL, next.toJson()).apply()
    }

    private companion object {
        const val PREFS_NAME = "navil_saved_places"
        const val KEY_MODEL = "model_json"
    }
}
