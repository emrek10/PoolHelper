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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class PoolOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: OverlayView
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDensity = 0
    private var lastProcessTime = 0L

    override fun onCreate() {
        super.onCreate()
        OpenCVLoader.initDebug()

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = resources.displayMetrics
        // Her zaman yatay (landscape) boyutları baz al
        screenWidth = max(metrics.widthPixels, metrics.heightPixels)
        screenHeight = min(metrics.widthPixels, metrics.heightPixels)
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
                // İşlemciyi yormamak için saniyede ~15 kare analiz et
                val now = System.currentTimeMillis()
                if (now - lastProcessTime < 65) return@setOnImageAvailableListener
                lastProcessTime = now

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

        val w = rgbaMat.cols()
        val h = rgbaMat.rows()

        // 8 Ball Pool masa iç alanı (yaklaşık oranlar)
        val tableLeft = (w * 0.12).toInt()
        val tableTop = (h * 0.21).toInt()
        val tableRight = (w * 0.88).toInt()
        val tableBottom = (h * 0.88).toInt()
        val tableRect = Rect(tableLeft, tableTop, tableRight - tableLeft, tableBottom - tableTop)

        val tableMat = Mat(rgbaMat, tableRect)
        val grayMat = Mat()
        Imgproc.cvtColor(tableMat, grayMat, Imgproc.COLOR_RGBA2GRAY)
        Imgproc.GaussianBlur(grayMat, grayMat, Size(7.0, 7.0), 1.5)

        val minRadius = (w * 0.011).toInt().coerceAtLeast(8)
        val maxRadius = (w * 0.020).toInt().coerceAtLeast(16)

        val circles = Mat()
        Imgproc.HoughCircles(
            grayMat, circles, Imgproc.HOUGH_GRADIENT,
            1.2, (minRadius * 2).toDouble(),
            60.0, 26.0, minRadius, maxRadius
        )

        var cueBall: Triple<Float, Float, Float>? = null
        val targetBalls = mutableListOf<Triple<Float, Float, Float>>()

        for (i in 0 until circles.cols()) {
            val data = circles.get(0, i) ?: continue
            val lx = data[0].toInt()
            val ly = data[1].toInt()
            val r = data[2].toFloat()

            if (lx < 0 || ly < 0 || lx >= tableMat.cols() || ly >= tableMat.rows()) continue

            val gx = (lx + tableLeft).toFloat()
            val gy = (ly + tableTop).toFloat()

            val pixel = tableMat.get(ly, lx)
            if (pixel != null && pixel[0] > 220 && pixel[1] > 220 && pixel[2] > 220) {
                cueBall = Triple(gx, gy, r)
            } else {
                targetBalls.add(Triple(gx, gy, r))
            }
        }

        // Beyaz top yoksa ekranı temizle (Ana ekranda veya menüde çizim yapmaz)
        if (cueBall == null) {
            overlayView.updateTrajectories(emptyList(), null, 20f)
        } else {
            val aimDir = detectAimDirection(rgbaMat, cueBall)
            if (aimDir == null) {
                // Nişan çizgisi yoksa ekranı temizle
                overlayView.updateTrajectories(emptyList(), null, cueBall.third)
            } else {
                calculateAndRender(
                    cueBall, aimDir, targetBalls,
                    tableLeft.toFloat(), tableTop.toFloat(),
                    tableRight.toFloat(), tableBottom.toFloat()
                )
            }
        }

        rgbaMat.release()
        tableMat.release()
        grayMat.release()
        circles.release()
    }

    /**
     * Beyaz topun etrafındaki saf beyaz nişan çizgisini (HoughLinesP) bularak birim yön vektörünü döndürür.
     */
    private fun detectAimDirection(rgbaMat: Mat, cueBall: Triple<Float, Float, Float>): PointF? {
        val (cx, cy, cr) = cueBall
        val searchBox = (cr * 7).toInt()

        val x1 = (cx - searchBox).toInt().coerceIn(0, rgbaMat.cols() - 1)
        val y1 = (cy - searchBox).toInt().coerceIn(0, rgbaMat.rows() - 1)
        val x2 = (cx + searchBox).toInt().coerceIn(x1 + 1, rgbaMat.cols())
        val y2 = (cy + searchBox).toInt().coerceIn(y1 + 1, rgbaMat.rows())

        val roi = Mat(rgbaMat, Rect(x1, y1, x2 - x1, y2 - y1))
        val whiteMask = Mat()
        // Sadece saf beyaz pikselleri yakala (oyunun nişan çizgisi)
        Core.inRange(roi, Scalar(235.0, 235.0, 235.0, 0.0), Scalar(255.0, 255.0, 255.0, 255.0), whiteMask)

        // Beyaz topun kendi gövdesini maskeden sil ki sadece dışarı çıkan çizgi kalsın
        val localCx = cx - x1
        val localCy = cy - y1
        Imgproc.circle(whiteMask, Point(localCx.toDouble(), localCy.toDouble()), (cr * 1.4).toInt(), Scalar(0.0), -1)

        val lines = Mat()
        Imgproc.HoughLinesP(whiteMask, lines, 1.0, Math.PI / 180.0, 15, (cr * 1.5).toDouble(), 8.0)

        var bestDir: PointF? = null
        var bestScore = 0.0

        for (i in 0 until lines.rows()) {
            val l = lines.get(i, 0) ?: continue
            val lx1 = l[0]
            val ly1 = l[1]
            val lx2 = l[2]
            val ly2 = l[3]

            val len = hypot(lx2 - lx1, ly2 - ly1)
            val d1 = hypot(lx1 - localCx, ly1 - localCy)
            val d2 = hypot(lx2 - localCx, ly2 - localCy)

            // Çizginin bir ucu beyaz topa yakın olmalı
            if (min(d1, d2) > cr * 3.5) continue

            if (len > bestScore) {
                bestScore = len
                // Beyaz toptan dışarı doğru olan yönü seç
                val dx = if (d1 < d2) (lx2 - lx1) else (lx1 - lx2)
                val dy = if (d1 < d2) (ly2 - ly1) else (ly1 - ly2)
                val norm = hypot(dx, dy)
                if (norm > 0) {
                    bestDir = PointF((dx / norm).toFloat(), (dy / norm).toFloat())
                }
            }
        }

        roi.release()
        whiteMask.release()
        lines.release()
        return bestDir
    }

    private fun calculateAndRender(
        cueBall: Triple<Float, Float, Float>,
        dir: PointF,
        targets: List<Triple<Float, Float, Float>>,
        tLeft: Float, tTop: Float, tRight: Float, tBottom: Float
    ) {
        val (cx, cy, cr) = cueBall
        val drawList = mutableListOf<TrajectoryLine>()

        // 1. Işın boyunca en yakın hedef top çarpışmasını bul (Ray-Circle Intersection)
        var closestT = Float.MAX_VALUE
        var hitBall: Triple<Float, Float, Float>? = null

        for (ball in targets) {
            val (tx, ty, tr) = ball
            val fx = tx - cx
            val fy = ty - cy
            val proj = fx * dir.x + fy * dir.y
            if (proj <= 0f) continue // Top arkada kalıyor

            val perpSq = (fx * fx + fy * fy) - (proj * proj)
            val combinedR = cr + tr
            if (perpSq < combinedR * combinedR) {
                val distToHit = proj - sqrt(combinedR * combinedR - perpSq)
                if (distToHit > 0f && distToHit < closestT) {
                    closestT = distToHit
                    hitBall = ball
                }
            }
        }

        // 2. Masa bantlarına olan mesafeyi hesapla
        val wallTLeft = if (dir.x < 0) (tLeft + cr - cx) / dir.x else Float.MAX_VALUE
        val wallTRight = if (dir.x > 0) (tRight - cr - cx) / dir.x else Float.MAX_VALUE
        val wallTTop = if (dir.y < 0) (tTop + cr - cy) / dir.y else Float.MAX_VALUE
        val wallTBottom = if (dir.y > 0) (tBottom - cr - cy) / dir.y else Float.MAX_VALUE

        val minWallT = minOf(wallTLeft, wallTRight, wallTTop, wallTBottom)

        var ghostPoint: PointF? = null

        if (hitBall != null && closestT < minWallT) {
            // Hedef topa çarpıyor
            val gx = cx + dir.x * closestT
            val gy = cy + dir.y * closestT
            ghostPoint = PointF(gx, gy)

            // Beyaz topun gidiş yolu (Sarı)
            drawList.add(TrajectoryLine(PointF(cx, cy), ghostPoint, Color.YELLOW))

            // Hedef topun gideceği yön (Yeşil)
            val hdx = hitBall.first - gx
            val hdy = hitBall.second - gy
            val hDist = hypot(hdx, hdy)
            if (hDist > 0f) {
                val ux = hdx / hDist
                val uy = hdy / hDist
                val endX = hitBall.first + ux * (screenWidth * 0.45f)
                val endY = hitBall.second + uy * (screenWidth * 0.45f)
                drawList.add(TrajectoryLine(PointF(hitBall.first, hitBall.second), PointF(endX, endY), Color.GREEN))
            }
        } else if (minWallT < Float.MAX_VALUE) {
            // Boş bant sekmesi (Bank shot)
            val wx = cx + dir.x * minWallT
            val wy = cy + dir.y * minWallT
            drawList.add(TrajectoryLine(PointF(cx, cy), PointF(wx, wy), Color.YELLOW))

            // Yansıma vektörü
            val rx = if (minWallT == wallTLeft || minWallT == wallTRight) -dir.x else dir.x
            val ry = if (minWallT == wallTTop || minWallT == wallTBottom) -dir.y else dir.y

            val bounceEndX = (wx + rx * (screenWidth * 0.35f)).coerceIn(tLeft, tRight)
            val bounceEndY = (wy + ry * (screenWidth * 0.35f)).coerceIn(tTop, tBottom)
            drawList.add(TrajectoryLine(PointF(wx, wy), PointF(bounceEndX, bounceEndY), Color.GREEN))
        }

        overlayView.updateTrajectories(drawList, ghostPoint, cr)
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
