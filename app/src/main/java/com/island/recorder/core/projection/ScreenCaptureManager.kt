package com.island.recorder.core.projection

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.view.Surface
import android.view.WindowManager
import timber.log.Timber
import kotlin.math.roundToInt

/**
 * Manages MediaProjection for screen capture
 */
class ScreenCaptureManager(private val context: Context) {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var onProjectionStopped: (() -> Unit)? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            // Handle cleanup if projection stops unexpectedly
            virtualDisplay?.release()
            virtualDisplay = null
            mediaProjection = null
            onProjectionStopped?.invoke()
        }
    }

    fun setOnProjectionStoppedListener(listener: (() -> Unit)?) {
        onProjectionStopped = listener
    }

    /**
     * Create intent for MediaProjection permission request
     */
    fun createScreenCaptureIntent(): Intent {
        val projectionManager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as MediaProjectionManager
        return projectionManager.createScreenCaptureIntent()
    }

    /**
     * Initialize MediaProjection from permission result
     */
    fun initializeProjection(resultCode: Int, data: Intent): Boolean {
        if (resultCode != Activity.RESULT_OK) {
            return false
        }

        val projectionManager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
                as MediaProjectionManager

        mediaProjection = projectionManager.getMediaProjection(resultCode, data)
        mediaProjection?.registerCallback(projectionCallback, null)

        return mediaProjection != null
    }

    /**
     * Create virtual display for recording
     */
    fun createVirtualDisplay(
        surface: Surface,
        width: Int,
        height: Int,
        densityDpi: Int
    ): VirtualDisplay? {
        val projection = mediaProjection ?: return null

        virtualDisplay = projection.createVirtualDisplay(
            "FluxRecorder",
            width,
            height,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            surface,
            null,
            null
        )

        return virtualDisplay
    }

    private val windowManager: WindowManager
        get() = context.getSystemService(WindowManager::class.java)

    /**
     * Get screen dimensions
     */
    fun getScreenDimensions(): Pair<Int, Int> {
        val bounds = windowManager.currentWindowMetrics.bounds
        return bounds.width() to bounds.height()
    }

    /**
     * Get screen density
     */
    fun getScreenDensity(): Int {
        return context.resources.configuration.densityDpi
    }

    /**
     * Get the highest refresh rate supported by the default display.
     */
    fun getMaxRefreshRate(): Int {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val display = displayManager.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            ?: return DEFAULT_REFRESH_RATE
        return display.supportedModes
            .maxOfOrNull { it.refreshRate.roundToInt() }
            ?.coerceAtLeast(DEFAULT_REFRESH_RATE)
            ?: DEFAULT_REFRESH_RATE
    }

    fun logDisplayDiagnostics(targetFrameRate: Int, requestedWidth: Int, requestedHeight: Int) {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val display = displayManager.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        if (display == null) {
            Timber.tag(DIAGNOSTIC_DISPLAY_TAG).w("Default display unavailable")
            return
        }

        val mode = display.mode
        val supportedModes = display.supportedModes.joinToString(separator = "; ") {
            "id=${it.modeId} ${it.physicalWidth}x${it.physicalHeight}@${it.refreshRate}Hz"
        }

        Timber.tag(DIAGNOSTIC_DISPLAY_TAG).d(
            "requested=${requestedWidth}x${requestedHeight} target=${targetFrameRate}fps " +
                "activeMode=id=${mode.modeId} ${mode.physicalWidth}x${mode.physicalHeight}@${mode.refreshRate}Hz " +
                "refreshRate=${display.refreshRate}Hz supported=[$supportedModes]"
        )
    }

    /**
     * Pause screen capture by disconnecting the surface
     */
    fun pause() {
        virtualDisplay?.surface = null
    }

    /**
     * Resume screen capture by reconnecting the surface
     */
    fun resume(surface: Surface) {
        virtualDisplay?.surface = surface
    }

    /**
     * Stop screen capture and release resources
     */
    fun stop() {
        virtualDisplay?.release()
        virtualDisplay = null

        mediaProjection?.unregisterCallback(projectionCallback)
        mediaProjection?.stop()
        mediaProjection = null
    }

    /**
     * Get the underlying MediaProjection instance
     */
    fun getMediaProjection(): MediaProjection? {
        return mediaProjection
    }

    /**
     * Check if projection is active
     */
    fun isActive(): Boolean {
        return mediaProjection != null
    }

    private companion object {
        const val DEFAULT_REFRESH_RATE = 60
        const val DIAGNOSTIC_DISPLAY_TAG = "IR-Display"
    }
}
