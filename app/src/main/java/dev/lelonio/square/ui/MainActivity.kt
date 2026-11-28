package dev.lelonio.square.ui

import android.content.ComponentName
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import dev.lelonio.square.data.CatalogTrack
import dev.lelonio.square.playback.PlaybackService
import dev.lelonio.square.thor.ui.ThorActivity

/**
 * Owns the connection to the playback service; everything visual lives in
 * [SquareApp].
 *
 * The controller is activity-scoped rather than kept in a ViewModel because it
 * has to be released when the UI goes away — the session keeps playing without
 * it, and holding one from a backgrounded app leaks a binder connection.
 */
@UnstableApi
private const val ACTION_LISTEN = "dev.lelonio.square.LISTEN_ONLY"
private const val ACTION_TOGGLE = "dev.lelonio.square.PIP_TOGGLE"
const val EXTRA_THOR_BYPASS = "dev.lelonio.square.THOR_BYPASS"
const val ACTION_THOR_MODE_CHANGED = "dev.lelonio.square.THOR_MODE_CHANGED"

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MainActivity : ComponentActivity() {

    private var controller by mutableStateOf<MediaController?>(null)
    private var controllerGeneration = 0
    private lateinit var displayCoordinator: dev.lelonio.square.thor.display.ThorDisplayManager
    private var thorPlayerMode by mutableStateOf(false)
    private var lowerOnly by mutableStateOf(false)
    private val thorModeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
            if (intent.action != ACTION_THOR_MODE_CHANGED) return
            if (intent.getBooleanExtra("launch_failed", false)) {
                fallbackToSingleScreen()
            } else reconcileDisplays()
        }
    }

    private fun fallbackToSingleScreen() {
        thorPlayerMode = false
        lowerOnly = false
        dev.lelonio.square.thor.display.ThorPresentation.reset()
        displayCoordinator.closePair(this)
    }

    private var lastDisplayPair: Pair<Int, Int?>? = null
    private fun reconcileDisplays() {
        if (!::displayCoordinator.isInitialized || isFinishing || isDestroyed) return
        val pair = displayCoordinator.displays.value
        // Lid/system sleep is not a disconnection: retain LOWER_ONLY until the panels wake.
        if (pair.isSleeping && appPreferences().thorMode.value && !intent.getBooleanExtra(EXTRA_THOR_BYPASS, false)) return
        if (!appPreferences().thorMode.value || intent.getBooleanExtra(EXTRA_THOR_BYPASS, false) ||
            pair.secondaryId == null || !displayCoordinator.supportsSecondaryActivities) {
            lastDisplayPair = null
            if (thorPlayerMode || lowerOnly) {
                fallbackToSingleScreen()
                // A hidden lower-only host must become usable when its browser display disappears.
                displayCoordinator.restorePlayer(this)
            }
            return
        }
        val mapping = pair.primaryId to pair.secondaryId
        if (mapping == lastDisplayPair && thorPlayerMode) return
        lastDisplayPair = mapping
        if (windowManager.defaultDisplay.displayId != pair.primaryId && !displayCoordinator.restorePlayer(this)) {
            fallbackToSingleScreen()
            return
        }
        thorPlayerMode = displayCoordinator.launchPanel(this)
        if (!thorPlayerMode) {
            fallbackToSingleScreen()
            android.widget.Toast.makeText(this, getString(dev.lelonio.square.R.string.dual_screen_unavailable), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(thorModeReceiver) }
        if (::displayCoordinator.isInitialized) displayCoordinator.close()
        super.onDestroy()
    }

    /**
     * Below Android 13 nothing applies the chosen language for us, so every
     * resource this activity reads has to come from a context that carries it.
     */
    override fun attachBaseContext(base: android.content.Context) {
        val store = (base.applicationContext as dev.lelonio.square.SquareApplication).language
        super.attachBaseContext(store.wrap(base))
    }

    private fun appPreferences() =
        (application as dev.lelonio.square.SquareApplication).preferences

    /**
     * Bumped when something asks for the player to be open — the notification,
     * for now.
     *
     * A counter rather than a flag: two taps in a row are two requests, and a
     * boolean that is already true the second time would be ignored.
     */
    private var openPlayer by mutableStateOf(0)

    /**
     * A Spotify link the app was opened with.
     *
     * Carries a number for the same reason [openPlayer] does: the same link
     * twice is two requests, and a plain string would look unchanged the second
     * time.
     */
    private var link by mutableStateOf<LinkRequest?>(null)

    /** The screen's fastest mode while the app is on screen; see the class. */
    private val touchRefreshRate = TouchRefreshRate(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(
            this,
            thorModeReceiver,
            android.content.IntentFilter(ACTION_THOR_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        displayCoordinator = dev.lelonio.square.thor.display.ThorDisplayManager(this)
        lifecycleScope.launch {
            displayCoordinator.displays.collect { reconcileDisplays() }
        }
        lifecycleScope.launch {
            dev.lelonio.square.thor.display.ThorPresentation.mode.collect { mode ->
                lowerOnly = mode == dev.lelonio.square.thor.display.ThorPresentation.Mode.LOWER_ONLY
                if (thorPlayerMode && lowerOnly) {
                    val manager = dev.lelonio.square.thor.display.ThorDisplayManager(this@MainActivity)
                    try {
                        if (manager.launchPanel(this@MainActivity)) {
                            if (!moveTaskToBack(true)) dev.lelonio.square.thor.display.ThorPresentation.reset()
                        }
                        else dev.lelonio.square.thor.display.ThorPresentation.reset()
                    } finally { manager.close() }
                }
            }
        }
        // Transparent bars; SquareTheme sets the icon colour, because it is the
        // only place that knows whether the app is currently light or dark.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
        )
        if (intent?.opensPlayer() == true) {
            openPlayer++
        }
        intent?.let(::takeLink)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                dev.lelonio.square.playback.websdk.WebSdkRecovery.setupRequests.collect { request ->
                    if (request > 0) {
                        dev.lelonio.square.playback.websdk.WebSdkRecovery.consume(request)
                        startActivity(android.content.Intent(this@MainActivity,
                            dev.lelonio.square.playback.websdk.WebSdkActivity::class.java)
                            .putExtra("recovery", true))
                    }
                }
            }
        }

        setContent {
            dev.lelonio.square.ui.theme.ChosenTheme {
                if (thorPlayerMode && lowerOnly) {
                    // Release this composition's video surfaces while the upper task is hidden.
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier)
                } else if (thorPlayerMode) {
                    dev.lelonio.square.ui.theme.SquareTheme(darkTheme = true) {
                        SquareApp(
                            player = controller,
                            onPlay = ::play,
                            onEnqueue = ::enqueue,
                            onEnqueueAll = ::enqueueAll,
                            openPlayer = openPlayer,
                            link = link,
                            playerOnly = true,
                            onSwitchDisplay = {
                                dev.lelonio.square.thor.display.ThorPresentation.select(
                                    dev.lelonio.square.thor.display.ThorPresentation.Mode.LOWER_ONLY)
                            },
                        )
                    }
                } else {
                    SquareApp(
                        player = controller,
                        onPlay = ::play,
                        onEnqueue = ::enqueue,
                        onEnqueueAll = ::enqueueAll,
                        openPlayer = openPlayer,
                        link = link,
                    )
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (thorPlayerMode && dev.lelonio.square.thor.input.ThorInputRouter.key(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        if (thorPlayerMode && dev.lelonio.square.thor.input.ThorInputRouter.motion(event)) return true
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (thorPlayerMode && event.isFromSource(android.view.InputDevice.SOURCE_TOUCHSCREEN)) {
            dev.lelonio.square.thor.input.ThorInteraction.touch()
        }
        return super.dispatchTouchEvent(event)
    }

    /**
     * Shrinks into a floating window when leaving the app with a video playing.
     *
     * Only then: picture-in-picture on a music player with nothing to look at
     * would be a black rectangle covering whatever the user actually left to
     * do. The aspect ratio is the video's own, so the window is the picture
     * rather than the picture letterboxed inside a window.
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Either kind of video: YouTube's, and the music video Spotify has for
        // a track. Leaving the app while watching one means the same thing in
        // both cases.
        val watching = dev.lelonio.square.backend.youtube.YouTubeVideoMode.enabled.value ||
            dev.lelonio.square.backend.spotify.SpotifyVideoMode.enabled.value
        if (!watching) return
        runCatching { enterPictureInPictureMode(pipParams()) }
    }

    /**
     * The floating window, and the one button in it.
     *
     * The button is the thing YouTube puts there: keep the sound, drop the
     * picture. Pausing to close a video is the wrong end of what the listener
     * asked for — they left the app, so the music is what they are keeping.
     */
    private fun pipParams(): android.app.PictureInPictureParams {
        val size = controller?.videoSize
        val width = size?.width?.takeIf { it > 0 } ?: 16
        val height = size?.height?.takeIf { it > 0 } ?: 9

        // Play and pause first, because that is the one control anybody
        // expects a floating video to have.
        val playing = controller?.isPlaying == true
        val transport = android.app.RemoteAction(
            android.graphics.drawable.Icon.createWithResource(
                this,
                if (playing) {
                    dev.lelonio.square.R.drawable.ic_pip_pause
                } else {
                    dev.lelonio.square.R.drawable.ic_pip_play
                },
            ),
            getString(if (playing) dev.lelonio.square.R.string.pause else dev.lelonio.square.R.string.play),
            getString(if (playing) dev.lelonio.square.R.string.pause else dev.lelonio.square.R.string.play),
            android.app.PendingIntent.getBroadcast(
                this,
                1,
                android.content.Intent(ACTION_TOGGLE).setPackage(packageName),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                    android.app.PendingIntent.FLAG_IMMUTABLE,
            ),
        )

        val listen = android.app.RemoteAction(
            android.graphics.drawable.Icon.createWithResource(this, dev.lelonio.square.R.drawable.ic_headphones),
            getString(dev.lelonio.square.R.string.pip_listen),
            getString(dev.lelonio.square.R.string.pip_listen),
            android.app.PendingIntent.getBroadcast(
                this,
                0,
                android.content.Intent(ACTION_LISTEN).setPackage(packageName),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                    android.app.PendingIntent.FLAG_IMMUTABLE,
            ),
        )

        return android.app.PictureInPictureParams.Builder()
            .setAspectRatio(android.util.Rational(width, height))
            .setActions(listOf(transport, listen))
            .build()
    }

    /**
     * Told by the button above: the picture goes, the song stays.
     *
     * Registered while the activity is alive and not exported — nothing outside
     * this app has any business asking for it.
     */
    private val listenRequest = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            if (intent?.action == ACTION_TOGGLE) {
                controller?.let { if (it.isPlaying) it.pause() else it.play() }
                return
            }
            if (intent?.action != ACTION_LISTEN) return
            val at = controller?.currentPosition ?: 0L
            if (dev.lelonio.square.backend.spotify.SpotifyVideoMode.enabled.value) {
                dev.lelonio.square.backend.spotify.SpotifyVideoMode.listen(at)
            } else {
                controller?.let(dev.lelonio.square.backend.youtube.YouTubeVideoMode::toggle)
            }
            // Said before finishing, and this matters: the flag is the app's,
            // not the window's, and finishing from inside a floating window
            // does not always report the window closing. Left set, the next
            // time the app was opened it drew the floating window's layout —
            // a black rectangle with a video surface and nothing else.
            dev.lelonio.square.backend.youtube.YouTubeVideoMode.setPictureInPicture(false)

            // Closing the window rather than going back to a full screen the
            // listener has already left. The music is in the service, and it
            // carries on.
            finish()
        }
    }

    /** Whether this activity is the floating window right now. */
    private var inPictureInPicture = false

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPictureInPicture = isInPictureInPictureMode
        dev.lelonio.square.backend.youtube.YouTubeVideoMode.setPictureInPicture(
            isInPictureInPictureMode,
        )
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.opensPlayer()) {
            openPlayer++
        }
        takeLink(intent)
        window.decorView.post {
            val expected = intent.getIntExtra(ThorActivity.EXTRA_DISPLAY_ID, -1)
            if (expected >= 0 && windowManager.defaultDisplay.displayId != expected) {
                fallbackToSingleScreen()
                android.widget.Toast.makeText(this, getString(dev.lelonio.square.R.string.dual_screen_unavailable), android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * The whole of link handling on this side: recognise it, and pass it on.
     *
     * A `singleTask` activity gets the second link through `onNewIntent` rather
     * than a new instance, so both ways in lead here.
     */
    private fun takeLink(intent: android.content.Intent) {
        // A playlist tapped on the home-screen widget, with what is needed to
        // show it before it has loaded.
        if (intent.action == dev.lelonio.square.widget.SquareWidget.ACTION_OPEN_PLAYLIST) {
            val uri = intent.getStringExtra(dev.lelonio.square.widget.SquareWidget.EXTRA_URI) ?: return
            link = LinkRequest(
                uri = uri,
                n = (link?.n ?: 0) + 1,
                name = intent.getStringExtra(dev.lelonio.square.widget.SquareWidget.EXTRA_NAME).orEmpty(),
                artworkUrl = intent.getStringExtra(dev.lelonio.square.widget.SquareWidget.EXTRA_ARTWORK),
                fromWidget = true,
            )
            return
        }
        if (intent.action != android.content.Intent.ACTION_VIEW) return
        val uri = dev.lelonio.square.data.SpotifyLink.parse(intent.data) ?: return
        link = LinkRequest(uri, (link?.n ?: 0) + 1)
    }

    private fun android.content.Intent.opensPlayer(): Boolean =
        action == dev.lelonio.square.playback.ACTION_OPEN_PLAYER ||
            getBooleanExtra(dev.lelonio.square.playback.EXTRA_OPEN_PLAYER, false)

    override fun onStart() {
        lastDisplayPair = null
        displayCoordinator.refresh()
        reconcileDisplays()
        if (!appPreferences().thorMode.value && thorPlayerMode) {
            thorPlayerMode = false
            lowerOnly = false
            dev.lelonio.square.thor.display.ThorPresentation.reset()
            val manager = dev.lelonio.square.thor.display.ThorDisplayManager(this)
            try { manager.closePair(this) } finally { manager.close() }
        }
        if (thorPlayerMode && lowerOnly) {
            val manager = dev.lelonio.square.thor.display.ThorDisplayManager(this)
            try {
                if (manager.launchPanel(this)) window.decorView.post { if (!moveTaskToBack(true)) dev.lelonio.square.thor.display.ThorPresentation.reset() }
                else dev.lelonio.square.thor.display.ThorPresentation.reset()
            } finally { manager.close() }
        }
        touchRefreshRate.hold()
        dev.lelonio.square.data.RemoteConnect.onAppOpened()
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            listenRequest,
            android.content.IntentFilter(ACTION_LISTEN).apply { addAction(ACTION_TOGGLE) },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val generation = ++controllerGeneration
        val future = MediaController.Builder(this, token).buildAsync()
        future.addListener(
            {
                // The activity may already be stopping by the time this lands.
                val connected = runCatching { future.get() }.getOrNull()
                if (generation != controllerGeneration || isDestroyed || isFinishing) {
                    connected?.release()
                    return@addListener
                }
                controller = connected
                // The floating window's own button has to say what it does now,
                // and the system only redraws it when the parameters are set
                // again.
                controller?.addListener(object : androidx.media3.common.Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (!inPictureInPicture) return
                        runCatching { setPictureInPictureParams(pipParams()) }
                    }
                })
            },
            MoreExecutors.directExecutor(),
        )
    }

    override fun onStop() {
        controllerGeneration++
        touchRefreshRate.reset()
        runCatching { unregisterReceiver(listenRequest) }
        controller?.release()
        controller = null
        super.onStop()
    }

    /** Sends the visible list to the session, starting at the tapped track. */
    private val playbackCommands by lazy { dev.lelonio.square.playback.PlaybackCommands(this) { controller } }

    private fun play(tracks: List<CatalogTrack>, index: Int, contextUri: String? = null,
        asContext: Boolean = false, contextLabel: String = "", positionMs: Long = 0L) =
        playbackCommands.play(tracks, index, contextUri, asContext, contextLabel, positionMs)

    private fun enqueue(track: CatalogTrack) = playbackCommands.enqueue(track)
    private fun enqueueAll(tracks: List<CatalogTrack>) = playbackCommands.enqueueAll(tracks)

}

/** A `spotify:` URI the app was opened with, and which opening it was. */
data class LinkRequest(
    val uri: String,
    val n: Int,
    val name: String = "",
    val artworkUrl: String? = null,
    /** A playlist of the current source, from the widget, rather than a Spotify link. */
    val fromWidget: Boolean = false,
)

/** Key for the context URI carried in a media item's metadata extras. */
const val EXTRA_CONTEXT_URI = "dev.lelonio.square.CONTEXT_URI"

/** Whether that queue is the context in its own order; see SquareApp's `onPlay`. */
const val EXTRA_CONTEXT_ORDERED = "dev.lelonio.square.CONTEXT_ORDERED"

/**
 * Set by "add to queue": play this right after the current track rather than at
 * the end of the queue.
 */
const val EXTRA_PLAY_NEXT = "dev.lelonio.square.PLAY_NEXT"

/** What to show the listener: "Playlist · Estate 2025", "Ricerca". */
const val EXTRA_CONTEXT_LABEL = "dev.lelonio.square.CONTEXT_LABEL"

/** The first artist's own uri, so the player's second line can be opened. */
const val EXTRA_ARTIST_URI = "dev.lelonio.square.ARTIST_URI"

/** The record the playing track is from; see [EXTRA_ARTIST_URI]. */
const val EXTRA_ALBUM_URI = "dev.lelonio.square.ALBUM_URI"

/** Whether the track carries Spotify's explicit-content rating. */
const val EXTRA_EXPLICIT = "dev.lelonio.square.EXPLICIT"

/** Every credited artist, in order, as two lists that line up. */
const val EXTRA_ARTIST_NAMES = "dev.lelonio.square.ARTIST_NAMES"
const val EXTRA_ARTIST_URIS = "dev.lelonio.square.ARTIST_URIS"
