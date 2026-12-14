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
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.app.NotificationCompat
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.atan2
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

    // Otomatik masa algılama durumu
    private var detectedTableBounds: RectF? = null
    private var frameCounter = 0

    // Auto-Play durumu
    private var isAutoPlayEnabled = false
    private var isGestureBusy = false
    private var lastShotTime = 0L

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
            setBackgroundColor(Color.argb(170, 20, 20, 20))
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
                setPadding(14, 8, 14, 8)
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

        val autoBtn = createMiniBtn("OTO") { btn ->
            if (!isAutoPlayEnabled) {
                if (PoolAccessibilityService.instance == null) {
                    Toast.makeText(this, "Önce Erişilebilirlik menüsünden PoolHelper'ı aç", Toast.LENGTH_LONG).show()
                    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                    return@createMiniBtn
                }
                isAutoPlayEnabled = true
                btn.setTextColor(Color.parseColor("#00FF66"))
            } else {
                isAutoPlayEnabled = false
                btn.setTextColor(Color.WHITE)
            }
        }

        val closeBtn = createMiniBtn("X") {
            stopSelf()
        }.apply { setTextColor(Color.parseColor("#FF5555")) }

        bar.addView(toggleBtn)
        bar.addView(boxBtn)
        bar.addView(autoBtn)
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
                if (now - lastProcessTime < 70 || !overlayView.isOverlayVisible) return@setOnImageAvailableListener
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

    /**
     * Masa renginden bağımsız (mavi, yeşil, mor, kırmızı, siyah vb.)
     * ekran ortasındaki baskın çuha rengini öğrenip masa sınırlarını otomatik çıkarır.
     */
    private fun detectTableBoundsAuto(rgbaMat: Mat): RectF? {
        val w = rgbaMat.cols()
        val h = rgbaMat.rows()

        val bgr = Mat()
        val hsv = Mat()
        Imgproc.cvtColor(rgbaMat, bgr, Imgproc.COLOR_RGBA2BGR)
        Imgproc.cvtColor(bgr, hsv, Imgproc.COLOR_BGR2HSV)

        // Ekranın merkezindeki çuha alanından örnek pikseller topla
        val hHist = IntArray(36) // 5'er derecelik 36 dilim (0..180)
        val sSamples = ArrayList<Int>()
        val vSamples = ArrayList<Int>()

        val sx1 = (w * 0.28).toInt()
        val sx2 = (w * 0.72).toInt()
        val sy1 = (h * 0.32).toInt()
        val sy2 = (h * 0.78).toInt()
        val step = max(8, w / 100)

        var y = sy1
        while (y < sy2) {
            var x = sx1
            while (x < sx2) {
                val px = hsv.get(y, x)
                if (px != null) {
                    val hv = px[0].toInt().coerceIn(0, 179)
                    val sv = px[1].toInt()
                    val vv = px[2].toInt()
                    // Saf beyaz parlama veya zifiri karanlığı atla
                    if (!(vv > 235 && sv < 25) && vv > 25) {
                        hHist[hv / 5]++
                        sSamples.add(sv)
                        vSamples.add(vv)
                    }
                }
                x += step
            }
            y += step
        }

        if (sSamples.size < 20) {
            bgr.release()
            hsv.release()
            return null
        }

        // En baskın Hue dilimini bul
        var bestBin = 0
        for (i in hHist.indices) {
            if (hHist[i] > hHist[bestBin]) bestBin = i
        }
        val peakH = bestBin * 5.0 + 2.5

        sSamples.sort()
        vSamples.sort()
        val medS = sSamples[sSamples.size / 2].toDouble()
        val medV = vSamples[vSamples.size / 2].toDouble()

        val sLow = max(0.0, medS - 65.0)
        val sHigh = min(255.0, medS + 65.0)
        val vLow = max(20.0, medV - 75.0)
        val vHigh = min(255.0, medV + 75.0)

        val mask = Mat()
        if (medS < 35.0) {
            // Siyah / gri (düşük doygunluklu) masalar için Hue filtresini serbest bırak
            Core.inRange(hsv, Scalar(0.0, 0.0, vLow), Scalar(180.0, 65.0, vHigh), mask)
        } else if (peakH < 14.0 || peakH > 166.0) {
            // Kırmızı masalar (Hue 0 ve 180 sınırında sarar)
            val m1 = Mat()
            val m2 = Mat()
            Core.inRange(hsv, Scalar(0.0, sLow, vLow), Scalar(15.0, sHigh, vHigh), m1)
            Core.inRange(hsv, Scalar(165.0, sLow, vLow), Scalar(180.0, sHigh, vHigh), m2)
            Core.bitwise_or(m1, m2, mask)
            m1.release()
            m2.release()
        } else {
            Core.inRange(
                hsv,
                Scalar(peakH - 14.0, sLow, vLow),
                Scalar(peakH + 14.0, sHigh, vHigh),
                mask
            )
        }

        // Masa üzerindeki top boşluklarını kapat
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(15.0, 15.0))
        Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, kernel)

        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

        var bestRect: Rect? = null
        var maxArea = 0.0
        for (c in contours) {
            val area = Imgproc.contourArea(c)
            if (area > maxArea) {
                maxArea = area
                bestRect = Imgproc.boundingRect(c)
            }
            c.release()
        }

        bgr.release()
        hsv.release()
        mask.release()
        kernel.release()
        hierarchy.release()

        // Masa oranı ve boyut doğrulaması (en-boy ~1.5 ile 2.4 arası olmalı)
        val r = bestRect ?: return null
        val aspect = r.width.toFloat() / max(1, r.height).toFloat()
        if (r.width < w * 0.45 || r.height < h * 0.40 || aspect < 1.45f || aspect > 2.45f) {
            return null
        }

        return RectF(
            r.x.toFloat(),
            r.y.toFloat(),
            (r.x + r.width).toFloat(),
            (r.y + r.height).toFloat()
        )
    }

    private fun processFrameWithOpenCV(bitmap: Bitmap) {
        val rgbaMat = Mat()
        Utils.bitmapToMat(bitmap, rgbaMat)

        val w = rgbaMat.cols()
        val h = rgbaMat.rows()

        // Her 15 karede bir masa sınırlarını otomatik kalibre et
        frameCounter++
        if (detectedTableBounds == null || frameCounter % 15 == 0) {
            val autoRect = detectTableBoundsAuto(rgbaMat)
            if (autoRect != null) {
                detectedTableBounds = detectedTableBounds?.let { old ->
                    RectF(
                        old.left * 0.7f + autoRect.left * 0.3f,
                        old.top * 0.7f + autoRect.top * 0.3f,
                        old.right * 0.7f + autoRect.right * 0.3f,
                        old.bottom * 0.7f + autoRect.bottom * 0.3f
                    )
                } ?: autoRect
            }
        }

        val boundsRectF = detectedTableBounds ?: RectF(
            w * 0.19f, h * 0.26f, w * 0.82f, h * 0.89f
        )

        val tableLeft = boundsRectF.left.toInt().coerceIn(0, w - 2)
        val tableTop = boundsRectF.top.toInt().coerceIn(0, h - 2)
        val tableRight = boundsRectF.right.toInt().coerceIn(tableLeft + 1, w)
        val tableBottom = boundsRectF.bottom.toInt().coerceIn(tableTop + 1, h)
        val tableRect = Rect(tableLeft, tableTop, tableRight - tableLeft, tableBottom - tableTop)

        val tableMat = Mat(rgbaMat, tableRect)
        val grayMat = Mat()
        Imgproc.cvtColor(tableMat, grayMat, Imgproc.COLOR_RGBA2GRAY)
        Imgproc.GaussianBlur(grayMat, grayMat, Size(7.0, 7.0), 1.5)

        val minRadius = (w * 0.010).toInt().coerceAtLeast(8)
        val maxRadius = (w * 0.019).toInt().coerceAtLeast(16)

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
            overlayView.updateTrajectories(emptyList(), null, 20f, null, boundsRectF, null)
        } else {
            val aimDir = detectAimDirection(rgbaMat, cueBall)
            val bestShot = findBestShot(cueBall, targetBalls, boundsRectF)

            if (aimDir == null) {
                overlayView.updateTrajectories(emptyList(), null, cueBall.third, null, boundsRectF, bestShot)
            } else {
                calculateAndRender(cueBall, aimDir, targetBalls, boundsRectF, bestShot)

                // Auto-Play açıksa ve uygun vuruş varsa otomatik nişan alıp vur
                if (isAutoPlayEnabled && bestShot != null) {
                    runAutoPlayStep(cueBall, aimDir, bestShot)
                }
            }
        }

        rgbaMat.release()
        tableMat.release()
        grayMat.release()
        circles.release()
    }

    /**
     * Masadaki tüm toplar ve 6 delik arasında yolu engelsiz ve açısı en temiz vuruşu bulur.
     */
    private fun findBestShot(
        cueBall: Triple<Float, Float, Float>,
        targets: List<Triple<Float, Float, Float>>,
        bounds: RectF
    ): BestShotVisual? {
        if (targets.isEmpty()) return null
        val (cx, cy, cr) = cueBall
        val midX = (bounds.left + bounds.right) / 2f
        val pockets = listOf(
            PointF(bounds.left, bounds.top),
            PointF(midX, bounds.top),
            PointF(bounds.right, bounds.top),
            PointF(bounds.left, bounds.bottom),
            PointF(midX, bounds.bottom),
            PointF(bounds.right, bounds.bottom)
        )

        var bestScore = Float.NEGATIVE_INFINITY
        var bestVisual: BestShotVisual? = null

        for (target in targets) {
            val (tx, ty, tr) = target
            for (pocket in pockets) {
                val pDx = pocket.x - tx
                val pDy = pocket.y - ty
                val pDist = hypot(pDx, pDy)
                if (pDist < tr) continue
                val pUx = pDx / pDist
                val pUy = pDy / pDist

                // Hayalet top (beyaz topun çarpması gereken nokta)
                val gx = tx - pUx * (cr + tr)
                val gy = ty - pUy * (cr + tr)

                // Masa dışına taşıyorsa geç
                if (gx < bounds.left || gx > bounds.right || gy < bounds.top || gy > bounds.bottom) continue

                val cDx = gx - cx
                val cDy = gy - cy
                val cDist = hypot(cDx, cDy)
                if (cDist < 1f) continue
                val cUx = cDx / cDist
                val cUy = cDy / cDist

                // Kesme açısı kontrolü (1.0 = dümdüz, 0.35 altı çok keskin/imkansız)
                val alignment = cUx * pUx + cUy * pUy
                if (alignment < 0.35f) continue

                // Yol üzerinde başka engel top var mı?
                if (!isPathClear(cx, cy, gx, gy, cr + tr * 0.9f, targets, target)) continue
                if (!isPathClear(tx, ty, pocket.x, pocket.y, tr * 1.9f, targets, target)) continue

                val score = alignment * 120f - (cDist + pDist) * 0.04f
                if (score > bestScore) {
                    bestScore = score
                    bestVisual = BestShotVisual(PointF(cx, cy), PointF(gx, gy), PointF(tx, ty), pocket)
                }
            }
        }
        return bestVisual
    }

    private fun isPathClear(
        x1: Float, y1: Float, x2: Float, y2: Float,
        minClearance: Float,
        allTargets: List<Triple<Float, Float, Float>>,
        ignoreBall: Triple<Float, Float, Float>
    ): Boolean {
        val dx = x2 - x1
        val dy = y2 - y1
        val lenSq = dx * dx + dy * dy
        if (lenSq < 1f) return true

        for (b in allTargets) {
            if (b === ignoreBall) continue
            val t = (((b.first - x1) * dx + (b.second - y1) * dy) / lenSq).coerceIn(0f, 1f)
            val nearX = x1 + t * dx
            val nearY = y1 + t * dy
            if (hypot(b.first - nearX, b.second - nearY) < minClearance) {
                return false
            }
        }
        return true
    }

    /**
     * Auto-Play kapalı döngü kontrolü: Mevcut nişan açısını en iyi vuruş açısına kilitler ve vurur.
     */
    private fun runAutoPlayStep(
        cueBall: Triple<Float, Float, Float>,
        currentDir: PointF,
        bestShot: BestShotVisual
    ) {
        val acc = PoolAccessibilityService.instance ?: return
        val now = System.currentTimeMillis()
        if (isGestureBusy || now - lastShotTime < 3500L) return

        val desiredDx = bestShot.ghostPoint.x - cueBall.first
        val desiredDy = bestShot.ghostPoint.y - cueBall.second
        val desiredNorm = hypot(desiredDx, desiredDy)
        if (desiredNorm < 1f) return

        val desiredUx = desiredDx / desiredNorm
        val desiredUy = desiredDy / desiredNorm

        // İki vektör arasındaki işaretli açı farkı (radyan)
        val cross = currentDir.x * desiredUy - currentDir.y * desiredUx
        val dot = currentDir.x * desiredUx + currentDir.y * desiredUy
        val angleDiff = atan2(cross.toDouble(), dot.toDouble()).toFloat()

        isGestureBusy = true

        if (abs(angleDiff) <= 0.025f) {
            // Açı kilitlendi (~1.4 derece tolerans): Soldaki güç çubuğunu çekip vur
            val barX = screenWidth * 0.088f
            val startY = screenHeight * 0.38f
            val endY = screenHeight * 0.68f
            lastShotTime = System.currentTimeMillis()
            acc.performSwipe(barX, startY, barX, endY, 320L) {
                Handler(Looper.getMainLooper()).postDelayed({ isGestureBusy = false }, 500L)
            }
        } else {
            // Istakayı hedef açıya doğru orantılı döndür
            val pivotX = screenWidth * 0.50f
            val pivotY = screenHeight * 0.55f
            val swipeAmount = (angleDiff * 220f).coerceIn(-180f, 180f)
            val dur = if (abs(angleDiff) < 0.12f) 140L else 100L

            acc.performSwipe(pivotX, pivotY, pivotX, pivotY + swipeAmount, dur) {
                Handler(Looper.getMainLooper()).postDelayed({ isGestureBusy = false }, 220L)
            }
        }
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
        bounds: RectF,
        bestShot: BestShotVisual?
    ) {
        val cr = cueBall.third
        val drawList = mutableListOf<TrajectoryLine>()
        var ghostPoint: PointF? = null
        var pocketHit: PointF? = null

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
                val gx = curX + dirX * closestT
                val gy = curY + dirY * closestT
                ghostPoint = PointF(gx, gy)

                drawList.add(TrajectoryLine(PointF(curX, curY), ghostPoint, Color.YELLOW, 6f))

                val hdx = hitBall.first - gx
                val hdy = hitBall.second - gy
                val hDist = hypot(hdx, hdy)
                if (hDist > 0f) {
                    val ux = hdx / hDist
                    val uy = hdy / hDist

                    pocketHit = checkPocketHit(hitBall.first, hitBall.second, ux, uy, pockets, cr * 1.9f)
                    val targetColor = if (pocketHit != null) Color.parseColor("#00FF66") else Color.GREEN
                    val targetWidth = if (pocketHit != null) 9f else 6f

                    val endX = (hitBall.first + ux * (screenWidth * 0.5f)).coerceIn(bounds.left, bounds.right)
                    val endY = (hitBall.second + uy * (screenWidth * 0.5f)).coerceIn(bounds.top, bounds.bottom)
                    drawList.add(TrajectoryLine(PointF(hitBall.first, hitBall.second), PointF(endX, endY), targetColor, targetWidth))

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
                break
            } else if (minWallT < Float.MAX_VALUE) {
                val wx = curX + dirX * minWallT
                val wy = curY + dirY * minWallT
                val lineColor = if (bounce == 0) Color.YELLOW else Color.parseColor("#FFA500")
                drawList.add(TrajectoryLine(PointF(curX, curY), PointF(wx, wy), lineColor, 5f))

                if (minWallT == wallTLeft || minWallT == wallTRight) dirX = -dirX else dirY = -dirY
                curX = wx
                curY = wy
            } else {
                break
            }
        }

        overlayView.updateTrajectories(drawList, ghostPoint, cr, pocketHit, bounds, bestShot)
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
