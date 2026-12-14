package com.example.poolhelper

import android.content.Context
import android.graphics.*
import android.view.View

data class TrajectoryLine(
    val start: PointF,
    val end: PointF,
    val color: Int,
    val strokeWidth: Float = 6f,
    val isDashed: Boolean = false
)

class OverlayView(context: Context) : View(context) {

    private val lines = mutableListOf<TrajectoryLine>()
    private var ghostCenter: PointF? = null
    private var ballRadius: Float = 25f
    private var highlightedPocket: PointF? = null
    private var tableBounds: RectF? = null
    var showCalibrationBox: Boolean = false
    var isOverlayVisible: Boolean = true

    private val solidPaint = Paint().apply {
        style = Paint.Style.STROKE
        isAntiAlias = true
        strokeCap = Paint.Cap.ROUND
    }

    private val dashedPaint = Paint().apply {
        style = Paint.Style.STROKE
        isAntiAlias = true
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(18f, 14f), 0f)
    }

    private val ghostBallPaint = Paint().apply {
        color = Color.CYAN
        strokeWidth = 4f
        style = Paint.Style.STROKE
        isAntiAlias = true
    }

    private val pocketHitPaint = Paint().apply {
        color = Color.parseColor("#00FF66")
        strokeWidth = 8f
        style = Paint.Style.STROKE
        isAntiAlias = true
    }

    private val calibrationPaint = Paint().apply {
        color = Color.RED
        strokeWidth = 4f
        style = Paint.Style.STROKE
        isAntiAlias = true
    }

    fun updateTrajectories(
        newLines: List<TrajectoryLine>,
        ghost: PointF?,
        radius: Float,
        pocketHit: PointF? = null,
        bounds: RectF? = null
    ) {
        lines.clear()
        lines.addAll(newLines)
        ghostCenter = ghost
        ballRadius = radius
        highlightedPocket = pocketHit
        tableBounds = bounds
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isOverlayVisible) return

        // Kalibrasyon açıksa masa sınırlarını kırmızı çerçeveyle göster
        if (showCalibrationBox) {
            tableBounds?.let { canvas.drawRect(it, calibrationPaint) }
        }

        // Yörünge çizgileri
        for (line in lines) {
            val paint = if (line.isDashed) dashedPaint else solidPaint
            paint.color = line.color
            paint.strokeWidth = line.strokeWidth
            canvas.drawLine(line.start.x, line.start.y, line.end.x, line.end.y, paint)
        }

        // Çarpışma anındaki hayalet top (Ghost Ball)
        ghostCenter?.let {
            canvas.drawCircle(it.x, it.y, ballRadius, ghostBallPaint)
        }

        // Top deliğe gidiyorsa delik etrafında yeşil hedef halkası çiz
        highlightedPocket?.let {
            canvas.drawCircle(it.x, it.y, ballRadius * 1.8f, pocketHitPaint)
        }
    }
}
