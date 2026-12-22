// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Size
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.io.IOException
import java.util.concurrent.Executor
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** What the camera sees while it looks for a code. */
sealed interface Look {
    /** To show where the camera points; seldom enough for E Ink. */
    class Picture(val bitmap: Bitmap) : Look

    /** What the code says; in one that holds bytes each letter stands for one of them, as in ISO 8859-1. */
    class Code(val text: String) : Look

    /** Another app has the camera, or there is none. */
    data object NoCamera : Look
}

/** Looks for a QR code, with the camera or in a picture. */
class CodeScanner(private val context: Context) {

    /** Runs the camera as long as somebody collects. The permission has to be there. */
    @SuppressLint("MissingPermission")
    fun look(): Flow<Look> = callbackFlow {
        val manager = context.getSystemService(CameraManager::class.java)
        val thread = HandlerThread("camera").apply { start() }
        val handler = Handler(thread.looper)
        var reader: ImageReader? = null
        var device: CameraDevice? = null
        try {
            val camera = manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_BACK } ?: manager.cameraIdList.firstOrNull()
            if (camera == null) trySend(Look.NoCamera) else {
                val about = manager.getCameraCharacteristics(camera)
                val turned = about.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
                val size = about.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!.getOutputSizes(ImageFormat.YUV_420_888).minByOrNull { distance(it) }!!
                val images = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2).also { reader = it }
                var shownAt = 0L
                images.setOnImageAvailableListener({ from ->
                    from.acquireLatestImage()?.use { image ->
                        val grey = Grey.of(image)
                        read(grey.source())?.let { trySend(Look.Code(it)) }
                        val now = SystemClock.elapsedRealtime()
                        if (now - shownAt >= SELDOM) {
                            shownAt = now
                            trySend(Look.Picture(grey.picture(turned)))
                        }
                    }
                }, handler)
                manager.openCamera(camera, object : CameraDevice.StateCallback() {
                    override fun onOpened(opened: CameraDevice) {
                        device = opened
                        try {
                            start(opened, images, handler) { trySend(Look.NoCamera) }
                        } catch (_: CameraAccessException) {
                            trySend(Look.NoCamera)
                        }
                    }

                    override fun onDisconnected(lost: CameraDevice) {
                        lost.close()
                        trySend(Look.NoCamera)
                    }

                    override fun onError(lost: CameraDevice, error: Int) {
                        lost.close()
                        trySend(Look.NoCamera)
                    }
                }, handler)
            }
        } catch (_: CameraAccessException) {
            trySend(Look.NoCamera)
        } catch (_: SecurityException) {
            trySend(Look.NoCamera)
        }
        awaitClose {
            // On its own thread, so that nothing comes in between.
            handler.post {
                device?.close()
                reader?.close()
                thread.quitSafely()
            }
        }
    }

    /** Large enough to read a full code from a hand's breadth away, and not larger. */
    private fun distance(size: Size) = kotlin.math.abs(size.width * size.height - 1280 * 960)

    private fun start(camera: CameraDevice, images: ImageReader, handler: Handler, failed: () -> Unit) {
        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(images.surface)
            set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }.build()
        val state = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) = try {
                session.setRepeatingRequest(request, null, handler)
                Unit
            } catch (_: CameraAccessException) {
                failed()
            } catch (_: IllegalStateException) {
                // Closed in the meantime.
            }

            override fun onConfigureFailed(session: CameraCaptureSession) = failed()
        }
        camera.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(images.surface)), Executor(handler::post), state))
    }

    /** What the code in a picture says; null if there is none to be seen. */
    @Throws(IOException::class)
    fun read(uri: Uri): String? {
        val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val scale = (LONGEST / maxOf(info.size.width, info.size.height)).coerceAtMost(1f)
            decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        return read(picture)
    }

    /** Only how bright each point is; a code has no colours. */
    internal class Grey(private val bytes: ByteArray, private val width: Int, private val height: Int) {
        fun source(): LuminanceSource = PlanarYUVLuminanceSource(bytes, width, height, 0, 0, width, height, false)

        /** The middle of it, upright and small. */
        fun picture(turned: Int): Bitmap {
            val side = minOf(width, height)
            val step = (side / SHOWN).coerceAtLeast(1)
            val small = side / step
            val left = (width - side) / 2
            val top = (height - side) / 2
            val colors = IntArray(small * small) { i ->
                val level = bytes[(top + i / small * step) * width + left + i % small * step].toInt() and 255
                (255 shl 24) or (level shl 16) or (level shl 8) or level
            }
            val bitmap = Bitmap.createBitmap(colors, small, small, Bitmap.Config.ARGB_8888)
            return if (turned == 0) bitmap else Bitmap.createBitmap(bitmap, 0, 0, small, small, Matrix().apply { postRotate(turned.toFloat()) }, false)
        }

        companion object {
            fun of(image: Image): Grey {
                val plane = image.planes[0]
                val bytes = ByteArray(image.width * image.height)
                val buffer = plane.buffer
                // The rows may be longer in the buffer than in the picture.
                for (row in 0 until image.height) {
                    buffer.position(row * plane.rowStride)
                    buffer.get(bytes, row * image.width, image.width)
                }
                return Grey(bytes, image.width, image.height)
            }
        }
    }

    companion object {
        private const val SELDOM = 500L
        private const val SHOWN = 360
        private const val LONGEST = 1600f

        internal fun read(picture: Bitmap): String? {
            val pixels = IntArray(picture.width * picture.height)
            picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
            return read(RGBLuminanceSource(picture.width, picture.height, pixels))
        }

        /** Looks twice: one way copes with shadows, the other with codes that fill the picture. */
        internal fun read(source: LuminanceSource): String? {
            val hints = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.CHARACTER_SET to "ISO-8859-1")
            for (picture in listOf(HybridBinarizer(source), GlobalHistogramBinarizer(source))) try {
                return QRCodeReader().decode(BinaryBitmap(picture), hints).text
            } catch (_: ReaderException) {
                // Not to be seen this way.
            }
            return null
        }
    }
}
