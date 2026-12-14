package com.example.poolhelper

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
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
    private var controlBar: LinearLayout? = null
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            screenWidth = max(bounds.width(), bounds.height())
            screenHeight = min(bounds.width(), bounds.height())
        } else {
            val metrics = resources.displayMetrics
            screenWidth = max(metrics.widthPixels, metrics.heightPixels)
            screenHeight = min(metrics.widthPixels, metrics.heightPixels)
        }
        screenDensity = resources.displayMetrics.densityDpi

        setupOverlayWindow()
        setupFloatingControlBar()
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

    private fun setupFloatingControlBar() {
        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.argb(160, 20, 20, 20))
            setPadding(8, 4, 8, 4)
        }

        fun createMiniBtn(label: String, onClick: (Button) -> Unit): Button {
            return Button(this).apply {
                text = label
                textSize = 11f
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.TRANSPARENT)
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setPadding(16, 8, 16, 8)
                setOnClickListener { onClick(this) }
            }
        }

        val toggleBtn = createMiniBtn("GİZLE") { btn ->
            overlayView.isOverlayVisible = !overlayView.isOverlayVisible
            btn.text = if (overlayView.isOverlayVisible) "GİZLE" else "AÇ"
            overlayView.postInvalidate()
        }

        val boxBtn = createMiniBtn("KUTU") { btn ->
            overlayView.showCalibrationBox = !overlayView.showCalibrationBox
            btn.setTextColor(if (overlayView.showCalibrationBox) Color.RED else Color.WHITE)
            overlayView.postInvalidate()
        }

        val closeBtn = createMiniBtn("X") {
            stopSelf()
        }.apply { setTextColor(Color.parseColor("#FF5555")) }

        bar.addView(toggleBtn)
        bar.addView(boxBtn)
        bar.addView(closeBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = 20
        }

        controlBar = bar
        windowManager.addView(bar, params)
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
        val handler = Handler(Looper.getMainLooper())

        // Android 14+ / 17 için ZORUNLU: Callback kaydedilmezse yayın başladığı anda çöker
        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, handler)

        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "PoolCapture",
            screenWidth, screenHeight, screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface, null, handler
        )

        imageReader?.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastProcessTime < 65 || !overlayView.isOverlayVisible) return@setOnImageAvailableListener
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

        val tableLeft = (w * 0.19).toInt()
        val tableTop = (h * 0.26).toInt()
        val tableRight = (w * 0.82).toInt()
        val tableBottom = (h * 0.89).toInt()
        val boundsRectF = RectF(tableLeft.toFloat(), tableTop.toFloat(), tableRight.toFloat(), tableBottom.toFloat())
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

        if (cueBall == null) {
            overlayView.updateTrajectories(emptyList(), null, 20f, null, boundsRectF)
        } else {
            val aimDir = detectAimDirection(rgbaMat, cueBall)
            if (aimDir == null) {
                overlayView.updateTrajectories(emptyList(), null, cueBall.third, null, boundsRectF)
            } else {
                calculateAndRender(cueBall, aimDir, targetBalls, boundsRectF)
            }
        }

        rgbaMat.release()
        tableMat.release()
        grayMat.release()
        circles.release()
    }

    private fun detectAimDirection(rgbaMat: Mat, cueBall: Triple<Float, Float, Float>): PointF? {
        val (cx, cy, cr) = cueBall
        val searchBox = (cr * 7).toInt()

        val x1 = (cx - searchBox).toInt().coerceIn(0, rgbaMat.cols() - 1)
        val y1 = (cy - searchBox).toInt().coerceIn(0, rgbaMat.rows() - 1)
        val x2 = (cx + searchBox).toInt().coerceIn(x1 + 1, rgbaMat.cols())
        val y2 = (cy + searchBox).toInt().coerceIn(y1 + 1, rgbaMat.rows())

        val roi = Mat(rgbaMat, Rect(x1, y1, x2 - x1, y2 - y1))
        val whiteMask = Mat()
        Core.inRange(roi, Scalar(235.0, 235.0, 235.0, 0.0), Scalar(255.0, 255.0, 255.0, 255.0), whiteMask)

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

            if (min(d1, d2) > cr * 3.5) continue

            if (len > bestScore) {
                bestScore = len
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
        initialDir: PointF,
        targets: List<Triple<Float, Float, Float>>,
        bounds: RectF
    ) {
        val cr = cueBall.third
        val drawList = mutableListOf<TrajectoryLine>()
        var ghostPoint: PointF? = null
        var pocketHit: PointF? = null

        // Masadaki 6 deliğin koordinatları
        val midX = (bounds.left + bounds.right) / 2f
        val pockets = listOf(
            PointF(bounds.left, bounds.top),
            PointF(midX, bounds.top),
            PointF(bounds.right, bounds.top),
            PointF(bounds.left, bounds.bottom),
            PointF(midX, bounds.bottom),
            PointF(bounds.right, bounds.bottom)
        )

        var curX = cueBall.first
        var curY = cueBall.second
        var dirX = initialDir.x
        var dirY = initialDir.y

        // En fazla 2 bant sekmesi hesapla
        for (bounce in 0..2) {
            var closestT = Float.MAX_VALUE
            var hitBall: Triple<Float, Float, Float>? = null

            for (ball in targets) {
                val (tx, ty, tr) = ball
                val fx = tx - curX
                val fy = ty - curY
                val proj = fx * dirX + fy * dirY
                if (proj <= 0f) continue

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

            val wallTLeft = if (dirX < 0) (bounds.left + cr - curX) / dirX else Float.MAX_VALUE
            val wallTRight = if (dirX > 0) (bounds.right - cr - curX) / dirX else Float.MAX_VALUE
            val wallTTop = if (dirY < 0) (bounds.top + cr - curY) / dirY else Float.MAX_VALUE
            val wallTBottom = if (dirY > 0) (bounds.bottom - cr - curY) / dirY else Float.MAX_VALUE
            val minWallT = minOf(wallTLeft, wallTRight, wallTTop, wallTBottom)

            if (hitBall != null && closestT < minWallT) {
                // Hedef topa çarpışma
                val gx = curX + dirX * closestT
                val gy = curY + dirY * closestT
                ghostPoint = PointF(gx, gy)

                drawList.add(TrajectoryLine(PointF(curX, curY), ghostPoint, Color.YELLOW, 6f))

                // Hedef topun gidiş yönü
                val hdx = hitBall.first - gx
                val hdy = hitBall.second - gy
                val hDist = hypot(hdx, hdy)
                if (hDist > 0f) {
                    val ux = hdx / hDist
                    val uy = hdy / hDist

                    // Deliğe giriyor mu kontrol et
                    pocketHit = checkPocketHit(hitBall.first, hitBall.second, ux, uy, pockets, cr * 1.9f)
                    val targetColor = if (pocketHit != null) Color.parseColor("#00FF66") else Color.GREEN
                    val targetWidth = if (pocketHit != null) 9f else 6f

                    val endX = (hitBall.first + ux * (screenWidth * 0.5f)).coerceIn(bounds.left, bounds.right)
                    val endY = (hitBall.second + uy * (screenWidth * 0.5f)).coerceIn(bounds.top, bounds.bottom)
                    drawList.add(TrajectoryLine(PointF(hitBall.first, hitBall.second), PointF(endX, endY), targetColor, targetWidth))

                    // Beyaz topun 90 derece sekme yönü (Faul önleyici kesikli mor çizgi)
                    val dot = dirX * ux + dirY * uy
                    var defX = dirX - dot * ux
                    var defY = dirY - dot * uy
                    val defNorm = hypot(defX, defY)
                    if (defNorm > 0.05f) {
                        defX /= defNorm
                        defY /= defNorm
                        val defEndX = (gx + defX * (screenWidth * 0.22f)).coerceIn(bounds.left, bounds.right)
                        val defEndY = (gy + defY * (screenWidth * 0.22f)).coerceIn(bounds.top, bounds.bottom)
                        drawList.add(TrajectoryLine(ghostPoint, PointF(defEndX, defEndY), Color.MAGENTA, 5f, isDashed = true))
                    }
                }
                break // Topa çarptıktan sonra döngüyü bitir
            } else if (minWallT < Float.MAX_VALUE) {
                // Bant sekmesi
                val wx = curX + dirX * minWallT
                val wy = curY + dirY * minWallT
                val lineColor = if (bounce == 0) Color.YELLOW else Color.parseColor("#FFA500")
                drawList.add(TrajectoryLine(PointF(curX, curY), PointF(wx, wy), lineColor, 5f))

                // Yansıma vektörünü güncelle ve sonraki sekmeye geç
                if (minWallT == wallTLeft || minWallT == wallTRight) dirX = -dirX else dirY = -dirY
                curX = wx
                curY = wy
            } else {
                break
            }
        }

        overlayView.updateTrajectories(drawList, ghostPoint, cr, pocketHit, bounds)
    }

    private fun checkPocketHit(
        startX: Float, startY: Float, ux: Float, uy: Float,
        pockets: List<PointF>, tolerance: Float
    ): PointF? {
        for (p in pockets) {
            val fx = p.x - startX
            val fy = p.y - startY
            val proj = fx * ux + fy * uy
            if (proj <= 0f) continue
            val perpDist = hypot(fx - proj * ux, fy - proj * uy)
            if (perpDist <= tolerance) return p
        }
        return null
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(101, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(101, notification)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        virtualDisplay?.release()
        mediaProjection?.stop()
        if (::overlayView.isInitialized) windowManager.removeView(overlayView)
        controlBar?.let { windowManager.removeView(it) }
    }
}
