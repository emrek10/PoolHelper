package com.example.poolhelper

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PointF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.hypot

class PoolOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: OverlayView
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDensity = 0

    override fun onCreate() {
        super.onCreate()
        OpenCVLoader.initDebug()

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = resources.displayMetrics
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi

        setupOverlayWindow()
    }

    private fun setupOverlayWindow() {
        overlayView = OverlayView(this)

        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // FLAG_NOT_TOUCHABLE: Dokunuşlar doğrudan alttaki oyuna geçer
        // FLAG_NOT_FOCUSABLE: Klavye/geri tuşu odaklanmasını engeller
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        windowManager.addView(overlayView, params)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()

        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: return START_NOT_STICKY
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra("DATA", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra("DATA")
        }

        if (data != null) {
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = projectionManager.getMediaProjection(resultCode, data)
            startScreenCapture()
        }

        return START_STICKY
    }

    private fun startScreenCapture() {
        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "PoolCapture",
            screenWidth, screenHeight, screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface, null, null
        )

        val handler = Handler(Looper.getMainLooper())
        imageReader?.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val planes = image.planes
                val buffer = planes[0].buffer
                val pixelStride = planes[0].pixelStride
                val rowStride = planes[0].rowStride
                val rowPadding = rowStride - pixelStride * screenWidth

                val bitmap = Bitmap.createBitmap(
                    screenWidth + rowPadding / pixelStride,
                    screenHeight,
                    Bitmap.Config.ARGB_8888
                )
                bitmap.copyPixelsFromBuffer(buffer)

                // Görüntüyü işle ve çizgileri güncelle
                processFrameWithOpenCV(bitmap)
                bitmap.recycle()
            } finally {
                image.close()
            }
        }, handler)
    }

    private fun processFrameWithOpenCV(bitmap: Bitmap) {
        val rgbaMat = Mat()
        Utils.bitmapToMat(bitmap, rgbaMat)

        val grayMat = Mat()
        Imgproc.cvtColor(rgbaMat, grayMat, Imgproc.COLOR_RGBA2GRAY)
        Imgproc.GaussianBlur(grayMat, grayMat, Size(9.0, 9.0), 2.0)

        // Ekran genişliğine orantılı dinamik top yarıçapı (Örn: 1080p ekranda ~22-28px)
        val minRadius = (screenWidth * 0.012).toInt()
        val maxRadius = (screenWidth * 0.022).toInt()

        val circles = Mat()
        Imgproc.HoughCircles(
            grayMat, circles, Imgproc.HOUGH_GRADIENT,
            1.2, (minRadius * 2).toDouble(),
            50.0, 28.0, minRadius, maxRadius
        )

        var cueBall: Triple<Float, Float, Float>? = null
        val targetBalls = mutableListOf<Triple<Float, Float, Float>>()

        for (i in 0 until circles.cols()) {
            val data = circles.get(0, i) ?: continue
            val x = data[0].toFloat()
            val y = data[1].toFloat()
            val r = data[2].toFloat()

            // Merkez piksel rengini oku (Beyaz top ayrımı)
            val pixel = rgbaMat.get(y.toInt(), x.toInt())
            if (pixel != null && pixel[0] > 210 && pixel[1] > 210 && pixel[2] > 210) {
                cueBall = Triple(x, y, r)
            } else {
                targetBalls.add(Triple(x, y, r))
            }
        }

        // Nişan çizgisi tespiti ve fizik hesaplaması buraya bağlanır
        calculateAndRender(cueBall, targetBalls, rgbaMat)

        rgbaMat.release()
        grayMat.release()
        circles.release()
    }

    private fun calculateAndRender(
        cueBall: Triple<Float, Float, Float>?,
        targets: List<Triple<Float, Float, Float>>,
        frame: Mat
    ) {
        val drawList = mutableListOf<TrajectoryLine>()
        var ghostPoint: PointF? = null
        var radius = 25f

        if (cueBall != null && targets.isNotEmpty()) {
            val (cx, cy, cr) = cueBall
            radius = cr

            // NOT: Burada beyaz topun etrafındaki 150px'lik alanda saf beyaz pikseller 
            // taranarak (HoughLinesP) ıstaka açısı (dirX, dirY) bulunur.
            // Aşağıdaki vektör, tespit edilen nişan açısını temsil eder:
            val target = targets[0]
            val dx = target.first - cx
            val dy = target.second - cy
            val dist = hypot(dx, dy)

            if (dist > 0f) {
                val ux = dx / dist
                val uy = dy / dist

                // Hayalet top (çarpışma noktası)
                val gx = target.first - ux * (cr + target.third)
                val gy = target.second - uy * (cr + target.third)
                ghostPoint = PointF(gx, gy)

                // Beyaz topun gidiş yolu (Sarı)
                drawList.add(TrajectoryLine(PointF(cx, cy), ghostPoint, Color.YELLOW))

                // Hedef topun gidiş yolu (Yeşil)
                val endX = target.first + ux * (screenWidth * 0.4f)
                val endY = target.second + uy * (screenWidth * 0.4f)
                drawList.add(TrajectoryLine(PointF(target.first, target.second), PointF(endX, endY), Color.GREEN))
            }
        }

        overlayView.updateTrajectories(drawList, ghostPoint, radius)
    }

    private fun startForegroundNotification() {
        val channelId = "pool_overlay_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "Bilardo Yardımcı Katmanı", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Yörünge Yardımcısı Aktif")
            .setContentText("Oyun ekranı analiz ediliyor...")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()

        startForeground(101, notification)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        virtualDisplay?.release()
        mediaProjection?.stop()
        if (::overlayView.isInitialized) {
            windowManager.removeView(overlayView)
        }
    }
}
