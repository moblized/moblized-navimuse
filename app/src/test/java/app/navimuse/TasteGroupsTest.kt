package app.navimuse

import app.navimuse.mixes.TasteGroups
import app.navimuse.mixes.TasteGroups.Group
import app.navimuse.mixes.TasteGroups.Taste
import app.navimuse.net.Album
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TasteGroupsTest {
    private fun album(id: String, artist: String, genre: String? = null, plays: Int = 0) =
        Album(id, "Album $id", artist, "ar-$artist", null, 10, 2400, 2020, genre, false, plays)

    private fun taste(name: String, weight: Double, genre: String? = null, picked: Boolean = false) =
        Taste("ar-$name", "ar-$name", name, weight, listOf(album("al-$name", name, genre)), genre, picked)

    private fun names(groups: List<Group>) = groups.map { g -> g.artists.map { it.name } }

    @Test
    fun yourArtistsComeFromWhatYouPlayMost() {
        val frequent = listOf(
            album("h1", "HARDY", "Country", plays = 40),
            album("s1", "Skillet", "Christian Rock", plays = 30),
            album("h2", "HARDY", "Country", plays = 25),
        )
        val tastes = TasteGroups.tastes(frequent, liked = listOf(album("m1", "Muse", "Rock"), album("h3", "HARDY")))
        assertEquals(listOf("HARDY", "Skillet", "Muse"), tastes.map { it.name })
        // HARDY's two albums count together; a picked album of an artist you play counts for them too.
        assertEquals(40.0 + 25 + 30, tastes[0].weight, 0.001)
        assertEquals(listOf("h1", "h2", "h3"), tastes[0].albums.map { it.id })
        assertEquals("Country", tastes[0].genre)
        assertFalse(tastes[0].picked)
        // Muse is only picked: as much as a typical album you play.
        assertTrue(tastes[2].picked)
        assertEquals(30.0, tastes[2].weight, 0.001)
    }

    @Test
    fun withoutPlayCountsTheOrderDecides() {
        val tastes = TasteGroups.tastes(listOf(album("a", "A"), album("b", "B"), album("c", "C")))
        assertEquals(listOf(3.0, 2.0, 1.0), tastes.map { it.weight })
    }

    @Test
    fun genresAreGroupedIntoKindsOfMusic() {
        assertEquals("country", TasteGroups.family("Country Rock"))
        assertEquals("country", TasteGroups.family("Bro-Country"))
        assertEquals("punk", TasteGroups.family("Pop Punk"))
        assertEquals("hip hop", TasteGroups.family("Hip-Hop/Rap"))
        assertEquals("metal", TasteGroups.family("Christian Metal"))
        assertEquals("electronic", TasteGroups.family("Synthpop"))
        assertEquals("reggae", TasteGroups.family("Dancehall"))
        // A tag it doesn't know still matches the same tag.
        assertEquals("animesongs", TasteGroups.family("Anime Songs"))
        assertNull(TasteGroups.family(" "))
        assertNull(TasteGroups.family(null))
    }

    @Test
    fun artistsThatSoundAlikeShareAMix() {
        val tastes = listOf(
            taste("HARDY", 50.0, "Country"),
            taste("Skillet", 40.0, "Christian Rock"),
            taste("Morgan Wallen", 30.0, "Pop"),
            taste("Breaking Benjamin", 20.0, "Alternative"),
        )
        // AudioMuse-AI says Morgan Wallen sounds like HARDY, and Breaking Benjamin like Skillet,
        // even though their genre tags say otherwise.
        val sounds = mapOf("ar-HARDY" to setOf("ar-Morgan Wallen"), "ar-Breaking Benjamin" to setOf("ar-Skillet"))
        assertEquals(
            listOf(listOf("HARDY", "Morgan Wallen"), listOf("Skillet", "Breaking Benjamin")),
            names(TasteGroups.group(tastes, sounds)),
        )
    }

    @Test
    fun withoutSoundsTheKindOfMusicGroupsThem() {
        val tastes = listOf(
            taste("HARDY", 50.0, "Country"),
            taste("Skillet", 40.0, "Christian Rock"),
            taste("Luke Combs", 30.0, "Contemporary Country"),
            taste("Lofi Kid", 10.0, null),
        )
        assertEquals(
            listOf(listOf("HARDY", "Luke Combs"), listOf("Skillet"), listOf("Lofi Kid")),
            names(TasteGroups.group(tastes)),
        )
        assertEquals("Country", TasteGroups.group(tastes)[0].label)
    }

    @Test
    fun countryHasNoPlaceInAMetalMix() {
        assertTrue(TasteGroups.clashes("Country", listOf("Neue Deutsche Härte", "Industrial Metal")))
        assertTrue(TasteGroups.clashes("Contemporary Country", listOf("Metal", "Gothic Rock")))
        assertFalse(TasteGroups.clashes("Hard Rock", listOf("Industrial Metal")))
        assertFalse(TasteGroups.clashes("Country", listOf("Metal", "Americana")))
        // Without tags to go by, nothing clashes.
        assertFalse(TasteGroups.clashes(null, listOf("Metal")))
        assertFalse(TasteGroups.clashes("Country", listOf(null, "Anime Songs")))
        // Not even when AudioMuse-AI says the artists sound alike.
        val tastes = listOf(taste("Eisbrecher", 50.0, "Industrial Metal"), taste("Kane Brown", 30.0, "Country"))
        val sounds = mapOf("ar-Eisbrecher" to setOf("ar-Kane Brown"))
        assertEquals(listOf(listOf("Eisbrecher"), listOf("Kane Brown")), names(TasteGroups.group(tastes, sounds)))
    }

    @Test
    fun aFullMixStartsAnotherOfTheSameKind() {
        val tastes = (1..5).map { taste("Country $it", 10.0 - it, "Country") }
        assertEquals(
            listOf(listOf("Country 1", "Country 2", "Country 3"), listOf("Country 4", "Country 5")),
            names(TasteGroups.group(tastes, max = 3)),
        )
    }

    @Test
    fun groupingOffIsOneArtistPerMix() {
        val tastes = listOf(taste("HARDY", 50.0, "Country"), taste("Luke Combs", 30.0, "Country"))
        assertEquals(listOf(listOf("HARDY"), listOf("Luke Combs")), names(TasteGroups.group(tastes, together = false)))
    }

    @Test
    fun aNarrowTasteGetsFewerMixes() {
        val groups = listOf(
            Group(listOf(taste("HARDY", 90.0))),
            Group(listOf(taste("Skillet", 30.0))),
            // Hardly played: not a mix of its own.
            Group(listOf(taste("Once", 2.0))),
        )
        assertEquals(listOf(listOf("HARDY"), listOf("Skillet")), names(TasteGroups.pick(groups)))
    }

    @Test
    fun neverMoreThanSixMixes() {
        val groups = (1..10).map { Group(listOf(taste("A$it", 100.0 - it))) }
        assertEquals(6, TasteGroups.pick(groups).size)
    }

    @Test
    fun whatYouPickedStillGetsTwoMixes() {
        val played = (1..6).map { Group(listOf(taste("P$it", 100.0 - it))) }
        val picked = (1..3).map { Group(listOf(taste("L$it", 50.0, picked = true))) }
        assertEquals(
            listOf("P1", "P2", "P3", "P4", "L1", "L2"),
            TasteGroups.pick(played + picked).map { it.lead.name },
        )
        // A narrow taste isn't padded out with picks beyond their two.
        assertEquals(
            listOf("P1", "L1", "L2"),
            TasteGroups.pick(played.take(1) + picked).map { it.lead.name },
        )
    }

    @Test
    fun aNewAccountsMixesAreWhatItPicked() {
        val picked = (1..4).map { Group(listOf(taste("L$it", 1.0, picked = true))) }
        assertEquals(listOf("L1", "L2", "L3", "L4"), TasteGroups.pick(picked).map { it.lead.name })
    }

    @Test
    fun listsTakeTurns() {
        assertEquals(listOf(1, 10, 2, 20, 3), TasteGroups.takeTurns(listOf(listOf(1, 2, 3), listOf(10, 20))))
    }
}
