package com.example.poolhelper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.view.View

data class TrajectoryLine(
    val start: PointF,
    val end: PointF,
    val color: Int,
    val strokeWidth: Float = 6f,
    val isDashed: Boolean = false
)

data class BestShotVisual(
    val cuePoint: PointF,
    val ghostPoint: PointF,
    val targetBall: PointF,
    val pocket: PointF
)

class OverlayView(context: Context) : View(context) {

    private val lines = mutableListOf<TrajectoryLine>()
    private var ghostCenter: PointF? = null
    private var ballRadius: Float = 25f
    private var highlightedPocket: PointF? = null
    private var tableBounds: RectF? = null
    private var bestShot: BestShotVisual? = null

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

    private val bestShotPaint = Paint().apply {
        color = Color.parseColor("#FFD700")
        strokeWidth = 5f
        style = Paint.Style.STROKE
        isAntiAlias = true
        pathEffect = DashPathEffect(floatArrayOf(12f, 10f), 0f)
    }

    private val bestBallRingPaint = Paint().apply {
        color = Color.parseColor("#FFD700")
        strokeWidth = 6f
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
        bounds: RectF? = null,
        recommendedShot: BestShotVisual? = null
    ) {
        lines.clear()
        lines.addAll(newLines)
        ghostCenter = ghost
        ballRadius = radius
        highlightedPocket = pocketHit
        tableBounds = bounds
        bestShot = recommendedShot
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isOverlayVisible) return

        if (showCalibrationBox) {
            tableBounds?.let { canvas.drawRect(it, calibrationPaint) }
        }

        // En iyi vuruş önerisi (Altın rengi kesikli yol + hedef top halkası)
        bestShot?.let { shot ->
            canvas.drawLine(shot.cuePoint.x, shot.cuePoint.y, shot.ghostPoint.x, shot.ghostPoint.y, bestShotPaint)
            canvas.drawLine(shot.targetBall.x, shot.targetBall.y, shot.pocket.x, shot.pocket.y, bestShotPaint)
            canvas.drawCircle(shot.targetBall.x, shot.targetBall.y, ballRadius * 1.35f, bestBallRingPaint)
            canvas.drawCircle(shot.ghostPoint.x, shot.ghostPoint.y, ballRadius * 0.45f, bestBallRingPaint)
        }

        // Mevcut nişan yörüngesi
        for (line in lines) {
            val paint = if (line.isDashed) dashedPaint else solidPaint
            paint.color = line.color
            paint.strokeWidth = line.strokeWidth
            canvas.drawLine(line.start.x, line.start.y, line.end.x, line.end.y, paint)
        }

        ghostCenter?.let {
            canvas.drawCircle(it.x, it.y, ballRadius, ghostBallPaint)
        }

        highlightedPocket?.let {
            canvas.drawCircle(it.x, it.y, ballRadius * 1.8f, pocketHitPaint)
        }
    }
}
