package com.vi.edgelight

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.*
import android.media.audiofx.Visualizer
import android.os.Build
import android.os.IBinder
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlin.math.hypot

class EdgeLightService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: EdgeLightView
    private var visualizer: Visualizer? = null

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

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.TRANSLUCENT
        )

        windowManager.addView(overlayView, params)
        updateScreenRotation()
        initVisualizer()
    }

    // Tự động gọi mỗi khi bạn xoay màn hình (vào game, xem phim...)
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateScreenRotation()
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
            .setContentTitle("Đèn viền nhạc đang chạy")
            .setContentText("Dọc: Viền màn hình | Ngang: Vòng camera")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
        startForeground(1, notification)
    }

    private fun initVisualizer() {
        try {
            visualizer = Visualizer(0).apply {
                captureSize = Visualizer.getCaptureSizeRange()[0]
                setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, rate: Int) {}

                    override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, rate: Int) {
                        if (fft == null || fft.size < 8) return
                        val real = fft[2].toDouble()
                        val imag = fft[3].toDouble()
                        val bass = hypot(real, imag).toFloat()
                        overlayView.updateBeat(bass)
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
        visualizer?.enabled = false
        visualizer?.release()
        if (::overlayView.isInitialized) {
            windowManager.removeView(overlayView)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    class EdgeLightView(context: Context) : View(context) {
        private var beatIntensity = 0f
        private var currentRotation = Surface.ROTATION_0
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        // Tọa độ tương đối (pixel) của camera nốt ruồi trên Huawei Nova 5T khi cầm dọc
        // Bạn có thể tăng/giảm nhẹ 2 số này nếu thấy vòng tròn chưa khít hẳn tâm camera
        private val camOffsetX = 95f
        private val camOffsetY = 95f
        private val baseCamRadius = 46f

        fun updateRotation(rotation: Int) {
            currentRotation = rotation
            postInvalidate()
        }

        fun updateBeat(rawBass: Float) {
            val target = (rawBass / 60f).coerceIn(0f, 1f)
            beatIntensity = beatIntensity * 0.65f + target * 0.35f
            postInvalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)

            val drawAlpha = if (beatIntensity < 0.08f) 140 else (beatIntensity * 255).toInt().coerceIn(140, 255)
            val isLandscape = currentRotation == Surface.ROTATION_90 || currentRotation == Surface.ROTATION_270

            if (isLandscape) {
                // === CHẾ ĐỘ NGANG (VÀO GAME): THU GỌN VỀ BAO QUANH CAMERA ===
                val strokeWidth = 8f + beatIntensity * 16f
                paint.strokeWidth = strokeWidth

                val cx: Float
                val cy: Float
                if (currentRotation == Surface.ROTATION_90) {
                    // Xoay ngang sang trái -> camera nằm ở góc dưới trái
                    cx = camOffsetY
                    cy = height - camOffsetX
                } else {
                    // Xoay ngang sang phải -> camera nằm ở góc trên phải
                    cx = width - camOffsetY
                    cy = camOffsetX
                }

                val dynamicRadius = baseCamRadius + beatIntensity * 24f

                val shader = SweepGradient(
                    cx, cy,
                    intArrayOf(
                        Color.argb(drawAlpha, 0, 240, 255),
                        Color.argb(drawAlpha, 180, 0, 255),
                        Color.argb(drawAlpha, 0, 255, 170),
                        Color.argb(drawAlpha, 0, 240, 255)
                    ),
                    null
                )
                paint.shader = shader
                canvas.drawCircle(cx, cy, dynamicRadius, paint)

            } else {
                // === CHẾ ĐỘ DỌC: CHẠY QUANH 4 VIỀN MÀN HÌNH ===
                val strokeWidth = 12f + beatIntensity * 28f
                paint.strokeWidth = strokeWidth

                val shader = LinearGradient(
                    0f, 0f, width.toFloat(), height.toFloat(),
                    intArrayOf(
                        Color.argb(drawAlpha, 0, 240, 255),
                        Color.argb(drawAlpha, 180, 0, 255),
                        Color.argb(drawAlpha, 0, 255, 170)
                    ),
                    null,
                    Shader.TileMode.CLAMP
                )
                paint.shader = shader

                val half = strokeWidth / 2f
                canvas.drawRoundRect(
                    half, half, width - half, height - half,
                    60f, 60f, paint
                )
            }
        }
    }
}
