package io.github.mooncam.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import androidx.annotation.RequiresApi
import java.io.File

/**
 * One optional rear-wide still. Normal CameraX preview is released before this session and resumed
 * by the caller afterward. No full-resolution bitmap is ever allocated.
 */
@RequiresApi(31)
internal class MaxPixelShot(
    context: Context,
    private val capability: UltraCaptureSupport,
    private val targetRotation: Int,
    private val file: File,
    private val onExposureStarted: () -> Unit,
    private val onDone: (Boolean) -> Unit
) {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("moon-max-pixel").apply { start() }
    private val handler = Handler(thread.looper)
    private var cam: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewReader: ImageReader? = null
    private var reader: ImageReader? = null
    private var done = false
    private var submitted = false
    private var openingAttempts = 0
    private var meterStart = 0L

    fun start() {
        handler.postDelayed({ finish(false) }, 16_000L)
        handler.post { open() }
    }

    fun cancel() { handler.post { finish(false) } }

    @SuppressLint("MissingPermission") // The caller must already hold the camera runtime permission.
    private fun open() {
        if (done) return
        openingAttempts++
        try {
            manager.openCamera(capability.cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (done) camera.close() else {
                        cam = camera
                        configure(camera)
                    }
                }
                override fun onDisconnected(camera: CameraDevice) { camera.close(); finish(false) }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    if (!done && !submitted && openingAttempts < 2 &&
                        (error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE)) {
                        handler.postDelayed({ open() }, 400L)
                    } else finish(false)
                }
            }, handler)
        } catch (_: Exception) { finish(false) }
    }

    private fun configure(camera: CameraDevice) {
        try {
            val p = requireNotNull(capability.preview)
            val feed = ImageReader.newInstance(p.width, p.height, ImageFormat.PRIVATE, 2).also {
                previewReader = it
                it.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, handler)
            }
            val small = feed.surface
            val jpeg = ImageReader.newInstance(capability.jpeg.width, capability.jpeg.height, ImageFormat.JPEG, 1)
                .also { reader = it }
            jpeg.setOnImageAvailableListener({ r ->
                if (!submitted || done) return@setOnImageAvailableListener
                try {
                    val image = r.acquireNextImage() ?: return@setOnImageAvailableListener
                    image.use { i ->
                        file.outputStream().channel.use { out ->
                            val bytes = i.planes[0].buffer
                            while (bytes.hasRemaining()) out.write(bytes)
                        }
                    }
                    finish(file.length() > 0L)
                } catch (_: Exception) { finish(false) }
            }, handler)
            val full = OutputConfiguration(jpeg.surface).apply {
                addSensorPixelModeUsed(CaptureRequest.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
            }
            camera.createCaptureSession(SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(small), full),
                { runnable -> handler.post(runnable) },
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(active: CameraCaptureSession) {
                        if (done) active.close() else {
                            session = active
                            meter(camera, active, small)
                        }
                    }
                    override fun onConfigureFailed(active: CameraCaptureSession) { finish(false) }
                }
            ))
        } catch (_: Exception) { finish(false) }
    }

    private fun meter(camera: CameraDevice, active: CameraCaptureSession, small: Surface) {
        try {
            val previewRequest = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(small)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
            meterStart = SystemClock.elapsedRealtime()
            val callback = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    val ae = result.get(CaptureResult.CONTROL_AE_STATE)
                    val af = result.get(CaptureResult.CONTROL_AF_STATE)
                    val aeReady = ae == null || ae == CaptureResult.CONTROL_AE_STATE_CONVERGED
                    val afReady = af == null || af == CaptureResult.CONTROL_AF_STATE_INACTIVE ||
                        af == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED || af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED
                    if (aeReady && afReady && SystemClock.elapsedRealtime() - meterStart >= 220) requestStill()
                }
            }
            active.setRepeatingRequest(previewRequest.build(), callback, handler)
            handler.postDelayed({ requestStill() }, 1_150L)
        } catch (_: Exception) { finish(false) }
    }

    private fun requestStill() {
        if (done || submitted) return
        val current = cam ?: return finish(false)
        val active = session ?: return finish(false)
        val target = reader?.surface ?: return finish(false)
        submitted = true
        try {
            active.stopRepeating()
            val request = current.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(target)
                set(CaptureRequest.SENSOR_PIXEL_MODE, CaptureRequest.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                set(CaptureRequest.JPEG_QUALITY, 100.toByte())
                set(CaptureRequest.JPEG_ORIENTATION, UltraResolution.jpegRotation(capability.sensorRotation, targetRotation))
            }
            active.capture(request.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(session: CameraCaptureSession, request: CaptureRequest, timestamp: Long, frameNumber: Long) {
                    if (!done) onExposureStarted()
                }
                override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                    finish(false)
                }
            }, handler)
        } catch (_: Exception) { finish(false) }
    }

    private fun finish(success: Boolean) {
        if (done) return
        done = true
        runCatching { session?.close() }
        runCatching { cam?.close() }
        runCatching { reader?.close() }
        runCatching { previewReader?.close() }
        if (!success) file.delete()
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
        onDone(success)
    }
}
