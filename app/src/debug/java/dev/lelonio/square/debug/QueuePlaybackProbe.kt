package dev.lelonio.square.debug

import android.app.Instrumentation
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import dev.lelonio.square.backend.PlaybackHost
import dev.lelonio.square.backend.youtube.YouTubePlayerFactory
import dev.lelonio.square.data.CatalogTrack
import dev.lelonio.square.playback.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Debug-only, isolated players/controllers; never touches the user's service, queue or preferences. */
@androidx.media3.common.util.UnstableApi
class QueuePlaybackProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    private fun <T> main(action: () -> T): T {
        val task = FutureTask(action)
        runOnMainSync(task)
        return task.get()
    }
    private fun await(description: String, condition: () -> Boolean) {
        val until = android.os.SystemClock.elapsedRealtime() + 15000
        while (android.os.SystemClock.elapsedRealtime() < until) {
            if (main(condition)) return
            Thread.sleep(40)
        }
        error("Timed out: $description")
    }
    private fun fixture(name: String): CatalogTrack {
        val file = File(targetContext.cacheDir, "queue-probe-$name.wav")
        val samples = 44100 * 4
        val bytes = samples * 2
        val out = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(44100).putInt(88200)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(bytes)
        file.writeBytes(out.array())
        return CatalogTrack(android.net.Uri.fromFile(file).toString(), name, "SquareDS probe", album = "FIFO", durationMs = 4000)
    }
    private var checks = 0
    private fun verify(ok: Boolean, message: String) { check(ok) { message }; checks++ }

    override fun onStart() {
        val result = Bundle()
        try {
            val tracks = listOf("A", "B", "C", "D", "X", "Y", "Z", "R").associateWith(::fixture)
            main {
                val commands = PlaybackCommands(targetContext) { null }
                val native = PlayQueue()
                val source = listOf("A", "B", "C", "D").map { tracks.getValue(it).copy(uri = "spotify:track:$it") }
                native.replaceFromMediaItems(source.map { commands.toMediaItem(it, "spotify:playlist:probe", true, "Probe context") }, 0)
                for (name in listOf("X", "Y", "Z")) {
                    native.addFromMediaItems(native.items.size, listOf(commands.toMediaItem(tracks.getValue(name).copy(uri = "spotify:track:$name"), playNext = true)))
                }
                verify(native.items.map { it.title } == listOf("A", "X", "Y", "Z", "B", "C", "D"), "Spotify queue command metadata")
                verify(native.contextUri == "spotify:playlist:probe" && native.contextLabel == "Probe context", "context metadata lost")
                val identity = source.first().copy(albumUri = "spotify:album:probe", artistUri = "spotify:artist:probe", explicit = true)
                val item = commands.toMediaItem(identity)
                verify(item.mediaMetadata.extras?.getString(dev.lelonio.square.ui.EXTRA_ALBUM_URI) == identity.albumUri, "album identity lost")
                verify(item.mediaMetadata.extras?.getBoolean(dev.lelonio.square.ui.EXTRA_EXPLICIT) == true, "explicit rating lost")
            }
            for (youtube in listOf(false, true)) {
                val host = object : PlaybackHost {
                    override val context get() = targetContext
                    override val looper get() = Looper.getMainLooper()
                }
                val player = main { if (youtube) YouTubePlayerFactory.create(host) else LocalPlayerFactory.create(host) }
                val session = main { MediaSession.Builder(targetContext, player).build() }
                val firstFuture = main { MediaController.Builder(targetContext, session.token).buildAsync() }
                val secondFuture = main { MediaController.Builder(targetContext, session.token).buildAsync() }
                val first = firstFuture.get(15, TimeUnit.SECONDS)
                val second = secondFuture.get(15, TimeUnit.SECONDS)
                val upper = PlaybackCommands(targetContext) { first }
                val lower = PlaybackCommands(targetContext) { second }
                fun names() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaMetadata.title.toString() }
                fun enqueue(command: PlaybackCommands, name: String) {
                    main { command.enqueue(tracks.getValue(name)) }
                    await("enqueue $name") { names().contains(name) }
                }
                try {
                    main { player.volume = 0f; upper.play(listOf("A", "B", "C", "D").map(tracks::getValue), 0) }
                    await("decode synthetic audio") { player.isPlaying && player.currentPosition > 300 }
                    val before = main { player.currentPosition }
                    enqueue(upper, "X"); enqueue(lower, "Y"); enqueue(upper, "Z")
                    main {
                        verify(names() == listOf("A", "X", "Y", "Z", "B", "C", "D"), "two-controller FIFO: ${names()}")
                        verify(player.currentPosition >= before, "adding reset the playing position")
                        verify(player.playerError == null && player.playWhenReady, "adding interrupted playback")
                    }
                    main { lower.enqueueAll(listOf(tracks.getValue("R"))) }
                    await("automatic recommendation") { player.mediaItemCount == 8 }
                    main {
                        verify(names().last() == "R", "recommendation jumped the manual block")
                        player.pause()
                        player.shuffleModeEnabled = true
                        verify(names().take(4) == listOf("A", "X", "Y", "Z"), "shuffle changed manual FIFO")
                        verify(player.currentTimeline.getNextWindowIndex(player.currentMediaItemIndex, Player.REPEAT_MODE_OFF, true) == 1, "hidden shuffle order")
                        player.seekToNextMediaItem()
                        verify(player.currentMediaItem?.mediaMetadata?.title.toString() == "X", "skip missed manual entry")
                        player.repeatMode = Player.REPEAT_MODE_ONE
                        verify(player.repeatMode == Player.REPEAT_MODE_ONE, "repeat-one lost")
                        player.repeatMode = Player.REPEAT_MODE_ALL
                        verify(player.repeatMode == Player.REPEAT_MODE_ALL, "repeat-all lost")
                        val at = names().indexOf("Y")
                        val removed = player.getMediaItemAt(at)
                        player.removeMediaItem(at)
                        player.addMediaItem(at, restoreQueueItem(removed))
                        verify(names().take(4) == listOf("A", "X", "Y", "Z"), "undo did not restore exact position")
                        player.moveMediaItem(3, 2)
                        verify(names().take(4) == listOf("A", "X", "Z", "Y"), "manual reorder")
                        verify(names().size == names().toSet().size, "edit duplicated an entry")
                        player.shuffleModeEnabled = false
                    }
                    main { lower.enqueue(tracks.getValue("X")) }
                    await("explicit duplicate") { names().count { it == "X" } == 2 }
                    main {
                        val ids = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaMetadata.extras?.getString(EXTRA_QUEUE_ENTRY_ID) }
                        verify(ids.none { it == null } && ids.toSet().size == ids.size, "duplicate identities")
                        // A whole new list while shuffle is enabled must also expose its running order.
                        player.shuffleModeEnabled = true
                        player.setMediaItems(listOf("A", "B", "C").map { upper.toMediaItem(tracks.getValue(it)) }, 0, 0)
                        verify(player.currentMediaItem?.mediaMetadata?.title.toString() == "A", "new shuffled list lost chosen entry")
                        verify(player.currentTimeline.getNextWindowIndex(0, Player.REPEAT_MODE_OFF, true) == 1, "new list has hidden shuffle")
                        player.shuffleModeEnabled = false
                        player.repeatMode = Player.REPEAT_MODE_OFF
                        player.setMediaItems(listOf("A", "B").map { upper.toMediaItem(tracks.getValue(it)) }, 0, 3600)
                        player.prepare(); player.play()
                    }
                    await("natural transition") { player.currentMediaItem?.mediaMetadata?.title.toString() == "B" && player.isPlaying }
                    main { verify(player.playerError == null, "natural advance error") }
                    result.putString(if (youtube) "youtube_pipeline" else "local_pipeline", "PASS synthetic audio, two MediaControllers, FIFO, shuffle, repeat, edits, duplicates, natural advance")
                } finally {
                    main { first.release(); second.release(); session.release(); player.release() }
                }
            }
            result.putString("stream", "PASS total=$checks; synthetic local WAVs, no Spotify/YouTube account streams")
            finish(android.app.Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            result.putString("stream", "FAIL ${android.util.Log.getStackTraceString(failure)}")
            finish(android.app.Activity.RESULT_CANCELED, result)
        } finally {
            targetContext.cacheDir.listFiles()?.filter { it.name.startsWith("queue-probe-") }?.forEach(File::delete)
        }
    }
}
