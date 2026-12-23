package app.navimuse

import app.navimuse.net.Album
import app.navimuse.net.Playlist
import app.navimuse.net.Song
import app.navimuse.ui.DailyInfo
import app.navimuse.ui.Mix
import app.navimuse.ui.MixSeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MixTest {
    private fun song(id: String, title: String = "White Flag") =
        Song(id, title, "Fall Of Envy", "ar-1", "Poetic Rage", "al-1", null, 200, 1, 1, 2009, "flac", 900, false)

    @Test
    fun songRadioIsNamedAfterTheSong() {
        val mix = Mix(MixSeed.FromSong(song("s1")), song("s1"), listOf(song("s1"), song("s2", "Other")))
        assertEquals("White Flag radio", mix.name)
        assertEquals("White Flag", mix.title)
        assertEquals("Song radio", mix.seed.kind)
        assertEquals("Based on White Flag by Fall Of Envy", mix.basedOn)
        assertTrue(mix.found)
    }

    @Test
    fun aDailyMixIsNamedAfterTheAlbum() {
        val album = Album("al-1", "Poetic Rage", "Fall Of Envy", "ar-1", null, 10, 2400, 2009, "Metal", false)
        val mix = Mix(MixSeed.FromAlbum(album), song("s3", "Track Three"), listOf(song("s3", "Track Three")))
        assertEquals("Daily Mix: Poetic Rage", mix.name)
        assertEquals("Poetic Rage", mix.title)
        assertEquals("Daily Mix", mix.seed.kind)
        assertEquals("Based on Poetic Rage by Fall Of Envy", mix.basedOn)
        // Nothing similar came back: just the song it started from.
        assertFalse(mix.found)
    }

    @Test
    fun theSameStartGivesTheSameMixButEachSurpriseIsNew() {
        assertEquals(MixSeed.FromSong(song("s1")).key, MixSeed.FromSong(song("s1")).key)
        assertNotEquals(MixSeed.Surprise(1).key, MixSeed.Surprise(2).key)
    }

    @Test
    fun aDailyMixFromHomeIsNumberedAndNamesItsArtists() {
        val album = Album("al-1", "Poetic Rage", "Fall Of Envy", "ar-1", null, 10, 2400, 2009, "Metal", false)
        val songs = listOf(song("s3", "Track Three"), song("s4", "Track Four"))
        val mix = Mix(MixSeed.FromAlbum(album), songs[0], songs, daily = DailyInfo(2, "dm:ar-1", "Fall Of Envy, Skillet and more", "Metal"))
        assertEquals("Daily Mix 2", mix.title)
        assertEquals("Daily Mix 2", mix.name)
        assertEquals("Metal · Fall Of Envy, Skillet and more", mix.basedOn)
        // Its songs carry the mix, so skips and hides are remembered for it.
        assertEquals("dm:ar-1", mix.context)
        // From an album's page: named after the album, still with its mix.
        val page = Mix(MixSeed.FromAlbum(album), songs[0], songs, daily = DailyInfo(null, "dm:ar-1"))
        assertEquals("Daily Mix: Poetic Rage", page.name)
        assertEquals("Based on Poetic Rage by Fall Of Envy", page.basedOn)
        assertEquals("dm:ar-1", page.context)
        // Song radio isn't a Daily Mix.
        assertEquals(null, Mix(MixSeed.FromSong(songs[0]), songs[0], songs).context)
    }

    @Test
    fun aPlaylistsMixIsNamedAfterItAndRemembersItsSkips() {
        val gym = Playlist("pl-1", "Gym", 40, 9000, "me", false, null, null)
        val songs = listOf(song("s3", "Track Three"), song("s4", "Track Four"))
        val mix = Mix(MixSeed.FromPlaylist(gym), songs[0], songs)
        assertEquals("Gym mix", mix.title)
        assertEquals("Gym mix", mix.name)
        assertEquals("Songs that fit Gym and aren't in it yet", mix.basedOn)
        assertEquals("Playlist mix", mix.seed.kind)
        assertEquals("dm:playlist:pl-1", mix.context)
        // AudioMuse-AI's own playlists: a readable name, and never one it would delete.
        val auto = Mix(MixSeed.FromPlaylist(gym.copy(name = "Rock_Fast_automatic")), songs[0], songs)
        assertEquals("Rock Fast mix", auto.name)
    }
}
