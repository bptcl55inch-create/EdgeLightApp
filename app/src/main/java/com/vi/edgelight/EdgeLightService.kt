package com.vi.edgelight

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.*
import android.media.audiofx.Visualizer
import android.os.Build
import android.os.IBinder
import android.view.Surface
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlin.math.*

class EdgeLightService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: EdgeLightView
    private lateinit var windowParams: WindowManager.LayoutParams
    private var visualizer: Visualizer? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_ON) {
                try {
                    if (::windowManager.isInitialized && ::overlayView.isInitialized) {
                        windowManager.updateViewLayout(overlayView, windowParams)
                        overlayView.postInvalidate()
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        overlayView = EdgeLightView(this)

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
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON

        windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            // Cho phép lớp phủ tràn sát vào vùng camera nốt ruồi (không bị đẩy lệch khi xoay ngang)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        windowManager.addView(overlayView, windowParams)
        registerReceiver(screenReceiver, IntentFilter(Intent.ACTION_SCREEN_ON))
        updateScreenRotation()
        initVisualizer()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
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
            .setContentText("Dọc: Sóng beat trên đỉnh | Ngang: Beat quanh camera")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
        startForeground(1, notification)
    }

    private fun initVisualizer() {
        try {
            val range = Visualizer.getCaptureSizeRange()
            val desiredSize = min(256, range[1]).coerceAtLeast(range[0])

            visualizer = Visualizer(0).apply {
                captureSize = desiredSize
                setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, rate: Int) {}

                    override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, rate: Int) {
                        if (fft == null || fft.size < 16) return
                        overlayView.updateFft(fft)
                    }
                }, Visualizer.getMaxCaptureRate() / 2, false, true)
                enabled = true
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(this, "Lỗi Visualizer: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {}
        visualizer?.enabled = false
        visualizer?.release()
        if (::overlayView.isInitialized) {
            windowManager.removeView(overlayView)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    class EdgeLightView(context: Context) : View(context) {
        private val numPortraitBars = 24
        private val numCameraRays = 28
        private val smoothBands = FloatArray(numCameraRays)
        private var overallBeat = 0f
        private var currentRotation = Surface.ROTATION_0
        private var cutoutRect: Rect? = null

        private val cloudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        // Thông số chuẩn màn hình Huawei Nova 5T (1080x2340 @ 412 PPI, lỗ camera 4.5mm)
        private val fallbackCamX = 80f
        private val fallbackCamY = 68f
        private val fallbackHoleRadius = 37f

        override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                cutoutRect = insets.displayCutout?.boundingRects?.firstOrNull()
                postInvalidate()
            }
            return super.onApplyWindowInsets(insets)
        }

        fun updateRotation(rotation: Int) {
            currentRotation = rotation
            postInvalidate()
        }

        fun updateFft(fft: ByteArray) {
            val totalBins = fft.size / 2
            var sumEnergy = 0f

            for (i in 0 until numCameraRays) {
                // Phân bổ các dải tần từ trầm (bass) đến cao (treble)
                val binIndex = 1 + (i * min(44, totalBins - 2)) / numCameraRays
                val real = fft[binIndex * 2].toDouble()
                val imag = fft[binIndex * 2 + 1].toDouble()
                val mag = hypot(real, imag).toFloat()

                // Khuếch đại nhẹ dải trung/cao để các cột nhảy đều đẹp mắt
                val boost = 1f + (i.toFloat() / numCameraRays) * 1.4f
                val normalized = ((mag * boost) / 55f).coerceIn(0f, 1f)

                // Nhảy lên nhanh, hạ xuống mượt
                smoothBands[i] = if (normalized > smoothBands[i]) {
                    smoothBands[i] * 0.35f + normalized * 0.65f
                } else {
                    smoothBands[i] * 0.72f + normalized * 0.28f
                }
                sumEnergy += smoothBands[i]
            }

            overallBeat = (sumEnergy / numCameraRays).coerceIn(0f, 1f)
            postInvalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)

            val isLandscape =
                currentRotation == Surface.ROTATION_90 || currentRotation == Surface.ROTATION_270

            if (isLandscape) {
                drawCameraBeatRays(canvas)
            } else {
                drawTopCloudAndEqualizer(canvas)
            }
        }

        private fun drawCameraBeatRays(canvas: Canvas) {
            val cx: Float
            val cy: Float
            val holeR: Float

            val rect = cutoutRect
            if (rect != null && rect.width() > 0 && rect.height() > 0) {
                cx = rect.exactCenterX()
                cy = rect.exactCenterY()
                holeR = max(rect.width(), rect.height()) / 2f
            } else {
                holeR = fallbackHoleRadius
                if (currentRotation == Surface.ROTATION_90) {
                    cx = fallbackCamY
                    cy = height - fallbackCamX
                } else {
                    cx = width - fallbackCamY
                    cy = fallbackCamX
                }
            }

            val innerR = holeR + 7f
            rayPaint.strokeWidth = 5.5f

            for (i in 0 until numCameraRays) {
                val angle = (2.0 * PI * i) / numCameraRays
                val band = smoothBands[i]
                val isIdle = overallBeat < 0.04f

                val rayLen = if (isIdle) 4f else 5f + band * 32f
                val alpha = if (isIdle) 95 else (130 + band * 125).toInt().coerceIn(0, 255)

                // Chuyển sắc mượt quanh camera từ trắng sáng sang tím/xanh neon
                val ratio = i.toFloat() / numCameraRays
                rayPaint.color = when {
                    isIdle -> Color.argb(alpha, 255, 255, 255)
                    ratio < 0.33f -> Color.argb(alpha, 255, 255, 255)
                    ratio < 0.66f -> Color.argb(alpha, 192, 132, 252) // Tím neon
                    else -> Color.argb(alpha, 56, 189, 248) // Xanh cyan
                }

                val cosA = cos(angle).toFloat()
                val sinA = sin(angle).toFloat()
                val startX = cx + cosA * innerR
                val startY = cy + sinA * innerR
                val endX = cx + cosA * (innerR + rayLen)
                val endY = cy + sinA * (innerR + rayLen)

                canvas.drawLine(startX, startY, endX, endY, rayPaint)
            }
        }

        private fun drawTopCloudAndEqualizer(canvas: Canvas) {
            val isIdle = overallBeat < 0.04f

            // 1. Lớp mây trắng mỏng trên cùng màn hình
            val cloudAlpha = if (isIdle) 115 else (135 + overallBeat * 120).toInt().coerceIn(0, 255)
            val cloudHeight = if (isIdle) 22f else 24f + overallBeat * 30f

            cloudPaint.shader = LinearGradient(
                0f, 0f, 0f, cloudHeight,
                intArrayOf(
                    Color.argb(cloudAlpha, 255, 255, 255),
                    Color.argb((cloudAlpha * 0.35f).toInt(), 255, 255, 255),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, width.toFloat(), cloudHeight, cloudPaint)

            if (isIdle) return

            // 2. Các cột beat phân tầng (Equalizer segments) lan từ mép trên xuống khi có nhạc
            val sideMargin = 48f
            val gapX = 10f
            val usableWidth = width - sideMargin * 2f
            val barWidth = ((usableWidth - gapX * (numPortraitBars - 1)) / numPortraitBars).coerceAtLeast(6f)

            val segHeight = 7f
            val segGap = 4f
            val maxSegments = 14

            for (i in 0 until numPortraitBars) {
                // Lấy đối xứng nhẹ từ giữa ra hai bên hoặc trải đều tần số
                val band = smoothBands[i]
                val litSegments = (band * maxSegments).toInt().coerceAtLeast(if (band > 0.06f) 1 else 0)
                val left = sideMargin + i * (barWidth + gapX)

                for (s in 0 until litSegments) {
                    val top = 8f + s * (segHeight + segGap)
                    val bottom = top + segHeight
                    val progress = s.toFloat() / maxSegments
                    val alpha = (235 - progress * 80).toInt().coerceIn(110, 255)

                    // Đỉnh gần mây màu trắng sáng, càng xuống dưới chuyển dần sang tím/hồng neon
                    barPaint.color = when {
                        progress < 0.3f -> Color.argb(alpha, 255, 255, 255)
                        progress < 0.65f -> Color.argb(alpha, 192, 132, 252)
                        else -> Color.argb(alpha, 232, 121, 249)
                    }

                    canvas.drawRoundRect(left, top, left + barWidth, bottom, 3f, 3f, barPaint)
                }
            }
        }
    }
}
