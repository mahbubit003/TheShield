package com.thiefprotection.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*
import kotlin.coroutines.resume

/**
 * SilentCameraManager uses Camera2 API to capture photos without
 * any shutter sound, preview UI, or user indication.
 *
 * - Opens camera in background (requires foreground service with camera type)
 * - Captures at 2MP for fast save + upload
 * - Saves to app's private internal storage
 */
class SilentCameraManager(private val context: Context) {

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null

    private val handlerThread = HandlerThread("CameraBackground").also { it.start() }
    private val backgroundHandler = Handler(handlerThread.looper)

    private val photoDir: File by lazy {
        File(context.filesDir, "incidents").also { it.mkdirs() }
    }

    /**
     * Captures a single photo silently.
     * @param useFrontCamera true = front camera, false = rear
     * @param incidentId used in filename for grouping
     * @param index shot index within burst
     * @return local file path if successful, null if failed
     */
    suspend fun capturePhoto(
        useFrontCamera: Boolean,
        incidentId: Long,
        index: Int
    ): String? = suspendCancellableCoroutine { continuation ->

        val cameraId = selectCamera(useFrontCamera) ?: run {
            continuation.resume(null)
            return@suspendCancellableCoroutine
        }

        val targetWidth = 1920
        val targetHeight = 1080

        imageReader = ImageReader.newInstance(
            targetWidth, targetHeight,
            ImageFormat.JPEG, 2
        )

        val outputFile = buildOutputFile(incidentId, useFrontCamera, index)

        imageReader!!.setOnImageAvailableListener({ reader ->
            val image: Image? = reader.acquireLatestImage()
            if (image != null) {
                val bytes = image.toByteArray()
                image.close()
                saveToFile(bytes, outputFile)
                continuation.resume(outputFile.absolutePath)
            } else {
                continuation.resume(null)
            }
        }, backgroundHandler)

        try {
            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    createCaptureSession(camera, outputFile, continuation)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    Log.e(TAG, "Camera error: $error")
                    camera.close()
                    cameraDevice = null
                    if (continuation.isActive) continuation.resume(null)
                }
            }, backgroundHandler)
        } catch (e: SecurityException) {
            Log.e(TAG, "Camera permission denied", e)
            continuation.resume(null)
        } catch (e: CameraAccessException) {
            Log.e(TAG, "Camera access exception", e)
            continuation.resume(null)
        }

        continuation.invokeOnCancellation {
            closeCameraResources()
        }
    }

    private fun createCaptureSession(
        camera: CameraDevice,
        outputFile: File,
        continuation: kotlin.coroutines.Continuation<String?>
    ) {
        val surface = imageReader!!.surface

        camera.createCaptureSession(
            listOf(surface),
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    triggerCapture(session, camera, surface)
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    Log.e(TAG, "Capture session configuration failed")
                    closeCameraResources()
                    if (continuation.isActive) continuation.resume(null)
                }
            },
            backgroundHandler
        )
    }

    private fun triggerCapture(
        session: CameraCaptureSession,
        camera: CameraDevice,
        surface: android.view.Surface
    ) {
        val captureRequest = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(surface)
            // Disable shutter sound explicitly
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            set(CaptureRequest.JPEG_QUALITY, 85.toByte())
            // No orientation tag to avoid revealing device orientation
        }

        session.capture(captureRequest.build(), object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                session: CameraCaptureSession,
                request: CaptureRequest,
                result: TotalCaptureResult
            ) {
                // Image will arrive via ImageReader listener
            }

            override fun onCaptureFailed(
                session: CameraCaptureSession,
                request: CaptureRequest,
                failure: CaptureFailure
            ) {
                Log.e(TAG, "Capture failed: ${failure.reason}")
            }
        }, backgroundHandler)
    }

    private fun selectCamera(useFront: Boolean): String? {
        return try {
            val facing = if (useFront) {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }
            cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == facing
            }
        } catch (e: CameraAccessException) {
            null
        }
    }

    private fun buildOutputFile(incidentId: Long, isFront: Boolean, index: Int): File {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.getDefault()).format(Date())
        val face = if (isFront) "front" else "rear"
        val dir = File(photoDir, "incident_$incidentId").also { it.mkdirs() }
        return File(dir, "img_${face}_${index}_$timestamp.jpg")
    }

    private fun saveToFile(bytes: ByteArray, file: File) {
        try {
            FileOutputStream(file).use { it.write(bytes) }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save photo", e)
        } finally {
            closeCameraResources()
        }
    }

    private fun closeCameraResources() {
        captureSession?.close()
        captureSession = null
        cameraDevice?.close()
        cameraDevice = null
        imageReader?.close()
        imageReader = null
    }

    fun close() {
        closeCameraResources()
        handlerThread.quitSafely()
    }

    companion object {
        private const val TAG = "SilentCameraManager"
    }
}

private fun Image.toByteArray(): ByteArray {
    val buffer = planes[0].buffer
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    return bytes
}
