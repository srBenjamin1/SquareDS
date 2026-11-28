package dev.lelonio.square.playback

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import dev.lelonio.square.data.CatalogTrack
import dev.lelonio.square.ui.*

/** Both activities send the same intent; the service decides the insertion index. */
@UnstableApi
class PlaybackCommands(private val context: Context, private val currentPlayer: () -> Player?) {
    fun play(
        tracks: List<CatalogTrack>,
        index: Int,
        contextUri: String? = null,
        asContext: Boolean = false,
        contextLabel: String = "",
        /**
         * Where in the track to start, for playback that is being picked up
         * rather than begun: bringing the music back from another device is the
         * one caller that has somewhere to resume from. Starting at zero and
         * seeking afterwards is not the same thing, and sounds like it: the
         * track begins, then jumps.
         */
        positionMs: Long = 0L,
    ) {
        val player = currentPlayer() ?: return

        // An episode picks up where the listener left it, from whichever list
        // it was tapped in; see EpisodeProgress.
        val tapped = tracks.getOrNull(index)
        @Suppress("NAME_SHADOWING")
        val positionMs = if (positionMs == 0L && tapped?.isEpisode == true) {
            (context.applicationContext as dev.lelonio.square.SquareApplication).episodeProgress.resumeFor(tapped)
        } else {
            positionMs
        }

        // Offline, the queue is only what can actually be played.
        //
        // The rows for the rest are already inert, so nothing here is being
        // taken away that the listener could have chosen — but a queue is not
        // only what was tapped. Left whole it would advance into a track that
        // cannot be fetched, and the silence after a downloaded song would look
        // like the download had failed rather than like the song after it was
        // never here. Files on the phone play in every mode; they were never
        // coming over the network.
        val reachable = if (!dev.lelonio.square.playback.OfflineMode.active.value) {
            tracks
        } else {
            val here = (context.applicationContext as dev.lelonio.square.SquareApplication)
                .downloads.files.value
            tracks.filter { it.uri.startsWith("local:") || it.localFile != null || it.uri in here }
        }

        // One player plays a queue: Spotify's engine or the phone's own files,
        // not both. A Spotify playlist's local entries are Spotify's to play —
        // the engine opens the matched file between the streamed tracks — and
        // an entry with no file on this phone is left out, as the engine could
        // only skip it. The phone's own shelf plays on the files' own player.
        val local = dev.lelonio.square.data.LocalLibrary
        val tappedLocal = tracks.getOrNull(index)?.uri?.let(local::isLocal) == true
        val playable = reachable.filter {
            local.isLocal(it.uri) == tappedLocal && (!local.isSpotifyLocal(it.uri) || it.localFile != null)
        }
        if (playable.isEmpty()) return

        // The song that was tapped keeps its place, wherever the filtering left
        // it; falling back to the top rather than to whatever now sits at the
        // old index, which would be a different song entirely.
        val start = if (tapped in playable) tracks.take(index.coerceAtLeast(0)).count { it in playable } else 0

        player.setMediaItems(
            // The phone's files out of a Spotify playlist are not that
            // playlist to the engine, which would load the context from
            // Spotify and play its tracks instead.
            playable.map {
                val spotifyContext = tappedLocal && contextUri?.startsWith("spotify:") == true
                toMediaItem(it, contextUri.takeUnless { spotifyContext }, asContext && !spotifyContext, contextLabel)
            },
            start,
            positionMs,
        )
        player.prepare()
        player.play()
    }

    /**
     * Adds a manual request after the pending manual FIFO block.
     *
     * Starts playback when nothing is loaded: queueing onto an idle player and
     * having nothing happen reads as the gesture having failed.
     */
    fun enqueue(track: CatalogTrack) {
        val player = currentPlayer() ?: return
        if (!dev.lelonio.square.data.local.LocalQueuePolicy.canAppend(player.currentMediaItem?.mediaId, track.uri)) {
            android.widget.Toast.makeText(context, context.getString(dev.lelonio.square.R.string.local_no_mixed_queue), android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val wasEmpty = player.mediaItemCount == 0
        // The index is a formality: the item asks to play next and the queue in
        // the service picks the place, because only it knows where the run of
        // already-queued tracks ends.
        player.addMediaItem(toMediaItem(track, playNext = true))
        if (wasEmpty) {
            player.prepare()
            player.play()
        } else {
            // Said, because nothing on screen changes: the song went somewhere
            // the listener cannot see from here.
            android.widget.Toast.makeText(
                context,
                context.getString(dev.lelonio.square.R.string.added_to_queue, track.name),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    /**
     * Appends multiple tracks to the end of the queue (used for continuous Autoplay).
     */
    fun enqueueAll(tracks: List<CatalogTrack>) {
        val player = currentPlayer() ?: return
        if (tracks.isEmpty()) return
        val wasEmpty = player.mediaItemCount == 0
        val first = player.currentMediaItem?.mediaId ?: tracks.first().uri
        val items = tracks.filter { dev.lelonio.square.data.local.LocalQueuePolicy.canAppend(first, it.uri) }
            .map { toMediaItem(it, playNext = false) }
        if (items.isEmpty()) return
        player.addMediaItems(items)
        if (wasEmpty) {
            player.prepare()
            player.play()
        }
    }

    fun toMediaItem(
        track: CatalogTrack,
        contextUri: String? = null,
        asContext: Boolean = false,
        contextLabel: String = "",
        playNext: Boolean = false,
    ): MediaItem =
        MediaItem.Builder()
            // The media id carries the track's URI; PlayQueue refuses anything else.
            .setMediaId(track.uri)
            // The same URI again, as the thing to play. The librespot player
            // ignores it and works off the media id, but ExoPlayer — which is
            // what the YouTube backend uses — plays the URI and nothing else;
            // its resolver turns a `ytmusic:` one into a real stream at load.
            .setUri(track.uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.name)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.album)
                    // Left unset when unknown rather than sent as zero: some of
                    // YouTube's shelves carry no length, and a zero here would
                    // win over the one the player works out from the stream.
                    .setDurationMs(track.durationMs.takeIf { it > 0 })
                    // The copy saved beside the download, when there is one.
                    //
                    // Not a fallback but a preference, the same way the app's
                    // own artwork reads it: the URL names the picture, so the
                    // bytes cannot have changed, and a file plays offline while
                    // a URL is a fetch that fails. The notification was the one
                    // place still handed the URL, so a downloaded song played
                    // with a blank tile on the lock screen.
                    .setArtworkUri(
                        track.artworkUrl?.let { url ->
                            dev.lelonio.square.download.DownloadExtras.fileOf(url, "art")
                                ?.let(android.net.Uri::fromFile)
                                ?: android.net.Uri.parse(url)
                        },
                    )
                    // Where the queue came from, carried with the item because
                    // the engine lives in the service and this is the only
                    // channel between them that survives the session boundary.
                    .setExtras(
                        android.os.Bundle().apply {
                            putString(EXTRA_QUEUE_ENTRY_ID, java.util.UUID.randomUUID().toString())
                            contextUri?.let { putString(EXTRA_CONTEXT_URI, it) }
                            putBoolean(EXTRA_CONTEXT_ORDERED, asContext)
                            if (contextLabel.isNotEmpty()) {
                                putString(EXTRA_CONTEXT_LABEL, contextLabel)
                            }
                            // So the artist's name in the player is a way to
                            // reach them, rather than a caption.
                            track.artistUri?.let { putString(EXTRA_ARTIST_URI, it) }
                            // And the record, so its name under the title is a
                            // way in as well.
                            track.albumUri?.let { putString(EXTRA_ALBUM_URI, it) }
                            // Marked in the player the way every other client
                            // marks it, and only when it is true.
                            if (track.explicit) putBoolean(EXTRA_EXPLICIT, true)
                            // And each credited artist separately, so a track
                            // by two people opens the one that was pressed.
                            val credited = track.artists.filter { it.uri != null }
                            if (credited.isNotEmpty()) {
                                putStringArrayList(
                                    EXTRA_ARTIST_NAMES,
                                    ArrayList(credited.map { it.name }),
                                )
                                putStringArrayList(
                                    EXTRA_ARTIST_URIS,
                                    ArrayList(credited.map { it.uri!! }),
                                )
                            }
                            if (playNext) putBoolean(EXTRA_PLAY_NEXT, true)
                        },
                    )
                    .build(),
            )
            .build()
}

const val EXTRA_QUEUE_ENTRY_ID = "dev.lelonio.square.QUEUE_ENTRY_ID"
const val EXTRA_QUEUE_RESTORE_POSITION = "dev.lelonio.square.QUEUE_RESTORE_POSITION"

/** Undo restores a position, rather than issuing a new manual FIFO request. */
fun restoreQueueItem(item: MediaItem): MediaItem = item.buildUpon().setMediaMetadata(
    item.mediaMetadata.buildUpon().setExtras(android.os.Bundle(item.mediaMetadata.extras ?: android.os.Bundle()).apply {
        putBoolean(EXTRA_QUEUE_RESTORE_POSITION, true)
    }).build(),
).build()
