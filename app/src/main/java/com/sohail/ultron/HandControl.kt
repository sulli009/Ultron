package com.sohail.ultron

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.Surface
import android.view.WindowManager
import android.widget.TextView
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import kotlin.math.abs

/**
 * Haath mode: control the phone with hand movements in front of the front camera (like the video), no touch.
 *  - hand moves UP    = swipe up   (next reel / scroll down)
 *  - hand moves DOWN  = swipe down (previous / scroll up)
 *  - hand moves LEFT / RIGHT = swipe left / right (next / previous photo, page)
 *  - fist (muthi) for half a second = tap the middle of the screen (pause / play)
 *  - two fingers (✌) for half a second = Back
 * A separate on/off option: it keeps the camera on, so use it only when needed (battery).
 * A small "✋" badge shows it is on; it turns green when it sees your hand. Tap the badge to turn it off.
 */
class HandControlService : Service() {
    companion object {
        @Volatile
        var running = false

        @Volatile
        var mouse = false

        fun start(c: Context) {
            c.startForegroundService(Intent(c, HandControlService::class.java))
        }

        fun stop(c: Context) {
            c.stopService(Intent(c, HandControlService::class.java))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var camH: Handler? = null
    private var device: CameraDevice? = null
    private var reader: ImageReader? = null
    private var texture: SurfaceTexture? = null
    private var marker: HandLandmarker? = null
    private var badge: TextView? = null
    private var sensor = 270
    private var lastFrame = 0L

    // gesture state
    private val track = ArrayDeque<Triple<Long, Float, Float>>()
    private var cooldownUntil = 0L
    private var poseSince = 0L
    private var pose = ""
    private var handSeenAt = 0L

    // ---- mouse mode state
    private var cursor: android.view.View? = null
    private var cursorLp: WindowManager.LayoutParams? = null
    private var mx = -1f; private var my = -1f          // smooth cursor (screen pixels)
    private var pinched = false
    private var pinchAt = 0L
    private var pinchX = 0f; private var pinchY = 0f
    private var dragging = false
    private var pressed = false                         // long press ho chuka

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("hand_mode", "Haath mode", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "hand_mode")
            .setContentTitle("✋ Haath mode ON")
            .setContentText("Haath hila kar phone chalayein. Band karne ke liye ✋ badge dabayein.")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(91, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
            else startForeground(91, n)
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        running = true
        showBadge()
        if (mouse) showCursor()
        try {
            marker = HandLandmarker.createFromOptions(
                this,
                HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
                    .setRunningMode(RunningMode.VIDEO)
                    .setNumHands(1)
                    .setMinHandDetectionConfidence(0.5f)
                    .setMinTrackingConfidence(0.5f)
                    .build()
            )
            openCamera()
        } catch (e: Exception) {
            badgeText("✋ Error: ${e.message?.take(40)}", Color.rgb(200, 60, 60))
            main.postDelayed({ stopSelf() }, 4000)
        }
        return START_NOT_STICKY
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun openCamera() {
        val cm = getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        } ?: cm.cameraIdList.first()
        sensor = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 270
        val t = HandlerThread("hand-cam").also { it.start() }
        thread = t
        val h = Handler(t.looper)
        camH = h
        val r = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2)
        reader = r
        r.setOnImageAvailableListener({ rd ->
            val img = rd.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastFrame >= 110) { // ~9 frames a second is enough and saves battery
                    lastFrame = now
                    process(yuvToBitmap(img), now)
                }
            } catch (_: Exception) {
            } finally {
                img.close()
            }
        }, h)
        val st = SurfaceTexture(0).apply { setDefaultBufferSize(320, 240) }
        texture = st
        cm.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(cam: CameraDevice) {
                device = cam
                @Suppress("DEPRECATION")
                cam.createCaptureSession(listOf(r.surface), object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        try {
                            val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(r.surface)
                                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            }
                            s.setRepeatingRequest(req.build(), null, h)
                        } catch (_: Exception) {
                        }
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        badgeText("✋ Camera busy", Color.rgb(200, 60, 60))
                    }
                }, h)
            }

            override fun onDisconnected(cam: CameraDevice) {
                cam.close()
                badgeText("✋ Camera busy", Color.rgb(200, 60, 60))
            }

            override fun onError(cam: CameraDevice, error: Int) {
                cam.close()
                badgeText("✋ Camera error $error", Color.rgb(200, 60, 60))
            }
        }, h)
    }

    /** YUV_420_888 -> upright, mirrored (like a selfie) bitmap. */
    private fun yuvToBitmap(img: android.media.Image): Bitmap {
        val w = img.width
        val h = img.height
        val yP = img.planes[0]; val uP = img.planes[1]; val vP = img.planes[2]
        val yB = yP.buffer; val uB = uP.buffer; val vB = vP.buffer
        val px = IntArray(w * h)
        for (j in 0 until h) {
            for (i in 0 until w) {
                val y = (yB.get(j * yP.rowStride + i * yP.pixelStride).toInt() and 0xff)
                val uvIndex = (j / 2) * uP.rowStride + (i / 2) * uP.pixelStride
                val u = (uB.get(uvIndex).toInt() and 0xff) - 128
                val v = (vB.get((j / 2) * vP.rowStride + (i / 2) * vP.pixelStride).toInt() and 0xff) - 128
                val r = (y + 1.402f * v).toInt().coerceIn(0, 255)
                val g = (y - 0.344f * u - 0.714f * v).toInt().coerceIn(0, 255)
                val b = (y + 1.772f * u).toInt().coerceIn(0, 255)
                px[j * w + i] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val raw = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        val m = Matrix().apply {
            postRotate(sensor.toFloat())
            postScale(-1f, 1f) // mirror: your right = screen right
        }
        return Bitmap.createBitmap(raw, 0, 0, w, h, m, true)
    }

    private fun process(bmp: Bitmap, now: Long) {
        val lm = marker ?: return
        val res = lm.detectForVideo(BitmapImageBuilder(bmp).build(), now)
        val hands = res.landmarks()
        if (hands.isEmpty()) {
            if (mouse) { cursorVisible(false); pinched = false; dragging = false }
            if (now - handSeenAt > 700) { track.clear(); pose = "" }
            if (now - handSeenAt in 700..900) badgeText("✋ Haath mode", Color.argb(220, 40, 60, 90))
            return
        }
        if (now - handSeenAt > 900) badgeText("✋ Haath dikh raha hai", Color.argb(230, 30, 150, 80))
        handSeenAt = now
        val p = hands[0]
        if (mouse) { mouseStep(p, now); return }
        fun up(tip: Int, pip: Int) = p[tip].y() < p[pip].y()
        val ext = listOf(up(8, 6), up(12, 10), up(16, 14), up(20, 18))
        val count = ext.count { it }
        val newPose = when {
            count == 0 -> "fist"
            ext[0] && ext[1] && !ext[2] && !ext[3] -> "victory"
            count >= 3 -> "open"
            else -> "other"
        }
        if (newPose != pose) { pose = newPose; poseSince = now }
        if (now < cooldownUntil) return

        // held poses
        if (pose == "fist" && now - poseSince > 500) { fire("tap", "✊ Tap"); return }
        if (pose == "victory" && now - poseSince > 600) { fire("back", "✌ Back"); return }

        // swipes with an open hand: watch the palm centre over the last 0.6 s
        if (pose != "open") { track.clear(); return }
        val cx = p[9].x(); val cy = p[9].y()
        track.addLast(Triple(now, cx, cy))
        while (track.isNotEmpty() && now - track.first().first > 600) track.removeFirst()
        val first = track.first()
        val dx = cx - first.second
        val dy = cy - first.third
        when {
            abs(dy) > 0.22f && abs(dy) > abs(dx) * 1.3f -> fire(if (dy < 0) "down" else "up", if (dy < 0) "⬆ Next" else "⬇ Previous")
            abs(dx) > 0.25f && abs(dx) > abs(dy) * 1.3f -> fire(if (dx < 0) "right" else "left", if (dx < 0) "⬅ Left" else "➡ Right")
        }
    }

    private fun fire(action: String, label: String) {
        cooldownUntil = System.currentTimeMillis() + 1100
        track.clear()
        poseSince = System.currentTimeMillis() + 100_000 // a held pose fires once
        val svc = JarvisAccessibilityService.instance
        if (svc == null) {
            badgeText("✋ Screen control off", Color.rgb(200, 60, 60))
            return
        }
        main.post {
            when (action) {
                "tap" -> {
                    val dm = resources.displayMetrics
                    svc.tapPoint(dm.widthPixels / 2f, dm.heightPixels / 2f)
                }
                "back" -> svc.press("back")
                else -> svc.scroll(action)
            }
        }
        badgeText(label, Color.argb(240, 40, 120, 220))
        main.postDelayed({ if (running) badgeText("✋ Haath dikh raha hai", Color.argb(230, 30, 150, 80)) }, 900)
    }

    // ---------------------------------------------------------------- mouse mode

    private fun screenSize(): Pair<Float, Float> {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            b.width().toFloat() to b.height().toFloat()
        } else {
            val dm = resources.displayMetrics
            dm.widthPixels.toFloat() to dm.heightPixels.toFloat()
        }
    }

    private fun mouseStep(p: List<com.google.mediapipe.tasks.components.containers.NormalizedLandmark>, now: Long) {
        val (sw, sh) = screenSize()
        // cursor pehli ungli ki jar (5) se — chutki bajate waqt ye kam hilti hai, is liye click sahi jagah hota hai
        val ax = ((p[5].x() - 0.22f) / 0.56f).coerceIn(0f, 1f)
        val ay = ((p[5].y() - 0.18f) / 0.50f).coerceIn(0f, 1f)
        val tx = ax * sw; val ty = ay * sh

        fun d(a: Int, b: Int): Float {
            val dx = p[a].x() - p[b].x(); val dy = p[a].y() - p[b].y()
            return kotlin.math.sqrt(dx * dx + dy * dy)
        }
        val palm = d(5, 17).coerceAtLeast(0.001f)
        val gap = d(4, 8) / palm
        val nowPinched = if (pinched) gap < 0.55f else gap < 0.35f   // hysteresis: kaanpne se click na toote

        // smoothing: chhoti hilne ko dabao, bari harkat jaldi follow karo
        if (mx < 0) { mx = tx; my = ty }
        val jump = kotlin.math.hypot(tx - mx, ty - my)
        val alpha = when {
            nowPinched && !dragging -> 0f          // chutki ke waqt cursor roko (click ke liye)
            jump > sw * 0.15f -> 0.6f
            else -> 0.3f
        }
        mx += (tx - mx) * alpha; my += (ty - my) * alpha

        if (nowPinched && !pinched) {           // chutki shuru
            pinched = true; pinchAt = now; pinchX = mx; pinchY = my; dragging = false; pressed = false
        } else if (nowPinched && pinched) {     // chutki jaari
            val moved = kotlin.math.hypot(tx - pinchX, ty - pinchY)
            if (!dragging && !pressed && moved > sw * 0.06f) dragging = true
            if (dragging) { mx += (tx - mx) * 0.4f; my += (ty - my) * 0.4f }
            if (!dragging && !pressed && now - pinchAt > 900) {
                pressed = true
                val x = pinchX; val y = pinchY
                main.post { cursorVisible(false); JarvisAccessibilityService.instance?.longPress(x, y); main.postDelayed({ cursorVisible(true) }, 900) }
                badgeText("🖱 Long press", Color.argb(240, 40, 120, 220))
            }
        } else if (!nowPinched && pinched) {    // chutki chhori
            pinched = false
            val svc = JarvisAccessibilityService.instance
            if (svc == null) { badgeText("✋ Screen control off", Color.rgb(200, 60, 60)); return }
            val x1 = pinchX; val y1 = pinchY; val x2 = mx; val y2 = my
            when {
                dragging -> main.post { svc.drag(x1, y1, x2, y2) }
                !pressed && now - pinchAt < 900 -> main.post {
                    // cursor ko lamhe bhar hatao taake tap neeche wali cheez par lage
                    cursorVisible(false); svc.tapPoint(x1, y1); main.postDelayed({ cursorVisible(true) }, 150)
                }
            }
            if (!pressed) badgeText(if (dragging) "🖱 Drag" else "🖱 Click", Color.argb(240, 40, 120, 220))
            dragging = false
            main.postDelayed({ if (running && mouse) badgeText("🖱 Mouse mode", Color.argb(230, 30, 150, 80)) }, 700)
        }
        moveCursor(mx, my, nowPinched)
    }

    private fun showCursor() {
        if (cursor != null || !Settings.canDrawOverlays(this)) return
        main.post {
            try {
                if (cursor != null) return@post
                val d = resources.displayMetrics.density
                val size = (26 * d).toInt()
                val v = android.view.View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.argb(110, 40, 140, 255))
                        setStroke((2.5f * d).toInt(), Color.WHITE)
                    }
                }
                val lp = WindowManager.LayoutParams(
                    size, size,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                )
                lp.gravity = Gravity.TOP or Gravity.START
                (getSystemService(WINDOW_SERVICE) as WindowManager).addView(v, lp)
                cursor = v; cursorLp = lp
                v.visibility = android.view.View.GONE
            } catch (_: Exception) {
            }
        }
    }

    private fun moveCursor(x: Float, y: Float, pinch: Boolean) {
        main.post {
            val v = cursor ?: run { showCursor(); return@post }
            val lp = cursorLp ?: return@post
            lp.x = (x - lp.width / 2f).toInt(); lp.y = (y - lp.height / 2f).toInt()
            (v.background as? GradientDrawable)?.setColor(if (pinch) Color.argb(200, 255, 150, 40) else Color.argb(110, 40, 140, 255))
            if (v.visibility != android.view.View.VISIBLE) v.visibility = android.view.View.VISIBLE
            try { (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(v, lp) } catch (_: Exception) {}
        }
    }

    private fun cursorVisible(show: Boolean) {
        main.post { cursor?.visibility = if (show) android.view.View.VISIBLE else android.view.View.GONE }
    }

    // ---------------------------------------------------------------- badge

    private fun showBadge() {
        if (!Settings.canDrawOverlays(this)) return
        main.post {
            try {
                val d = resources.displayMetrics.density
                val v = TextView(this).apply {
                    text = "✋ Haath mode"
                    textSize = 12f
                    setTextColor(Color.WHITE)
                    setPadding((12 * d).toInt(), (7 * d).toInt(), (12 * d).toInt(), (7 * d).toInt())
                    background = GradientDrawable().apply { cornerRadius = 40 * d; setColor(Color.argb(220, 40, 60, 90)) }
                    setOnClickListener {
                        Prefs.setHandMode(this@HandControlService, false)
                        stopSelf()
                    }
                    setOnLongClickListener {
                        mouse = !mouse
                        pinched = false; dragging = false; mx = -1f
                        if (mouse) showCursor() else cursorVisible(false)
                        badgeText(if (mouse) "🖱 Mouse mode" else "✋ Haath mode", Color.argb(230, 40, 60, 90))
                        true
                    }
                }
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                )
                lp.gravity = Gravity.TOP or Gravity.START
                lp.x = (10 * d).toInt()
                lp.y = (36 * d).toInt()
                (getSystemService(WINDOW_SERVICE) as WindowManager).addView(v, lp)
                badge = v
            } catch (_: Exception) {
            }
        }
    }

    private fun badgeText(t: String, color: Int) {
        main.post {
            badge?.text = t
            (badge?.background as? GradientDrawable)?.setColor(color)
        }
    }

    override fun onDestroy() {
        running = false
        try { device?.close() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { texture?.release() } catch (_: Exception) {}
        thread?.quitSafely()
        try { marker?.close() } catch (_: Exception) {}
        main.post {
            badge?.let { try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } catch (_: Exception) {} }
            badge = null
            cursor?.let { try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } catch (_: Exception) {} }
            cursor = null
        }
        super.onDestroy()
    }
}
