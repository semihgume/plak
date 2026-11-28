package app.plak.ui

import app.plak.innertube.NetworkException
import app.plak.innertube.ParseException
import app.plak.innertube.ServiceLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Robolectric only because failures are written to the event log, which mirrors to logcat.
@RunWith(RobolectricTestRunner::class)
class OpenLinkTest {
    private val catalog = FakeCatalog()
    private val olak = "OLAK5uy_mjQZVqXRnRdjC0H4RNbWffiMqpzZ125wE"

    private fun newOpener() = OpenLinkViewModel(catalog, testScope())

    private fun target(vm: OpenLinkViewModel): LinkTarget = runBlocking { withTimeout(5_000) { vm.targets.first() } }
    private fun noTarget(vm: OpenLinkViewModel): LinkTarget? = runBlocking { withTimeoutOrNull(200) { vm.targets.first() } }

    @Test
    fun `songs, albums, artists and playlists lead where they say, without a request`() {
        val vm = newOpener()
        val cases = mapOf(
            ServiceLink.SongLink("dQw4w9WgXcQ") to LinkTarget.PlaySong("dQw4w9WgXcQ"),
            ServiceLink.AlbumLink("MPREb_tYc3r7GY2KB") to LinkTarget.Open(AlbumRoute("MPREb_tYc3r7GY2KB")),
            ServiceLink.ArtistLink("UCQm-Fc8TAF3c1hJffBPjxgw") to LinkTarget.Open(ArtistRoute("UCQm-Fc8TAF3c1hJffBPjxgw")),
            ServiceLink.PlaylistLink("PLabcdefghijklmnopqrstuvwxyz012345") to
                LinkTarget.Open(CatalogPlaylistRoute("PLabcdefghijklmnopqrstuvwxyz012345")),
        )
        for ((link, expected) in cases) {
            vm.open(link)
            assertEquals(expected, target(vm))
        }
        assertTrue(catalog.calls.isEmpty())
    }

    @Test
    fun `an album's audio playlist opens the album page`() {
        catalog.playlistHandler = { id, _ ->
            playlistPage(songs(1..2).map { it.copy(albumId = "MPREb_tYc3r7GY2KB") }, null).copy(playlistId = id, title = "")
        }
        val vm = newOpener()
        vm.open(ServiceLink.PlaylistLink(olak))
        assertEquals(LinkTarget.Open(AlbumRoute("MPREb_tYc3r7GY2KB")), target(vm))
        assertEquals(listOf("playlist:$olak:null"), catalog.calls)
    }

    @Test
    fun `an audio playlist whose songs name no album opens as a playlist`() {
        catalog.playlistHandler = { _, _ -> playlistPage(songs(1..2), null) }
        val vm = newOpener()
        vm.open(ServiceLink.PlaylistLink(olak))
        assertEquals(LinkTarget.Open(CatalogPlaylistRoute(olak)), target(vm))
    }

    @Test
    fun `a failed lookup says whether the network was the reason`() {
        catalog.playlistHandler = { _, _ -> throw NetworkException("offline") }
        val vm = newOpener()
        vm.open(ServiceLink.PlaylistLink(olak))
        assertEquals(LinkTarget.Failed(network = true), target(vm))

        catalog.playlistHandler = { _, _ -> throw ParseException("odd") }
        vm.open(ServiceLink.PlaylistLink(olak))
        assertEquals(LinkTarget.Failed(network = false), target(vm))
    }

    @Test
    fun `a newer link replaces one still being looked up`() {
        val gate = CompletableDeferred<Unit>()
        catalog.playlistHandler = { _, _ ->
            gate.await()
            playlistPage(songs(1..1).map { it.copy(albumId = "MPREb_old") }, null)
        }
        val vm = newOpener()
        vm.open(ServiceLink.PlaylistLink(olak))
        vm.open(ServiceLink.ArtistLink("UCQm-Fc8TAF3c1hJffBPjxgw"))
        assertEquals(LinkTarget.Open(ArtistRoute("UCQm-Fc8TAF3c1hJffBPjxgw")), target(vm))
        gate.complete(Unit)
        assertNull(noTarget(vm))
    }
}
