package app.navimuse

import app.navimuse.mixes.Tastes
import app.navimuse.net.Artist
import app.navimuse.net.Genre
import org.junit.Assert.assertEquals
import org.junit.Test

class TastesTest {
    private fun artist(id: String, name: String = id, albums: Int = 1) = Artist(id, name, null, albums, null, false)

    @Test
    fun favouritesThenMostPlayedThenTheBiggest() {
        val all = listOf(
            artist("a", "Adele", 3),
            artist("b", "beck", 9),
            artist("c", "Coldplay", 9),
            artist("d", "Daft Punk", 1),
            artist("e", "Eminem", 2),
            artist("a", "Adele", 3),
        )
        val order = Tastes.order(all, favourites = setOf("e", "a"), played = listOf("d", "c", "d")).map { it.id }
        assertEquals(listOf("a", "e", "d", "c", "b"), order)
    }

    @Test
    fun theBiggestGenresAreOffered() {
        val genres = listOf(Genre("Rock", 900, 50), Genre("", 5000, 1), Genre("Jazz", 100, 9), Genre("rock", 10, 1), Genre("Pop", 500, 20))
        assertEquals(listOf("Rock", "Pop", "Jazz"), Tastes.topGenres(genres).map { it.name })
        assertEquals(Tastes.GENRES, Tastes.topGenres((1..60).map { Genre("G$it", it, 1) }).size)
    }

    @Test
    fun onlyWhatChangedIsSent() {
        assertEquals(mapOf("new" to true, "gone" to false), Tastes.changes(setOf("kept", "gone"), setOf("kept", "new")))
        assertEquals(emptyMap<String, Boolean>(), Tastes.changes(setOf("a"), setOf("a")))
    }
}
