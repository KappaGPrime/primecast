package com.kappagprime.primebroadcaster

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Surface

// Schermo del telefono con MediaProjection. Segue il gioco quando passa da verticale a orizzontale.
class ScreenCapture(
    private val context: Context,
    private val projection: MediaProjection,
    private val onOrientation: (landscape: Boolean) -> Unit,
    private val onStopped: () -> Unit,
) {
    companion object {
        private const val TAG = "PB-Screen"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var display: VirtualDisplay? = null
    private var lastLandscape: Boolean? = null
    private var contentDriven = false

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "condivisione dello schermo terminata")
            onStopped()
        }

        // Android 14+: misura del contenuto catturato (anche quando si sceglie una sola app).
        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width <= 0 || height <= 0) return
            contentDriven = true
            report(width > height)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY || contentDriven) return
            report(isLandscapeNow())
        }
    }

    fun isLandscapeNow(): Boolean {
        val d = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val r = d?.rotation ?: Surface.ROTATION_0
        val natural = naturalSize()
        val naturalLandscape = natural.first > natural.second
        val rotated = r == Surface.ROTATION_90 || r == Surface.ROTATION_270
        return naturalLandscape != rotated
    }

    // Misura dello schermo nella posizione naturale (verticale per i telefoni).
    fun naturalSize(): Pair<Int, Int> {
        val dm = context.getSystemService(DisplayManager::class.java)
        val d = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val mode = d.mode
        val w = mode.physicalWidth
        val h = mode.physicalHeight
        return Pair(w, h)
    }

    private fun report(landscape: Boolean) {
        if (lastLandscape == landscape) return
        lastLandscape = landscape
        onOrientation(landscape)
    }

    fun start(surface: Surface, width: Int, height: Int, landscape: Boolean) {
        lastLandscape = landscape
        projection.registerCallback(callback, handler)
        val dpi = context.resources.displayMetrics.densityDpi
        display = projection.createVirtualDisplay(
            "PrimeBroadcaster", width, height, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, handler
        )
        context.getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, handler)
        Log.i(TAG, "cattura ${width}x$height (Android ${Build.VERSION.SDK_INT})")
    }

    // Nuovo codificatore dopo una rotazione. Prima la superficie e poi la misura: Android ricalcola
    // l'inquadratura al cambio di misura leggendo la superficie attuale; al contrario restava
    // l'inquadratura vecchia e l'immagine usciva tagliata in un angolo.
    fun switchSurface(surface: Surface, width: Int, height: Int) {
        val d = display ?: return
        d.surface = surface
        d.resize(width, height, context.resources.displayMetrics.densityDpi)
    }

    fun detachSurface() {
        display?.surface = null
    }

    fun stop() {
        try {
            context.getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        } catch (_: Exception) {
        }
        display?.release()
        display = null
        try {
            projection.unregisterCallback(callback)
        } catch (_: Exception) {
        }
        projection.stop()
    }
}
