package com.vi.edgelight

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.media.audiofx.Visualizer
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.view.Surface
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class EdgeLightService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: CloudEdgeView
    private lateinit var windowParams: WindowManager.LayoutParams
    private var visualizer: Visualizer? = null
    private var viewAdded = false
    private var receiverRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!::overlayView.isInitialized) return
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    try {
                        if (viewAdded) {
                            windowManager.updateViewLayout(overlayView, windowParams)
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                    overlayView.setScreenOn(true)
                }
                Intent.ACTION_SCREEN_OFF -> overlayView.setScreenOn(false)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        overlayView = CloudEdgeView(this)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        @Suppress("DEPRECATION")
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED

        windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            // Tràn sát vùng nốt ruồi camera để không bị đẩy lệch khi xoay ngang
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        try {
            windowManager.addView(overlayView, windowParams)
            viewAdded = true
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(this, "Không thể tạo lớp phủ: ${e.message}", Toast.LENGTH_LONG).show()
            stopSelf()
            return
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        overlayView.setScreenOn(pm.isInteractive)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
        receiverRegistered = true

        updateScreenRotation()
        initVisualizer()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::overlayView.isInitialized) return
        updateScreenRotation()
        overlayView.requestApplyInsets()
    }

    private fun updateScreenRotation() {
        @Suppress("DEPRECATION")
        val rotation = windowManager.defaultDisplay.rotation
        overlayView.updateRotation(rotation)
    }

    private fun startForegroundNotification() {
        val channelId = "edge_light_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Edge Light Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Edge Light đang chạy")
            .setContentText("Dọc: Mây & mưa lofi | Ngang: Mây quanh camera")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
        startForeground(1, notification)
    }

    private fun initVisualizer() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(this, "Chưa cấp quyền Micro", Toast.LENGTH_LONG).show()
            return
        }

        try {
            val range = Visualizer.getCaptureSizeRange()
            val v = Visualizer(0)
            visualizer = v
            v.apply {
                // Phải tắt trước khi thay đổi captureSize
                enabled = false
                captureSize = 1024.coerceIn(range[0], range[1])
                setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(
                        visualizer: Visualizer?,
                        waveform: ByteArray?,
                        samplingRate: Int
                    ) {
                    }

                    override fun onFftDataCapture(
                        visualizer: Visualizer?,
                        fft: ByteArray?,
                        samplingRate: Int
                    ) {
                        if (fft == null || fft.size < 16 || !::overlayView.isInitialized) return
                        val copy = fft.copyOf()
                        overlayView.post { overlayView.updateFft(copy) }
                    }
                }, Visualizer.getMaxCaptureRate() / 2, false, true)
                enabled = true
            }
        } catch (e: Exception) {
            e.printStackTrace()
            try {
                visualizer?.release()
            } catch (_: Exception) {
            }
            visualizer = null
            Toast.makeText(this, "Lỗi Visualizer: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (receiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
        try {
            visualizer?.enabled = false
            visualizer?.release()
        } catch (_: Exception) {
        }
        visualizer = null
        if (::overlayView.isInitialized) {
            overlayView.releaseResources()
            if (viewAdded) {
                try {
                    windowManager.removeView(overlayView)
                } catch (_: Exception) {
                }
                viewAdded = false
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    class CloudEdgeView(context: Context) : View(context) {

        private data class CloudPuff(
            val layer: Int,
            var u: Float,
            val speed: Float,
            val rx: Float,
            val ry: Float,
            val band: Int,
            val phase: Float
        )

        private data class KickWave(
            val u: Float,
            val angleDeg: Float,
            val power: Float,
            val variant: Int,
            var age: Float = 0f
        )

        private data class LightBeam(
            val u: Float,
            val skew: Float,
            val power: Float,
            var life: Float = 1f
        )

        private data class Teardrop(
            var x: Float,
            var y: Float,
            val speed: Float,
            val driftX: Float,
            val depth: Float,
            val alpha: Float
        )

        private data class MistRing(
            var life: Float,
            var rMul: Float,
            val rotDeg: Float
        )

        // Hệ số độ nhạy cho captureSize = 1024; chỉnh trực tiếp nếu Nova 5T quá nhạy hoặc quá yếu
        private val bassDivisor = 42f
        private val midDivisor = 24f
        private val trebleDivisor = 16f
        private val bandDivisor = 26f

        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
        }
        private val dstRect = RectF()
        private val spriteMatrix = Matrix()

        // Sprite mây tích fBM 4 lớp có đổ bóng 3D định hướng dùng chung cho cả 2 chế độ
        private val vaporVariants: Array<Bitmap> = arrayOf(
            createCloudBitmap(160, 108, seed = 17, isOvercast = false),
            createCloudBitmap(160, 108, seed = 61, isOvercast = false)
        )
        private val overcastVariants: Array<Bitmap> = arrayOf(
            createCloudBitmap(160, 108, seed = 17, isOvercast = true),
            createCloudBitmap(160, 108, seed = 61, isOvercast = true)
        )
        private val sunSprite: Bitmap = createSoftGlowBitmap(255, 226, 166, 0.68f)
        private val beamWarmSprite: Bitmap = createLightBeamBitmap(255, 246, 218, 255, 206, 134, 0.68f)
        private val raindropSprite: Bitmap = createRaindropBitmap()
        private val topMistSprite: Bitmap = createTopMistBitmap()

        // Vành mây tích fBM ôm lỗ camera trên tọa độ phẳng (chừa lõi camera sắc nét)
        private val haloSprite: Bitmap = createHaloBitmap()
        private val cloudRingA: Bitmap = createCloudRingBitmap(size = 192, seed = 29, isOvercast = false)
        private val cloudRingB: Bitmap = createCloudRingBitmap(size = 192, seed = 83, isOvercast = false)
        private val overcastRing: Bitmap = createCloudRingBitmap(size = 192, seed = 29, isOvercast = true)

        // 3 tầng mây thị sai cho màn hình dọc
        private val clouds = Array(30) { i ->
            val layer = when {
                i < 8 -> 0
                i < 20 -> 1
                else -> 2
            }
            CloudPuff(
                layer = layer,
                u = (i * 0.37f) % 1f,
                speed = when (layer) {
                    0 -> 0.012f
                    1 -> 0.022f
                    else -> 0.036f
                } * (0.8f + (i % 5) * 0.1f),
                rx = when (layer) {
                    0 -> 0.22f + (i % 3) * 0.05f
                    1 -> 0.13f + (i % 4) * 0.03f
                    else -> 0.08f + (i % 3) * 0.025f
                },
                ry = when (layer) {
                    0 -> 34f
                    1 -> 26f
                    else -> 16f
                },
                band = i % 16,
                phase = i * 1.13f
            )
        }

        private val teardrops = Array(30) { i ->
            val depth = if (i % 3 == 0) 0.35f + (i % 4) * 0.08f else 0.72f + (i % 4) * 0.10f
            Teardrop(
                x = (i * 0.37f) % 1f,
                y = (i * 0.61f) % 1f,
                speed = 0.52f + depth * 0.68f,
                driftX = -0.055f - depth * 0.035f,
                depth = depth,
                alpha = 0.30f + depth * 0.44f
            )
        }

        private val bands = FloatArray(16)
        private val kicks = ArrayList<KickWave>(6)
        private val lightBeams = ArrayList<LightBeam>(2)
        private val mistRings = ArrayList<MistRing>(4)

        private var bass = 0f
        private var mid = 0f
        private var treble = 0f
        private var bassAvg = 0f
        private var rainMood = 0f
        private var kickRateAvg = 0f
        private var lastKickMs = 0L
        private var lastAudioMs = 0L
        private var lastFftMs = 0L

        private var timeSec = 0f
        private var rotRingADeg = 0f
        private var rotRingBDeg = 28f
        private var driftBoost = 0f

        private var currentRotation = Surface.ROTATION_0
        private var cutoutRect: Rect? = null

        private var screenOn = true
        private var renderingActive = true
        private var attached = false
        private var loopPosted = false
        private var lastFrameMs = 0L

        private val frameTick = Runnable {
            loopPosted = false
            if (!attached || !screenOn || !renderingActive) return@Runnable

            val nowMs = SystemClock.elapsedRealtime()
            val dt = if (lastFrameMs == 0L) 0.016f else ((nowMs - lastFrameMs) / 1000f).coerceIn(0.001f, 0.05f)
            lastFrameMs = nowMs

            // Bắt kịp trường hợp lật ngang 180 độ khi hệ thống không gọi onConfigurationChanged
            display?.rotation?.let { currentRotation = it }

            updateState(dt, nowMs)
            invalidate()
            scheduleNextFrame()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            attached = true
            lastFrameMs = 0L
            scheduleNextFrame()
        }

        override fun onDetachedFromWindow() {
            attached = false
            loopPosted = false
            removeCallbacks(frameTick)
            super.onDetachedFromWindow()
        }

        override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
            currentRotation = display?.rotation ?: currentRotation
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                cutoutRect = insets.displayCutout?.boundingRects?.firstOrNull()
            }
            postInvalidate()
            return super.onApplyWindowInsets(insets)
        }

        fun updateRotation(rotation: Int) {
            currentRotation = rotation
            postInvalidate()
        }

        fun setScreenOn(on: Boolean) {
            screenOn = on
            if (on && attached && renderingActive) {
                lastFrameMs = 0L
                scheduleNextFrame()
            } else {
                loopPosted = false
                removeCallbacks(frameTick)
            }
        }

        private fun scheduleNextFrame() {
            if (loopPosted || !attached || !screenOn || !renderingActive) return
            loopPosted = true
            val isQuiet = bass < 0.06f && mid < 0.06f && rainMood < 0.05f &&
                    kicks.isEmpty() && lightBeams.isEmpty() && mistRings.isEmpty()
            postOnAnimationDelayed(frameTick, if (isQuiet) 50L else 0L)
        }

        fun updateFft(fft: ByteArray) {
            if (!renderingActive || fft.size < 16) return
            val nowMs = SystemClock.elapsedRealtime()
            lastFftMs = nowMs

            val numBins = fft.size / 2
            var bSum = 0f
            var bCount = 0
            // Bỏ fft[0] (DC) và fft[1] (Nyquist); với captureSize 1024, bin 1..5 ≈ 43–215 Hz
            for (k in 1..min(5, numBins - 1)) {
                bSum += hypot(fft[k * 2].toDouble(), fft[k * 2 + 1].toDouble()).toFloat()
                bCount++
            }
            var mSum = 0f
            var mCount = 0
            for (k in 24..min(63, numBins - 1)) {
                mSum += hypot(fft[k * 2].toDouble(), fft[k * 2 + 1].toDouble()).toFloat()
                mCount++
            }
            var tSum = 0f
            var tCount = 0
            for (k in 64..min(128, numBins - 1)) {
                tSum += hypot(fft[k * 2].toDouble(), fft[k * 2 + 1].toDouble()).toFloat()
                tCount++
            }

            val nb = if (bCount > 0) (bSum / (bCount * bassDivisor)).coerceIn(0f, 1f) else 0f
            val nm = if (mCount > 0) (mSum / (mCount * midDivisor)).coerceIn(0f, 1f) else 0f
            val nt = if (tCount > 0) (tSum / (tCount * trebleDivisor)).coerceIn(0f, 1f) else 0f

            if (nb > 0.045f || nm > 0.04f || nt > 0.03f) {
                lastAudioMs = nowMs
            }

            if (nb > 0.3f && nb > bassAvg * 1.35f && nowMs - lastKickMs > 250L) {
                val gapSec = if (lastKickMs > 0L) ((nowMs - lastKickMs) / 1000f).coerceIn(0.25f, 3.0f) else 1.0f
                val instantRate = 1f / gapSec
                kickRateAvg = if (kickRateAvg <= 0f) instantRate else kickRateAvg * 0.7f + instantRate * 0.3f
                lastKickMs = nowMs
                spawnKick(0.2f + Random.nextFloat() * 0.6f, nb)
            }
            bassAvg += (nb - bassAvg) * 0.08f

            if (nb > bass) bass = bass * 0.40f + nb * 0.60f
            if (nm > mid) mid = mid * 0.50f + nm * 0.50f
            if (nt > treble) treble = treble * 0.45f + nt * 0.55f

            val maxBandBin = min(128, numBins - 1)
            for (i in 0 until 16) {
                val k = (1 + (i * max(1, maxBandBin - 1)) / 15).coerceIn(1, numBins - 1)
                val mag = hypot(fft[k * 2].toDouble(), fft[k * 2 + 1].toDouble()).toFloat()
                val v = (mag / bandDivisor).coerceIn(0f, 1f)
                if (v > bands[i]) bands[i] = bands[i] * 0.45f + v * 0.55f
            }
        }

        private fun spawnKick(originU: Float, power: Float) {
            val p = power.coerceIn(0.25f, 1f)
            val isLandscape =
                currentRotation == Surface.ROTATION_90 || currentRotation == Surface.ROTATION_270

            // ~35% số beat bật 1 luồng sáng đơn hạ mờ dần; tắt hẳn khi ở dạng lofi/mây đen
            val canSpawnBeam = lightBeams.isEmpty() || lightBeams.last().life < 0.35f
            if (rainMood < 0.25f && canSpawnBeam && Random.nextFloat() < 0.35f) {
                val sign = if (Random.nextBoolean()) 1f else -1f
                lightBeams.clear()
                lightBeams.add(
                    LightBeam(
                        u = originU,
                        skew = sign * (0.16f + Random.nextFloat() * 0.16f),
                        power = p
                    )
                )
                if (isLandscape) driftBoost = min(0.75f, driftBoost + 0.22f * p)
                return
            }

            kicks.add(KickWave(originU, Random.nextFloat() * 360f, p, Random.nextInt(vaporVariants.size), 0f))
            if (kicks.size > 6) kicks.removeAt(0)

            if (isLandscape) {
                driftBoost = min(0.75f, driftBoost + 0.32f * p)
                if (rainMood < 0.45f) {
                    mistRings.add(MistRing(life = 1f, rMul = 0f, rotDeg = Random.nextFloat() * 360f))
                    if (mistRings.size > 3) mistRings.removeAt(0)
                }
            }
        }

        private fun updateState(dt: Float, nowMs: Long) {
            timeSec += dt
            bass *= 0.08f.pow(dt)
            mid *= 0.12f.pow(dt)
            treble *= 0.10f.pow(dt)
            driftBoost *= 0.22f.pow(dt)
            for (i in 0 until 16) bands[i] *= 0.14f.pow(dt)

            // Dự phòng trường hợp EMUI ngừng gửi FFT khi tạm dừng nhạc
            if (nowMs - lastFftMs > 300L) {
                bassAvg *= 0.08f.pow(dt)
            }
            if (nowMs - lastKickMs > 2000L) {
                kickRateAvg *= exp(-dt * 0.32f)
            }

            val audioActive = (nowMs - lastAudioMs) < 1800L
            val rainTarget = computeRainTarget(audioActive, bass, mid, treble, kickRateAvg)
            val moodRate = if (rainTarget > rainMood) 0.42f else 0.9f
            rainMood = (rainMood + (rainTarget - rainMood) * min(1f, moodRate * dt)).coerceIn(0f, 1f)

            val isLandscape =
                currentRotation == Surface.ROTATION_90 || currentRotation == Surface.ROTATION_270
            val idle = bass < 0.06f && mid < 0.06f && rainMood < 0.05f

            if (isLandscape) {
                val speedMul = if (idle) 0.30f else (0.48f + mid * 0.38f + driftBoost * 0.42f)
                rotRingADeg = (rotRingADeg + 3.2f * speedMul * dt) % 360f
                rotRingBDeg = (rotRingBDeg - 2.3f * speedMul * dt) % 360f

                for (i in mistRings.size - 1 downTo 0) {
                    val mr = mistRings[i]
                    mr.rMul += dt * 1.15f
                    mr.life -= dt * 0.95f
                    if (mr.life <= 0f) mistRings.removeAt(i)
                }
            } else {
                val driftMul = if (idle) 0.55f else if (rainMood > 0.4f) 0.70f else 1f + mid * 1.05f
                for (i in 0 until clouds.size) {
                    clouds[i].u = (clouds[i].u + clouds[i].speed * driftMul * dt) % 1f
                }

                if (rainMood > 0.04f) {
                    for (drop in teardrops) {
                        drop.y += drop.speed * dt
                        drop.x += drop.driftX * dt
                        if (drop.y > 1f) {
                            drop.y -= 1f
                            drop.x = Random.nextFloat()
                        }
                        if (drop.x < 0f) drop.x += 1f
                    }
                }
            }

            for (i in kicks.size - 1 downTo 0) {
                kicks[i].age += dt
                if (kicks[i].age > 1.4f) kicks.removeAt(i)
            }
            for (i in lightBeams.size - 1 downTo 0) {
                lightBeams[i].life -= dt * (if (rainMood > 0.35f) 2.4f else 0.56f)
                if (lightBeams[i].life <= 0f) lightBeams.removeAt(i)
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!renderingActive || width <= 0 || height <= 0) return

            val w = width.toFloat()
            val h = height.toFloat()
            val isLandscape =
                currentRotation == Surface.ROTATION_90 || currentRotation == Surface.ROTATION_270

            if (isLandscape) {
                drawLandscape(canvas, w, h)
            } else {
                drawPortrait(canvas, w, h)
            }
        }

        private fun wrapDist(a: Float, b: Float): Float {
            val d = abs(a - b)
            return min(d, 1f - d)
        }

        private fun kickWaveAt(u: Float): Float {
            var energy = 0f
            for (i in 0 until kicks.size) {
                val k = kicks[i]
                val dist = wrapDist(u, k.u)
                val front = k.age * 1.15f
                val diff = (dist - front) * 5.2f
                energy += exp(-(diff * diff)) * exp(-k.age * 2.4f) * k.power
            }
            return energy.coerceIn(0f, 1f)
        }

        private fun stampWrapped(
            canvas: Canvas,
            bmp: Bitmap,
            cx: Float,
            cy: Float,
            rx: Float,
            ry: Float,
            viewW: Float,
            paint: Paint
        ) {
            dstRect.set(cx - rx, cy - ry, cx + rx, cy + ry)
            canvas.drawBitmap(bmp, null, dstRect, paint)
            if (cx - rx < 0f) {
                dstRect.set(cx + viewW - rx, cy - ry, cx + viewW + rx, cy + ry)
                canvas.drawBitmap(bmp, null, dstRect, paint)
            }
            if (cx + rx > viewW) {
                dstRect.set(cx - viewW - rx, cy - ry, cx - viewW + rx, cy + ry)
                canvas.drawBitmap(bmp, null, dstRect, paint)
            }
        }

        private fun drawRotatedSprite(
            canvas: Canvas,
            bmp: Bitmap,
            cx: Float,
            cy: Float,
            radius: Float,
            angleDeg: Float,
            paint: Paint
        ) {
            val scaleX = (radius * 2f) / bmp.width.toFloat()
            val scaleY = (radius * 2f) / bmp.height.toFloat()
            spriteMatrix.reset()
            spriteMatrix.postTranslate(-bmp.width * 0.5f, -bmp.height * 0.5f)
            spriteMatrix.postScale(scaleX, scaleY)
            spriteMatrix.postRotate(angleDeg)
            spriteMatrix.postTranslate(cx, cy)
            canvas.drawBitmap(bmp, spriteMatrix, paint)
        }

        private fun drawLightBeam(
            canvas: Canvas,
            ox: Float,
            oy: Float,
            beamW: Float,
            beamH: Float,
            angleDeg: Float,
            skewX: Float,
            alpha: Float
        ) {
            val warmFactor = (1f - rainMood * 1.45f).coerceIn(0f, 1f)
            val beamAlpha = alpha * warmFactor
            if (beamAlpha <= 0.01f) return
            canvas.save()
            canvas.translate(ox, oy)
            if (angleDeg != 0f) canvas.rotate(angleDeg)
            if (skewX != 0f) canvas.skew(skewX, 0f)
            dstRect.set(-beamW * 0.5f, 0f, beamW * 0.5f, beamH)
            glowPaint.alpha = (beamAlpha * 255f).toInt().coerceIn(0, 255)
            canvas.drawBitmap(beamWarmSprite, null, dstRect, glowPaint)
            canvas.restore()
        }

        private fun drawRaindrops(
            canvas: Canvas,
            xStart: Float,
            xEnd: Float,
            yStart: Float,
            ySpan: Float
        ) {
            if (rainMood <= 0.04f || ySpan <= 1f) return
            val widthSpan = xEnd - xStart
            for (drop in teardrops) {
                val fade = smoothstep(0f, 0.14f, drop.y) * (1f - smoothstep(0.62f, 1f, drop.y))
                val a = rainMood * drop.alpha * fade
                if (a <= 0.02f) continue

                val px = xStart + drop.x * widthSpan
                val py = yStart + drop.y * ySpan
                val vx = drop.driftX * widthSpan
                val vy = drop.speed * ySpan
                val tiltDeg = Math.toDegrees(atan2((-vx).toDouble(), vy.toDouble())).toFloat()
                val dropH = (0.065f + drop.depth * 0.085f) * ySpan
                val dropW = dropH * 0.25f

                bitmapPaint.alpha = (a * 255f).toInt().coerceIn(0, 255)
                canvas.save()
                canvas.translate(px, py)
                canvas.rotate(tiltDeg)
                dstRect.set(-dropW * 0.5f, -dropH * 0.88f, dropW * 0.5f, dropH * 0.12f)
                canvas.drawBitmap(raindropSprite, null, dstRect, bitmapPaint)
                canvas.restore()
            }
        }

        private fun drawPortrait(canvas: Canvas, w: Float, h: Float) {
            val pScale = w / 300f // Giữ đúng tỷ lệ bản preview 300px trên màn 1080px
            val idle = bass < 0.06f && mid < 0.06f && rainMood < 0.05f
            val warmFactor = (1f - rainMood * 1.45f).coerceIn(0f, 1f)

            drawRaindrops(canvas, -w * 0.05f, w * 1.05f, 12f * pScale, h * 0.30f)

            if (warmFactor > 0.04f) {
                val mistH = (if (idle) 18f else 28f + bass * 26f) * pScale
                bitmapPaint.alpha = ((if (idle) 0.38f else 0.50f + bass * 0.22f) * warmFactor * 255f).toInt().coerceIn(0, 255)
                dstRect.set(0f, 0f, w, mistH)
                canvas.drawBitmap(topMistSprite, null, dstRect, bitmapPaint)

                val sunU = 0.5f + sin(timeSec * 0.12f) * 0.22f
                bitmapPaint.alpha = ((if (idle) 0.20f else min(0.62f, 0.30f + bass * 0.22f + treble * 0.12f)) * warmFactor * 255f).toInt().coerceIn(0, 255)
                stampWrapped(
                    canvas, sunSprite, sunU * w, 2f * pScale,
                    w * (0.28f + bass * 0.08f),
                    (26f + bass * 22f + treble * 10f) * pScale,
                    w, bitmapPaint
                )

                for (i in 0 until lightBeams.size) {
                    val lb = lightBeams[i]
                    val env = smoothstep(0f, 0.14f, 1f - lb.life) * lb.life.pow(1.9f)
                    if (env <= 0.01f) continue
                    drawLightBeam(
                        canvas, lb.u * w, -4f * pScale,
                        w * (0.34f + 0.16f * lb.power),
                        h * (0.30f + 0.14f * lb.power),
                        0f, lb.skew, env * 0.68f
                    )
                }
            }

            for (i in 0 until clouds.size) {
                val c = clouds[i]
                val cx = c.u * w
                val rx = c.rx * w * 1.12f
                val wave = kickWaveAt(c.u)
                val local = bands[c.band]
                val breathe = sin(timeSec * 1.3f + c.phase) * (if (idle) 1.8f else 4.2f) * pScale
                val ry = (if (idle) c.ry * 0.56f else c.ry * (0.82f + bass * 0.54f + local * 0.40f + wave * 0.72f + rainMood * 0.22f)) * pScale
                val cy = max(-2f * pScale, (if (idle) 0f else 5f + bass * 9f + wave * 14f + rainMood * 4f) * pScale + breathe)
                val vIdx = i % vaporVariants.size

                val vAlpha = (if (idle) (if (c.layer == 2) 0.62f else 0.44f) else min(0.98f, 0.64f + local * 0.24f + wave * 0.22f)) * (1f - rainMood)
                if (vAlpha > 0.02f) {
                    bitmapPaint.alpha = (vAlpha * 255f).toInt().coerceIn(0, 255)
                    stampWrapped(canvas, vaporVariants[vIdx], cx, cy, rx, ry, w, bitmapPaint)
                }
                if (rainMood > 0.04f) {
                    bitmapPaint.alpha = (rainMood * (if (c.layer == 2) 0.80f else 0.94f) * 255f).toInt().coerceIn(0, 255)
                    stampWrapped(canvas, overcastVariants[vIdx], cx, cy, rx, ry, w, bitmapPaint)
                }
            }

            for (i in 0 until kicks.size) {
                val k = kicks[i]
                val bFade = exp(-k.age * 2.5f) * k.power
                if (bFade < 0.04f) continue
                val bGrow = 1f - exp(-k.age * 8f)
                val bx = k.u * w
                val bRx = w * (0.16f + 0.10f * bGrow)
                val bRy = (28f + 40f * k.power * bGrow) * pScale
                val bCy = (6f + 16f * k.power * bGrow) * pScale

                val vAlpha = bFade * 0.90f * (1f - rainMood)
                if (vAlpha > 0.02f) {
                    bitmapPaint.alpha = (vAlpha * 255f).toInt().coerceIn(0, 255)
                    stampWrapped(canvas, vaporVariants[k.variant], bx, bCy, bRx, bRy, w, bitmapPaint)
                }
                if (rainMood > 0.04f) {
                    bitmapPaint.alpha = (bFade * rainMood * 0.94f * 255f).toInt().coerceIn(0, 255)
                    stampWrapped(canvas, overcastVariants[k.variant], bx, bCy, bRx, bRy, w, bitmapPaint)
                }
                if (warmFactor > 0.04f) {
                    glowPaint.alpha = (bFade * 0.34f * warmFactor * 255f).toInt().coerceIn(0, 255)
                    stampWrapped(canvas, sunSprite, bx, 2f * pScale, bRx * 0.68f, bRy * 0.62f, w, glowPaint)
                }
            }

            if (bass > 0.1f && warmFactor > 0.04f) {
                for (c in clouds) {
                    if (c.layer == 0) continue
                    val wave = kickWaveAt(c.u)
                    val gAlpha = min(0.46f, bass * 0.24f + wave * 0.34f + treble * 0.10f) * warmFactor
                    if (gAlpha < 0.08f) continue
                    glowPaint.alpha = (gAlpha * 255f).toInt().coerceIn(0, 255)
                    stampWrapped(
                        canvas, sunSprite, c.u * w, (2f + bass * 8f) * pScale,
                        c.rx * w * 0.68f,
                        (12f + bass * 20f + wave * 14f) * pScale,
                        w, glowPaint
                    )
                }
            }

            bitmapPaint.alpha = 255
        }

        private fun drawLandscape(canvas: Canvas, w: Float, h: Float) {
            val cx: Float
            val cy: Float
            val holeR: Float

            // Ưu tiên tọa độ phần cứng từ DisplayCutout; dự phòng tọa độ Huawei Nova 5T (1080x2340)
            val rect = cutoutRect
            if (rect != null && rect.width() > 0 && rect.height() > 0) {
                cx = rect.exactCenterX()
                cy = rect.exactCenterY()
                holeR = max(rect.width(), rect.height()) / 2f
            } else {
                holeR = w * 0.0312f * 0.5f
                if (currentRotation == Surface.ROTATION_90) {
                    cx = w * 0.029f
                    cy = h * 0.926f
                } else {
                    cx = w * (1f - 0.029f)
                    cy = h * 0.074f
                }
            }

            val idle = bass < 0.06f && mid < 0.06f && rainMood < 0.05f
            val warmFactor = (1f - rainMood * 1.45f).coerceIn(0f, 1f)

            // Ở chế độ ngang: bỏ mưa và xóa sạch toàn bộ ánh sáng khi ở dạng lofi, chỉ giữ mây đen
            if (warmFactor > 0.04f) {
                val inwardDeg = Math.toDegrees(
                    atan2((-(w * 0.5f - cx)).toDouble(), (h * 0.5f - cy).toDouble())
                ).toFloat()
                for (i in 0 until lightBeams.size) {
                    val lb = lightBeams[i]
                    val env = smoothstep(0f, 0.14f, 1f - lb.life) * lb.life.pow(1.9f)
                    if (env <= 0.01f) continue
                    drawLightBeam(
                        canvas, cx, cy,
                        holeR * (4.2f + 1.6f * lb.power),
                        holeR * (10.5f + 4.5f * lb.power),
                        inwardDeg + lb.skew * 18f,
                        lb.skew * 0.25f,
                        env * 0.72f
                    )
                }

                val sunAng = timeSec * 0.14f
                val sunR = holeR * (if (idle) 1.65f else 2.0f + bass * 0.45f)
                bitmapPaint.alpha = ((if (idle) 0.18f else min(0.56f, 0.30f + bass * 0.22f)) * warmFactor * 255f).toInt().coerceIn(0, 255)
                val sx = cx + cos(sunAng) * holeR * 1.1f
                val sy = cy + sin(sunAng) * holeR * 1.1f
                dstRect.set(sx - sunR, sy - sunR, sx + sunR, sy + sunR)
                canvas.drawBitmap(sunSprite, null, dstRect, bitmapPaint)

                val haloR = holeR * (if (idle) 1.68f else (1.92f + bass * 0.42f))
                bitmapPaint.alpha = ((if (idle) 0.40f else min(0.76f, 0.52f + bass * 0.22f)) * warmFactor * 255f).toInt().coerceIn(0, 255)
                dstRect.set(cx - haloR, cy - haloR, cx + haloR, cy + haloR)
                canvas.drawBitmap(haloSprite, null, dstRect, bitmapPaint)
            }

            val breathe = 1f + sin(timeSec * 1.1f) * (if (idle) 0.02f else 0.042f)
            val ringBR = holeR * (if (idle) 2.86f else (3.24f + bass * 0.58f + mid * 0.22f)) * breathe
            val bAlpha = (if (idle) 0.42f else min(0.72f, 0.50f + bass * 0.20f)) * (1f - rainMood)
            if (bAlpha > 0.02f) {
                bitmapPaint.alpha = (bAlpha * 255f).toInt().coerceIn(0, 255)
                drawRotatedSprite(canvas, cloudRingB, cx, cy, ringBR, rotRingBDeg, bitmapPaint)
            }

            val ringAR = holeR * (if (idle) 2.68f else (3.04f + bass * 0.48f + mid * 0.18f)) * breathe
            val aAlpha = (if (idle) 0.68f else min(0.98f, 0.82f + bass * 0.14f)) * (1f - rainMood)
            if (aAlpha > 0.02f) {
                bitmapPaint.alpha = (aAlpha * 255f).toInt().coerceIn(0, 255)
                drawRotatedSprite(canvas, cloudRingA, cx, cy, ringAR, rotRingADeg, bitmapPaint)
            }

            if (rainMood > 0.04f) {
                bitmapPaint.alpha = (rainMood * 0.68f * 255f).toInt().coerceIn(0, 255)
                drawRotatedSprite(canvas, overcastRing, cx, cy, ringBR, rotRingBDeg, bitmapPaint)
                bitmapPaint.alpha = (rainMood * 0.96f * 255f).toInt().coerceIn(0, 255)
                drawRotatedSprite(canvas, overcastRing, cx, cy, ringAR, rotRingADeg, bitmapPaint)
            }

            for (i in 0 until kicks.size) {
                val k = kicks[i]
                val bFade = exp(-k.age * 2.4f) * k.power
                if (bFade < 0.04f) continue
                val bGrow = 1f - exp(-k.age * 8f)
                val rad = Math.toRadians(k.angleDeg.toDouble()).toFloat()
                val dist = holeR * (1.42f + 0.82f * k.power * bGrow)
                val px = cx + cos(rad) * dist
                val py = cy + sin(rad) * dist
                val pW = holeR * (1.35f + 1.05f * k.power * bGrow)
                val pH = pW * 0.72f

                dstRect.set(px - pW, py - pH, px + pW, py + pH)
                val vAlpha = bFade * 0.90f * (1f - rainMood)
                if (vAlpha > 0.02f) {
                    bitmapPaint.alpha = (vAlpha * 255f).toInt().coerceIn(0, 255)
                    canvas.drawBitmap(vaporVariants[k.variant], null, dstRect, bitmapPaint)
                }
                if (rainMood > 0.04f) {
                    bitmapPaint.alpha = (bFade * rainMood * 0.95f * 255f).toInt().coerceIn(0, 255)
                    canvas.drawBitmap(overcastVariants[k.variant], null, dstRect, bitmapPaint)
                }
                if (warmFactor > 0.04f) {
                    glowPaint.alpha = (bFade * 0.28f * warmFactor * 255f).toInt().coerceIn(0, 255)
                    canvas.drawBitmap(sunSprite, null, dstRect, glowPaint)
                }
            }

            if (warmFactor > 0.04f) {
                for (i in 0 until mistRings.size) {
                    val mr = mistRings[i]
                    val ringR = holeR * (2.60f + mr.rMul * 1.65f)
                    val ringAlpha = (mr.life * mr.life) * 0.28f * warmFactor
                    glowPaint.alpha = (ringAlpha * 255f).toInt().coerceIn(0, 255)
                    drawRotatedSprite(canvas, cloudRingB, cx, cy, ringR, mr.rotDeg, glowPaint)
                }
            }

            bitmapPaint.alpha = 255
        }

        fun releaseResources() {
            renderingActive = false
            loopPosted = false
            removeCallbacks(frameTick)
            vaporVariants.forEach { if (!it.isRecycled) it.recycle() }
            overcastVariants.forEach { if (!it.isRecycled) it.recycle() }
            if (!haloSprite.isRecycled) haloSprite.recycle()
            if (!cloudRingA.isRecycled) cloudRingA.recycle()
            if (!cloudRingB.isRecycled) cloudRingB.recycle()
            if (!overcastRing.isRecycled) overcastRing.recycle()
            if (!sunSprite.isRecycled) sunSprite.recycle()
            if (!beamWarmSprite.isRecycled) beamWarmSprite.recycle()
            if (!raindropSprite.isRecycled) raindropSprite.recycle()
            if (!topMistSprite.isRecycled) topMistSprite.recycle()
        }

        companion object {
            private fun computeRainTarget(
                audioActive: Boolean,
                bass: Float,
                mid: Float,
                treble: Float,
                kickRate: Float
            ): Float {
                if (!audioActive) return 0f
                val energy = bass * 0.45f + mid * 0.40f + treble * 0.15f
                val isCalm = energy in 0.05f..0.48f
                val isWarm = treble < (bass + mid) * 0.32f + 0.06f
                val isSlow = kickRate < 1.45f
                return if (isCalm && isWarm && isSlow) 1f else 0f
            }

            private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
                val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
                return t * t * (3f - 2f * t)
            }

            private fun hash2(ix: Int, iy: Int, seed: Int): Float {
                var h = ix * 374761393 + iy * 668265263 + seed * 1442695041
                h = (h xor (h ushr 13)) * 1274126177
                h = h xor (h ushr 16)
                return (h and 0x7fffffff) / 2147483647f
            }

            private fun valueNoise(x: Float, y: Float, seed: Int): Float {
                val ix = floor(x).toInt()
                val iy = floor(y).toInt()
                val fx = x - ix
                val fy = y - iy
                val ux = fx * fx * (3f - 2f * fx)
                val uy = fy * fy * (3f - 2f * fy)
                val a = hash2(ix, iy, seed)
                val b = hash2(ix + 1, iy, seed)
                val c = hash2(ix, iy + 1, seed)
                val d = hash2(ix + 1, iy + 1, seed)
                return a + (b - a) * ux + (c - a) * uy + (a - b - c + d) * ux * uy
            }

            private fun fbm(x: Float, y: Float, seed: Int): Float {
                var sum = 0f
                var amp = 0.5f
                var freq = 1f
                var norm = 0f
                for (o in 0 until 4) {
                    sum += amp * valueNoise(x * freq, y * freq, seed + o * 31)
                    norm += amp
                    freq *= 2.04f
                    amp *= 0.5f
                }
                return sum / norm
            }

            private fun lerpRgb(
                r0: Int, g0: Int, b0: Int,
                r1: Int, g1: Int, b1: Int,
                r2: Int, g2: Int, b2: Int,
                t: Float,
                alpha: Int
            ): Int {
                val c = t.coerceIn(0f, 1f)
                return if (c < 0.5f) {
                    val k = c * 2f
                    Color.argb(
                        alpha,
                        (r0 + (r1 - r0) * k).toInt(),
                        (g0 + (g1 - g0) * k).toInt(),
                        (b0 + (b1 - b0) * k).toInt()
                    )
                } else {
                    val k = (c - 0.5f) * 2f
                    Color.argb(
                        alpha,
                        (r1 + (r2 - r1) * k).toInt(),
                        (g1 + (g2 - g1) * k).toInt(),
                        (b1 + (b2 - b1) * k).toInt()
                    )
                }
            }

            private fun createTopMistBitmap(): Bitmap {
                val w = 4
                val h = 64
                val pixels = IntArray(w * h)
                for (y in 0 until h) {
                    val ny = y / (h - 1f)
                    val r: Int
                    val g: Int
                    val b: Int
                    val af: Float
                    if (ny < 0.55f) {
                        val t = ny / 0.55f
                        r = (252 + (216 - 252) * t).toInt()
                        g = (244 + (220 - 244) * t).toInt()
                        b = (232 + (244 - 232) * t).toInt()
                        af = 1f + (0.36f - 1f) * t
                    } else {
                        val t = (ny - 0.55f) / 0.45f
                        r = 216
                        g = 220
                        b = 244
                        af = 0.36f * (1f - t)
                    }
                    val argb = Color.argb((af * 255f).toInt().coerceIn(0, 255), r, g, b)
                    val rowOffset = y * w
                    for (x in 0 until w) pixels[rowOffset + x] = argb
                }
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.setPixels(pixels, 0, w, 0, 0, w, h)
                return bmp
            }

            private fun createHaloBitmap(): Bitmap {
                val size = 128
                val pixels = IntArray(size * size)
                val half = size * 0.5f
                for (y in 0 until size) {
                    val ny = (y + 0.5f - half) / half
                    val rowOffset = y * size
                    for (x in 0 until size) {
                        val nx = (x + 0.5f - half) / half
                        val r = sqrt(nx * nx + ny * ny)
                        if (r >= 1f) continue
                        val inner = smoothstep(0.32f, 0.56f, r)
                        val outer = 1f - smoothstep(0.56f, 1f, r)
                        val a = (inner * outer.pow(1.4f) * 0.85f * 255f).toInt().coerceIn(0, 255)
                        if (a == 0) continue
                        pixels[rowOffset + x] = Color.argb(a, 240, 246, 255)
                    }
                }
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                bmp.setPixels(pixels, 0, size, 0, 0, size, size)
                return bmp
            }

            private fun createLightBeamBitmap(
                rTop: Int, gTop: Int, bTop: Int,
                rBot: Int, gBot: Int, bBot: Int,
                maxAlpha: Float
            ): Bitmap {
                val w = 96
                val h = 192
                val pixels = IntArray(w * h)
                for (y in 0 until h) {
                    val ny = y / (h - 1f)
                    val halfSpan = 0.18f + ny * 0.30f
                    val along = smoothstep(0f, 0.08f, ny) * (1f - ny).pow(2.05f) * (0.4f + 0.6f * exp(-ny * 2.2f))
                    val edgeBlur = 0.18f + ny * 0.58f
                    val rowOffset = y * w
                    for (x in 0 until w) {
                        val u = (x / (w - 1f) - 0.5f) / halfSpan
                        val absU = abs(u)
                        if (absU >= 1f) continue
                        val cross = (1f - smoothstep(1f - edgeBlur, 1f, absU)) * (0.72f + 0.28f * (1f - absU * absU))
                        val a = (along * cross * maxAlpha * 255f).toInt().coerceIn(0, 255)
                        if (a == 0) continue
                        val rC = (rTop + (rBot - rTop) * ny).toInt().coerceIn(0, 255)
                        val gC = (gTop + (gBot - gTop) * ny).toInt().coerceIn(0, 255)
                        val bC = (bTop + (bBot - bTop) * ny).toInt().coerceIn(0, 255)
                        pixels[rowOffset + x] = Color.argb(a, rC, gC, bC)
                    }
                }
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.setPixels(pixels, 0, w, 0, 0, w, h)
                return bmp
            }

            private fun createCloudRingBitmap(size: Int, seed: Int, isOvercast: Boolean): Bitmap {
                val pixels = IntArray(size * size)
                val half = size * 0.5f
                for (y in 0 until size) {
                    val ny = (y + 0.5f - half) / half
                    val rowOffset = y * size
                    for (x in 0 until size) {
                        val nx = (x + 0.5f - half) / half
                        val r = sqrt(nx * nx + ny * ny)
                        if (r <= 0.27f || r >= 0.99f) continue

                        val nOuter = fbm(nx * 2.6f + 4.1f, ny * 2.6f + 4.1f, seed)
                        val nDetail = fbm(nx * 5.2f + 11.3f, ny * 5.2f + 11.3f, seed + 17)
                        val inner = smoothstep(0.28f, 0.44f, r)
                        val outerReach = 0.66f + nOuter * 0.30f + (nDetail - 0.5f) * 0.14f
                        val outer = 1f - smoothstep(outerReach - 0.24f, outerReach, r)
                        val edgeClip = 1f - smoothstep(0.91f, 0.99f, r)
                        val density = smoothstep(0.10f, 0.66f, inner * outer * (0.72f + nDetail * 0.58f)) * edgeClip
                        val a = (density * (if (isOvercast) 0.94f else 0.88f) * 255f).toInt().coerceIn(0, 255)
                        if (a == 0) continue

                        val nLit = fbm(nx * 2.6f + 3.92f, ny * 2.6f + 3.86f, seed)
                        val lit = (0.38f + smoothstep(0.35f, 0.72f, r) * 0.28f - ny * 0.20f + (nOuter - nLit) * 1.9f).coerceIn(0f, 1f)
                        pixels[rowOffset + x] = if (isOvercast) {
                            lerpRgb(18, 22, 30, 46, 54, 70, 88, 98, 120, lit, a)
                        } else {
                            lerpRgb(118, 134, 166, 218, 226, 240, 255, 251, 242, lit, a)
                        }
                    }
                }
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                bmp.setPixels(pixels, 0, size, 0, 0, size, size)
                return bmp
            }

            private fun createCloudBitmap(width: Int, height: Int, seed: Int, isOvercast: Boolean): Bitmap {
                val pixels = IntArray(width * height)
                for (y in 0 until height) {
                    val ny = (y + 0.5f) / height * 2f - 1f
                    val borderY = 1f - smoothstep(0.82f, 1f, abs(ny))
                    val rowOffset = y * width
                    for (x in 0 until width) {
                        val nx = (x + 0.5f) / width * 2f - 1f
                        val border = borderY * (1f - smoothstep(0.84f, 1f, abs(nx)))
                        if (border <= 0.001f) continue

                        val d0 = hypot(nx / 0.92f, (ny + 0.04f) / 0.86f)
                        val d1 = hypot((nx + 0.36f) / 0.56f, (ny - 0.14f) / 0.62f)
                        val d2 = hypot((nx - 0.38f) / 0.52f, (ny - 0.12f) / 0.58f)
                        val env = max(
                            1f - smoothstep(0.28f, 1f, d0),
                            max(1f - smoothstep(0.25f, 1f, d1), 1f - smoothstep(0.25f, 1f, d2)) * 0.92f
                        )
                        if (env <= 0.001f) continue

                        val n = fbm(nx * 2.2f + 3.7f, ny * 2.2f + 1.9f, seed)
                        val nDetail = fbm(nx * 4.5f + 8.1f, ny * 4.5f + 5.3f, seed + 19)
                        val nMix = n * 0.72f + nDetail * 0.28f
                        val raw = env + (nMix - 0.48f) * 0.76f * smoothstep(0.02f, 0.45f, env)
                        val density = smoothstep(0.22f, 0.68f, raw) * border
                        val a = (density * (if (isOvercast) 0.94f else 0.88f) * 255f).toInt().coerceIn(0, 255)
                        if (a == 0) continue

                        val nLit = fbm(nx * 2.2f + 3.55f, ny * 2.2f + 1.56f, seed)
                        val lit = ((0.58f - ny * 0.46f) + (n - nLit) * 1.85f).coerceIn(0f, 1f)
                        pixels[rowOffset + x] = if (isOvercast) {
                            lerpRgb(18, 22, 30, 46, 54, 70, 88, 98, 120, lit, a)
                        } else {
                            lerpRgb(118, 134, 166, 218, 226, 240, 255, 251, 242, lit, a)
                        }
                    }
                }
                val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bmp.setPixels(pixels, 0, width, 0, 0, width, height)
                return bmp
            }

            private fun createRaindropBitmap(): Bitmap {
                val w = 24
                val h = 96
                val pixels = IntArray(w * h)
                val midX = (w - 1) * 0.5f
                val headRx = 5.2f
                val headRy = 7.2f
                val headCy = h - 10.5f
                val tailTop = 4f
                for (y in 0 until h) {
                    val t = ((y - tailTop) / (headCy - tailTop)).coerceIn(0f, 1f)
                    val halfW = 0.65f + (headRx - 0.65f) * t.pow(1.55f)
                    val tailAlong = smoothstep(0f, 0.82f, t) * (0.12f + 0.88f * t)
                    val dy = (y - headCy) / headRy
                    val rowOffset = y * w
                    for (x in 0 until w) {
                        var tailA = 0f
                        if (y in 4..86) {
                            val distX = abs(x - midX)
                            if (distX < halfW) {
                                tailA = (1f - smoothstep(0.32f, 1f, distX / halfW)) * tailAlong * 0.52f
                            }
                        }
                        var headA = 0f
                        var bright = 0.25f * t
                        val dx = (x - midX) / headRx
                        val d = hypot(dx, dy)
                        if (d < 1f) {
                            val edge = 1f - smoothstep(0.70f, 1f, d)
                            val rim = smoothstep(0.35f, 0.90f, d) * (0.45f + 0.55f * max(0f, dy + 0.35f))
                            val spec = max(0f, 1f - hypot((dx + 0.28f) / 0.34f, (dy + 0.25f) / 0.30f))
                            val caustic = max(0f, 1f - hypot((dx - 0.08f) / 0.58f, (dy - 0.42f) / 0.36f)) * 0.45f
                            headA = edge * min(1f, 0.28f + rim * 0.62f + caustic * 0.45f + spec * 0.92f)
                            bright = max(bright, min(1f, rim * 0.42f + caustic * 0.65f + spec * 1.15f))
                        }
                        val a = (max(tailA, headA) * 255f).toInt().coerceIn(0, 255)
                        if (a == 0) continue
                        val rC = (142 + (232 - 142) * bright).toInt().coerceIn(0, 255)
                        val gC = (174 + (242 - 174) * bright).toInt().coerceIn(0, 255)
                        val bC = (212 + (255 - 212) * bright).toInt().coerceIn(0, 255)
                        pixels[rowOffset + x] = Color.argb(a, rC, gC, bC)
                    }
                }
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.setPixels(pixels, 0, w, 0, 0, w, h)
                return bmp
            }

            private fun createSoftGlowBitmap(r: Int, g: Int, b: Int, alpha: Float): Bitmap {
                val size = 128
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
                val a0 = (alpha * 255f).toInt().coerceIn(0, 255)
                p.shader = RadialGradient(
                    size / 2f, size / 2f, size / 2f,
                    intArrayOf(
                        Color.argb(a0, r, g, b),
                        Color.argb((a0 * 0.45f).toInt(), r, g, b),
                        Color.argb(0, r, g, b)
                    ),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(size / 2f, size / 2f, size / 2f, p)
                return bmp
            }
        }
    }
}
