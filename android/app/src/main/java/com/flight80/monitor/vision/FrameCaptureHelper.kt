package com.flight80.monitor.vision

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.suspendCancellableCoroutine
import java.lang.ref.WeakReference
import kotlin.coroutines.resume

/**
 * Captures frames asynchronously from Media3 PlayerView's SurfaceView via PixelCopy
 * on a dedicated HandlerThread so video decoding and UI composition never block.
 */
class FrameCaptureHelper {

    private var playerViewRef: WeakReference<PlayerView>? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null

    fun attachPlayerView(playerView: PlayerView?) {
        playerViewRef = playerView?.let { WeakReference(it) }
    }

    fun detachPlayerView(playerView: PlayerView) {
        if (playerViewRef?.get() === playerView) {
            playerViewRef = null
        }
    }

    suspend fun captureFrame(maxWidth: Int = 960): Bitmap? {
        val playerView = playerViewRef?.get() ?: return null
        val surfaceView = playerView.videoSurfaceView as? SurfaceView ?: return null
        val surface = surfaceView.holder?.surface ?: return null
        if (!surface.isValid || surfaceView.width <= 0 || surfaceView.height <= 0) {
            return null
        }

        val scale = if (surfaceView.width > maxWidth) {
            maxWidth.toFloat() / surfaceView.width.toFloat()
        } else {
            1f
        }
        val targetW = (surfaceView.width * scale).toInt().coerceAtLeast(16)
        val targetH = (surfaceView.height * scale).toInt().coerceAtLeast(16)

        val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val copyHandler = ensureHandler()

        return suspendCancellableCoroutine { continuation ->
            try {
                PixelCopy.request(
                    surfaceView,
                    bitmap,
                    { result ->
                        if (result == PixelCopy.SUCCESS && continuation.isActive) {
                            continuation.resume(bitmap)
                        } else {
                            bitmap.recycle()
                            if (continuation.isActive) {
                                continuation.resume(null)
                            }
                        }
                    },
                    copyHandler,
                )
            } catch (_: IllegalArgumentException) {
                bitmap.recycle()
                if (continuation.isActive) {
                    continuation.resume(null)
                }
            }
        }
    }

    @Synchronized
    private fun ensureHandler(): Handler {
        val existingThread = handlerThread
        val existingHandler = handler
        if (existingThread != null && existingThread.isAlive && existingHandler != null) {
            return existingHandler
        }
        val thread = HandlerThread("Flight80PixelCopy").apply { start() }
        val newHandler = Handler(thread.looper)
        handlerThread = thread
        handler = newHandler
        return newHandler
    }

    @Synchronized
    fun release() {
        playerViewRef = null
        handler = null
        handlerThread?.quitSafely()
        handlerThread = null
    }
}
