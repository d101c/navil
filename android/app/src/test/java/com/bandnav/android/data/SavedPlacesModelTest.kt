package com.bandnav.android.data

import com.bandnav.android.model.GeoCoord
import com.bandnav.android.model.PlaceResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedPlacesModelTest {

    private fun place(name: String, lat: Double = -6.9175, lon: Double = 107.6191) =
        PlaceResult(name = name, subtitle = "$name subtitle", coord = GeoCoord(lat, lon))

    @Test
    fun `withHome and withWork set and clear slots`() {
        val home = place("Home Base", -6.9000, 107.6100)
        val work = place("Office", -6.9200, 107.6300)

        val updated = SavedPlacesModel().withHome(home).withWork(work)
        assertEquals(home, updated.home)
        assertEquals(work, updated.work)

        val cleared = updated.withHome(null).withWork(null)
        assertNull(cleared.home)
        assertNull(cleared.work)
    }

    @Test
    fun `toggleFavorite and isFavorite handle case and nearby coord matching`() {
        val p1 = place("Braga Street", -6.9175, 107.6095)
        val p1Nearby = place("braga street", -6.91755, 107.60955)
        val p2 = place("Alun-Alun", -6.9218, 107.6071)

        var model = SavedPlacesModel().toggleFavorite(p1)
        assertTrue(model.isFavorite(p1))
        assertTrue(model.isFavorite(p1Nearby))
        assertFalse(model.isFavorite(p2))

        model = model.toggleFavorite(p1Nearby)
        assertFalse(model.isFavorite(p1))
        assertTrue(model.favorites.isEmpty())
    }

    @Test
    fun `withRecent dedupes nearby matching names and keeps distinct locations`() {
        val first = place("Station", -6.9125, 107.6024)
        val other = place("Cafe", -6.9150, 107.6100)
        val sameNearby = place("station", -6.91255, 107.60245)
        val sameNameFar = place("Station", -6.9200, 107.6024)

        val model = SavedPlacesModel()
            .withRecent(first)
            .withRecent(other)
            .withRecent(sameNearby)
            .withRecent(sameNameFar)

        assertEquals(3, model.recents.size)
        assertEquals(sameNameFar, model.recents[0])
        assertEquals(sameNearby, model.recents[1])
        assertEquals(other, model.recents[2])
    }

    @Test
    fun `withRecent caps history at eight newest items`() {
        var model = SavedPlacesModel()
        for (i in 1..10) {
            model = model.withRecent(place("Place $i", -6.9 - i * 0.001, 107.6))
        }

        assertEquals(SavedPlacesModel.MAX_RECENTS, model.recents.size)
        assertEquals("Place 10", model.recents.first().name)
        assertEquals("Place 3", model.recents.last().name)
    }

    @Test
    fun `json round-trip preserves all fields and handles bad input`() {
        val original = SavedPlacesModel(
            home = place("Home", -6.9001, 107.6102),
            work = place("Work", -6.9203, 107.6304),
            favorites = listOf(place("Fav 1", -6.9100, 107.6200), place("Fav 2", -6.9110, 107.6210)),
            recents = listOf(place("Recent 1", -6.9150, 107.6050))
        )

        val restored = SavedPlacesModel.fromJson(original.toJson())
        assertEquals(original, restored)
        assertEquals(SavedPlacesModel(), SavedPlacesModel.fromJson(null))
        assertEquals(SavedPlacesModel(), SavedPlacesModel.fromJson(""))
        assertEquals(SavedPlacesModel(), SavedPlacesModel.fromJson("{not-json"))
    }
}
