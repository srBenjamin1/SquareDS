package dev.lelonio.square.backend

import dev.lelonio.square.backend.youtube.YouTubeBackend
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class YouTubeDownloadRoutingTest {
    @Test fun songsAndVideosUseTheSameDownloadPipeline() {
        assertTrue(YouTubeBackend.isSong("ytmusic:track:fixture"))
        assertTrue(YouTubeBackend.isSong("ytmusic:video:fixture"))
        assertEquals("fixture", YouTubeBackend.videoIdOfUri("ytmusic:video:fixture"))
    }
    @Test fun OtherSourcesAndContainersAreNotYouTubeAudioFiles() {
        for (uri in listOf("spotify:track:fixture", "local:track:1", "ytmusic:album:fixture", "ytmusic:playlist:fixture")) {
            assertFalse(uri, YouTubeBackend.isSong(uri))
        }
    }
}
