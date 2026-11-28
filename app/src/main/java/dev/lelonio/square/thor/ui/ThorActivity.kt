package dev.lelonio.square.thor.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import dev.lelonio.square.playback.PlaybackService
import dev.lelonio.square.ui.SquareApp
import dev.lelonio.square.thor.input.ThorInputDispatcher
import dev.lelonio.square.thor.input.ThorInputSession
import dev.lelonio.square.thor.input.ThorInteraction

@UnstableApi
class ThorActivity : ComponentActivity() {
    private var controller by mutableStateOf<MediaController?>(null)
    private lateinit var displayCoordinator: dev.lelonio.square.thor.display.ThorDisplayManager
    private var toolsOpen by mutableStateOf(false)
    private val inputSession = ThorInputSession()
    private lateinit var input: ThorInputDispatcher
    private val closeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_CLOSE) finish()
            else if (intent.action == dev.lelonio.square.ui.ACTION_THOR_MODE_CHANGED && !intent.getBooleanExtra("enabled", false)) {
                dev.lelonio.square.thor.display.ThorPresentation.reset()
                val manager = dev.lelonio.square.thor.display.ThorDisplayManager(this@ThorActivity)
                try { manager.restorePlayer(this@ThorActivity) } finally { manager.close() }
                finish()
            }
        }
    }

    override fun attachBaseContext(base: Context) {
        val language = (base.applicationContext as dev.lelonio.square.SquareApplication).language
        super.attachBaseContext(language.wrap(base))
    }

    private fun validateLaunchDisplay() {
        val expected = intent.getIntExtra(EXTRA_DISPLAY_ID, -1)
        if (expected >= 0 && windowManager.defaultDisplay.displayId != expected) {
            sendBroadcast(Intent(dev.lelonio.square.ui.ACTION_THOR_MODE_CHANGED).setPackage(packageName)
                .putExtra("launch_failed", true))
            finish()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        window.decorView.post { validateLaunchDisplay() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(
            this,
            closeReceiver,
            IntentFilter(ACTION_CLOSE).apply { addAction(dev.lelonio.square.ui.ACTION_THOR_MODE_CHANGED) },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        input = ThorInputDispatcher(
            session = inputSession,
            displayId = { windowManager.defaultDisplay.displayId },
            dispatch = { super.dispatchKeyEvent(it) },
            back = { onBackPressedDispatcher.onBackPressed() },
        )
        dev.lelonio.square.thor.input.ThorInputRouter.attach(input)
        inputSession.dispatcher = input
        setContent {
            dev.lelonio.square.ui.theme.ChosenTheme {
                dev.lelonio.square.ui.theme.SquareTheme(darkTheme = true) {
                    val mode by dev.lelonio.square.thor.display.ThorPresentation.mode.collectAsStateWithLifecycle()
                    val lowerOnly = mode == dev.lelonio.square.thor.display.ThorPresentation.Mode.LOWER_ONLY
                    SquareApp(
                        player = controller,
                        thorInput = inputSession,
                        showExpandedPlayer = lowerOnly,
                        lowerDisplayOnly = lowerOnly,
                        onSwitchDisplay = {
                            val manager = dev.lelonio.square.thor.display.ThorDisplayManager(this)
                            try {
                                dev.lelonio.square.thor.display.ThorPresentation.reset()
                                if (!manager.restorePlayer(this)) {
                                    dev.lelonio.square.thor.display.ThorPresentation.select(
                                        dev.lelonio.square.thor.display.ThorPresentation.Mode.LOWER_ONLY)
                                }
                            } finally { manager.close() }
                        },
                        toolsOpen = toolsOpen,
                        onToolsOpenChange = { toolsOpen = it },
                        onPlay = playbackCommands::play,
                        onEnqueue = playbackCommands::enqueue,
                        onEnqueueAll = playbackCommands::enqueueAll,
                    )
                }
            }
        }

        connect()
        window.decorView.post { validateLaunchDisplay() }
        displayCoordinator = dev.lelonio.square.thor.display.ThorDisplayManager(this)
        lifecycleScope.launch {
            displayCoordinator.displays.collect { pair ->
                if (intent.hasExtra(EXTRA_DISPLAY_ID) && !pair.isSleeping && pair.secondaryId == null && !isFinishing) {
                    dev.lelonio.square.thor.display.ThorPresentation.reset()
                    displayCoordinator.restorePlayer(this@ThorActivity)
                    finish()
                }
            }
        }
    }

    private fun connect() {
        val token = SessionToken(this, android.content.ComponentName(this, PlaybackService::class.java))
        MediaController.Builder(this, token).buildAsync().apply {
            addListener(
                {
                    val connected = get()
                    if (isDestroyed || isFinishing) connected.release() else controller = connected
                },
                MoreExecutors.directExecutor(),
            )
        }
    }

    private val playbackCommands by lazy { dev.lelonio.square.playback.PlaybackCommands(this) { controller } }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        input.key(event) || super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        input.motion(event) || super.dispatchGenericMotionEvent(event)

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(android.view.InputDevice.SOURCE_TOUCHSCREEN)) {
            ThorInteraction.touch()
            input.stop()
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onStop() {
        input.stop()
        super.onStop()
    }

    override fun onDestroy() {
        if (::displayCoordinator.isInitialized) displayCoordinator.close()
        inputSession.modalWindows.close()
        inputSession.dispatcher = null
        dev.lelonio.square.thor.input.ThorInputRouter.detach(input)
        input.stop()
        inputSession.commands.close()
        unregisterReceiver(closeReceiver)
        controller?.release()
        controller = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ROLE = "dev.lelonio.square.THOR_ROLE"
        const val EXTRA_DISPLAY_ID = "dev.lelonio.square.THOR_DISPLAY_ID"
        const val ROLE_PLAYER = "player"
        const val ROLE_PANEL = "panel"
        const val ACTION_CLOSE = "dev.lelonio.square.THOR_CLOSE"
    }
}
