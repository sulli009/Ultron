package com.sohail.ultron

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * "Ultron, dekho samne kya hai": takes a photo with the phone camera (no shutter tap needed) and asks the
 * free Gemini key what is in it. The photo is taken by an invisible screen (CameraShotActivity), because
 * Android only lets an app on screen use the camera.
 */
object CameraLook {
    @Volatile
    internal var latch: CountDownLatch? = null

    @Volatile
    internal var error = ""

    fun shotFile(ctx: Context) = File(ctx.cacheDir, "camera_look.jpg")

    fun tool(ctx: Context, question: String, camera: String): String {
        if (ctx.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return "Camera permission is off. Ask the user to open Ultron → Settings → Permissions & setup → Camera."
        }
        val key = Prefs.geminiKey(ctx).ifBlank { if (BuildConfig.FREE) Prefs.claudeKey(ctx) else "" }
        if (key.isBlank()) return "Looking through the camera needs the free Gemini key in Ultron settings."
        val front = camera.trim().lowercase() in listOf("front", "selfie", "samne wala", "mera")
        val f = shotFile(ctx)
        f.delete()
        error = ""
        val l = CountDownLatch(1)
        latch = l
        try {
            ctx.startActivity(
                Intent(ctx, CameraShotActivity::class.java)
                    .putExtra("front", front)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
        } catch (e: Exception) {
            return "Could not open the camera: ${e.message}"
        }
        l.await(15, TimeUnit.SECONDS)
        if (!f.exists() || f.length() < 2000) return "The camera did not take a picture${if (error.isNotBlank()) " ($error)" else ""}."
        val q = question.ifBlank { "Describe what you see in front of the camera." }
        val answer = try {
            FreeBrain.imageText(
                f, key,
                "This photo was just taken with the user's phone camera. $q " +
                    "Answer briefly (2-3 sentences) in the same language as the question; Roman Urdu if it is Urdu. " +
                    "If you can read text (labels, number plates, documents), include it."
            ).trim()
        } catch (e: Exception) {
            return "Gemini could not look at the photo: ${FreeBrain.friendly(e.message ?: "")}"
        }
        return "Camera (${if (front) "front" else "back"}) sees: $answer"
    }
}

/** Invisible screen that opens the camera, lets exposure settle for a moment, takes one JPEG and closes. */
class CameraShotActivity : Activity() {
    private var thread: HandlerThread? = null
    private var device: CameraDevice? = null
    private var reader: ImageReader? = null
    private var texture: SurfaceTexture? = null
    private var finished = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        try {
            start(intent.getBooleanExtra("front", false))
        } catch (e: Exception) {
            done("camera error: ${e.message}")
        }
        window.decorView.postDelayed({ done("timed out") }, 12_000)
    }

    @SuppressLint("MissingPermission")
    private fun start(front: Boolean) {
        val cm = getSystemService(CameraManager::class.java)
        val want = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == want }
            ?: cm.cameraIdList.first()
        val ch = cm.getCameraCharacteristics(id)
        val sizes = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!.getOutputSizes(ImageFormat.JPEG)
        val size = sizes.filter { maxOf(it.width, it.height) <= 1920 }.maxByOrNull { it.width * it.height }
            ?: sizes.minByOrNull { it.width * it.height }!!
        val sensor = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        val t = HandlerThread("jarvis-cam").also { it.start() }
        thread = t
        val h = Handler(t.looper)
        val r = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)
        reader = r
        r.setOnImageAvailableListener({ rd ->
            val img = rd.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val buf = img.planes[0].buffer
                val bytes = ByteArray(buf.remaining())
                buf.get(bytes)
                CameraLook.shotFile(this).writeBytes(bytes)
            } finally {
                img.close()
            }
            runOnUiThread { done("") }
        }, h)
        val st = SurfaceTexture(0).apply { setDefaultBufferSize(640, 480) }
        texture = st
        val preview = Surface(st)

        cm.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(cam: CameraDevice) {
                device = cam
                @Suppress("DEPRECATION")
                cam.createCaptureSession(listOf(preview, r.surface), object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        try {
                            val p = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(preview)
                                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            }
                            s.setRepeatingRequest(p.build(), null, h)
                            // let focus and exposure settle, then take the real photo
                            h.postDelayed({
                                try {
                                    val still = cam.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                        addTarget(r.surface)
                                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                        set(CaptureRequest.JPEG_ORIENTATION, sensor)
                                        set(CaptureRequest.JPEG_QUALITY, 88.toByte())
                                    }
                                    s.capture(still.build(), null, h)
                                } catch (e: Exception) {
                                    runOnUiThread { done("capture failed") }
                                }
                            }, 1400)
                        } catch (e: Exception) {
                            runOnUiThread { done("preview failed") }
                        }
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        runOnUiThread { done("camera setup failed") }
                    }
                }, h)
            }

            override fun onDisconnected(cam: CameraDevice) {
                cam.close()
                runOnUiThread { done("camera busy") }
            }

            override fun onError(cam: CameraDevice, error: Int) {
                cam.close()
                runOnUiThread { done("camera error $error") }
            }
        }, h)
    }

    private fun done(err: String) {
        if (finished) return
        finished = true
        if (err.isNotBlank()) CameraLook.error = err
        try { device?.close() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { texture?.release() } catch (_: Exception) {}
        thread?.quitSafely()
        CameraLook.latch?.countDown()
        finish()
    }
}
