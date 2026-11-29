package app.navimuse

import app.navimuse.watchlink.WatchProtocol
import app.navimuse.watchlink.WatchProtocol.Command
import app.navimuse.watchlink.WatchProtocol.Entry
import app.navimuse.watchlink.WatchProtocol.Kind
import app.navimuse.watchlink.WatchProtocol.ListAnswer
import app.navimuse.watchlink.WatchProtocol.Play
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class WatchProtocolTest {
    @Test
    fun listsGoThereAndBack() {
        val answer = ListAnswer(
            WatchProtocol.Lists.PLAYLISTS,
            listOf(Entry("p1", "Road trip: \"loud\"", "42 songs"), Entry("p2", "Sleep", "")),
        )
        assertEquals(answer, WatchProtocol.decodeList(WatchProtocol.encodeList(answer)))

        val failed = ListAnswer(WatchProtocol.Lists.RECENT, emptyList(), "Can't reach your server.")
        assertEquals(failed, WatchProtocol.decodeList(WatchProtocol.encodeList(failed)))
    }

    @Test
    fun badListsAreIgnored() {
        assertNull(WatchProtocol.decodeList("not json".toByteArray()))
        // Entries without an id are dropped.
        val a = WatchProtocol.decodeList("""{"what":"recent","entries":[{"name":"x"},{"id":"a1","name":"Album"}]}""".toByteArray())!!
        assertEquals(listOf(Entry("a1", "Album", "")), a.entries)
        assertNull(a.error)
    }

    @Test
    fun playCommandsGoThereAndBack() {
        assertEquals(Play(Kind.PLAYLIST, "abc", shuffle = true), WatchProtocol.parsePlay(Command.playPlaylist("abc", shuffle = true)))
        assertEquals(Play(Kind.PLAYLIST, "abc", shuffle = false), WatchProtocol.parsePlay(Command.playPlaylist("abc", shuffle = false)))
        // Ids can have colons in them.
        assertEquals(Play(Kind.ALBUM, "al:1", shuffle = false), WatchProtocol.parsePlay(Command.playAlbum("al:1")))
        assertNull(WatchProtocol.parsePlay(Command.NEXT))
        assertNull(WatchProtocol.parsePlay("song:-:x"))
        assertNull(WatchProtocol.parsePlay("album:-:"))
    }

    @Test
    fun phoneAndWatchSpeakTheSameProtocol() {
        // Tests run from the app/ folder; the watch app keeps its own copy.
        val phone = File("src/main/java/app/navimuse/watchlink/WatchProtocol.kt")
        val watch = File("../wear/src/main/java/app/navimuse/watchlink/WatchProtocol.kt")
        assertEquals(phone.readText(), watch.readText())
    }
}
