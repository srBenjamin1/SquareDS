package dev.lelonio.square.thor.display

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.util.Log
import android.view.Display
import dev.lelonio.square.thor.ui.ThorActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ThorDisplayInfo(
    val id: Int,
    val name: String,
    val state: Int,
    val flags: Int,
    val width: Int,
    val height: Int,
    val densityDpi: Int,
) {
    val isPresentation: Boolean get() = flags and Display.FLAG_PRESENTATION != 0
    val isOn: Boolean get() = state == Display.STATE_ON
    // Rotation changes neither identity nor roles. Ambiguous equal panels remain user-selectable.
    val signature: String get() = "$name|${minOf(width, height)}x${maxOf(width, height)}|${flags and Display.FLAG_PRESENTATION}"
}

data class ThorDisplays(
    val primaryId: Int,
    val secondaryId: Int?,
    val available: List<ThorDisplayInfo>,
) {
    val isSleeping: Boolean get() = available.isNotEmpty() && available.none { it.isOn }
    fun forRole(role: DisplayRole): Int? = when (role) {
        DisplayRole.PLAYER -> primaryId
        DisplayRole.BROWSER -> secondaryId
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class ThorDisplayManager(context: Context) {
    private val appContext = context.applicationContext
    private val displayManager = appContext.getSystemService(DisplayManager::class.java)
    private val preferences = appContext.getSharedPreferences("square_preferences", Context.MODE_PRIVATE)
    private val _displays = MutableStateFlow(readDisplays())
    val displays: StateFlow<ThorDisplays> = _displays.asStateFlow()

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = refresh()
        override fun onDisplayRemoved(displayId: Int) = refresh()
        override fun onDisplayChanged(displayId: Int) = refresh()
    }
    private val preferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key?.startsWith("thor_") == true) refresh()
    }

    init {
        displayManager.registerDisplayListener(listener, android.os.Handler(android.os.Looper.getMainLooper()))
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
    }

    fun refresh() {
        _displays.value = readDisplays()
    }

    fun close() {
        displayManager.unregisterDisplayListener(listener)
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
    }

    fun setManualSelection(playerDisplayId: Int?, panelDisplayId: Int?) {
        val available = readDisplays().available
        if (playerDisplayId != null && available.none { it.id == playerDisplayId && it.isOn }) return
        if (panelDisplayId != null && available.none { it.id == panelDisplayId && it.isOn }) return
        val browserId = panelDisplayId?.takeUnless { it == playerDisplayId }
        preferences.edit()
            .apply {
                if (playerDisplayId == null) remove("thor_player_display")
                else putString("thor_player_display", playerDisplayId.toString())
                if (browserId == null) remove("thor_panel_display")
                else putString("thor_panel_display", browserId.toString())
                putString("thor_player_signature", available.firstOrNull { it.id == playerDisplayId }?.signature)
                putString("thor_panel_signature", available.firstOrNull { it.id == browserId }?.signature)
            }
            .apply()
        refresh()
    }

    /** Launches our browser activity on its resolved role; no system-level app moving. */
    fun launchPanel(activity: Activity): Boolean {
        val pair = readDisplays()
        val panelDisplayId = pair.forRole(DisplayRole.BROWSER) ?: return false
        val panel = pair.available.firstOrNull { it.id == panelDisplayId }
        if (panel == null || !panel.isOn) {
            Log.w(TAG, "Panel launch deferred: display $panelDisplayId is ${panel?.stateName()}")
            return false
        }
        return launch(activity,
                Intent(activity, ThorActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(ThorActivity.EXTRA_ROLE, ThorActivity.ROLE_PANEL)
                    .putExtra(ThorActivity.EXTRA_DISPLAY_ID, panelDisplayId), panelDisplayId)
    }

    /** Bring the existing PLAYER task to its assigned display without recreating the session. */
    fun restorePlayer(activity: Activity): Boolean {
        val playerId = readDisplays().forRole(DisplayRole.PLAYER) ?: return false
        val intent = Intent(activity, dev.lelonio.square.ui.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(ThorActivity.EXTRA_DISPLAY_ID, playerId)
        return launch(activity, intent, playerId)
    }

    val supportsSecondaryActivities: Boolean get() = appContext.packageManager.hasSystemFeature(
        android.content.pm.PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS)

    private fun launch(activity: Activity, intent: Intent, displayId: Int): Boolean {
        if (displayId != Display.DEFAULT_DISPLAY && !supportsSecondaryActivities) return false
        val display = displayManager.getDisplay(displayId) ?: return false
        if (!display.isValid || display.state != Display.STATE_ON) return false
        return try {
            if (android.os.Build.VERSION.SDK_INT >= 29 &&
                !appContext.getSystemService(android.app.ActivityManager::class.java).isActivityStartAllowedOnDisplay(activity, displayId, intent)) return false
            activity.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle())
            true
        } catch (failure: RuntimeException) {
            Log.w(TAG, "Display launch rejected: id=$displayId; keeping single-screen UI available", failure)
            false
        }
    }

    fun closePair(context: Context) {
        context.sendBroadcast(
            Intent(ThorActivity.ACTION_CLOSE).setPackage(context.packageName),
        )
    }

    private fun readDisplays(): ThorDisplays {
        val available = displayManager.displays.filter { it.isValid }.map { display ->
            val metrics = android.util.DisplayMetrics()
            display.getRealMetrics(metrics)
            ThorDisplayInfo(
                id = display.displayId,
                name = display.name,
                state = display.state,
                flags = display.flags,
                width = metrics.widthPixels,
                height = metrics.heightPixels,
                densityDpi = metrics.densityDpi,
            )
        }
        available.forEach { display ->
            Log.i(
                TAG,
                "display id=${display.id} name=${display.name} state=${display.stateName()} " +
                    "flags=0x${display.flags.toString(16)} presentation=${display.isPresentation} " +
                    "size=${display.width}x${display.height} density=${display.densityDpi}",
            )
        }

        return DisplayRoles.resolve(available,
            DisplaySelection(preferences.getString("thor_player_display", null)?.toIntOrNull(), preferences.getString("thor_player_signature", null)),
            DisplaySelection(preferences.getString("thor_panel_display", null)?.toIntOrNull(), preferences.getString("thor_panel_signature", null)))
    }

    private fun ThorDisplayInfo.stateName() = when (state) {
        Display.STATE_OFF -> "OFF"
        Display.STATE_ON -> "ON"
        Display.STATE_DOZE -> "DOZE"
        Display.STATE_DOZE_SUSPEND -> "DOZE_SUSPEND"
        else -> state.toString()
    }

    companion object {
        private const val TAG = "ThorDisplayManager"
    }
}
