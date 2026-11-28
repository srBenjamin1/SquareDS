package dev.lelonio.square.debug

import android.app.Activity
import android.app.Instrumentation
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.Surface
import dev.lelonio.square.thor.display.*
import java.util.concurrent.FutureTask

/** Exercises real DisplayManager events with a temporary display; no user preferences or activities. */
class DisplayTopologyProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    private fun <T> main(action: () -> T): T {
        val result = FutureTask(action); runOnMainSync(result); return result.get()
    }
    private fun await(description: String, condition: () -> Boolean) {
        val until = android.os.SystemClock.elapsedRealtime() + 10000
        while (android.os.SystemClock.elapsedRealtime() < until) {
            if (main(condition)) return
            Thread.sleep(40)
        }
        error(description)
    }
    override fun onStart() {
        val result = Bundle()
        var manager: ThorDisplayManager? = null
        var texture: SurfaceTexture? = null
        var surface: Surface? = null
        var virtual: android.hardware.display.VirtualDisplay? = null
        try {
            manager = main { ThorDisplayManager(targetContext) }
            val coordinator = checkNotNull(manager)
            val original = main { coordinator.displays.value.available }
            texture = main { SurfaceTexture(false).apply { setDefaultBufferSize(480, 800) } }
            surface = main { Surface(checkNotNull(texture)) }
            virtual = main { targetContext.getSystemService(DisplayManager::class.java)
                .createVirtualDisplay("SquareDS topology probe", 480, 800, 240, surface, 0) }
            val id = checkNotNull(virtual).display.displayId
            await("DisplayListener missed addition") { coordinator.displays.value.available.any { it.id == id } }
            main {
                val added = coordinator.displays.value.available.first { it.id == id }
                val pair = DisplayRoles.resolve(original + added, browserSelection = DisplaySelection(id, added.signature))
                check(pair.secondaryId == id)
                check(pair.primaryId != id)
            }
            main { virtual?.release() }; virtual = null
            await("DisplayListener missed removal") { coordinator.displays.value.available.none { it.id == id } }
            main {
                check(coordinator.displays.value.available.map { it.id }.toSet() == original.map { it.id }.toSet())
            }
            result.putString("stream", "PASS real DisplayManager addition/removal, manual role policy, temporary portrait display at 240 dpi; physical IDs=${original.map { it.id }}")
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            result.putString("stream", "FAIL ${android.util.Log.getStackTraceString(failure)}")
            finish(Activity.RESULT_CANCELED, result)
        } finally {
            main { virtual?.release(); surface?.release(); texture?.release(); manager?.close() }
        }
    }
}
