package com.example.poolhelper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.view.View

data class TrajectoryLine(
    val start: PointF,
    val end: PointF,
    val color: Int
)

class OverlayView(context: Context) : View(context) {

    private val lines = mutableListOf<TrajectoryLine>()

    private val cuePaint = Paint().apply {
        color = Color.YELLOW
        strokeWidth = 6f
        style = Paint.Style.STROKE
        isAntiAlias = true
    }

    private val targetPaint = Paint().apply {
        color = Color.GREEN
        strokeWidth = 6f
        style = Paint.Style.STROKE
        isAntiAlias = true
    }

    private val ghostBallPaint = Paint().apply {
        color = Color.CYAN
        strokeWidth = 4f
        style = Paint.Style.STROKE
        isAntiAlias = true
    }

    private var ghostCenter: PointF? = null
    private var ballRadius: Float = 25f

    fun updateTrajectories(
        newLines: List<TrajectoryLine>,
        ghost: PointF?,
        radius: Float
    ) {
        lines.clear()
        lines.addAll(newLines)
        ghostCenter = ghost
        ballRadius = radius
        postInvalidate() // Ekranı güvenli bir şekilde yeniden çiz
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        for (line in lines) {
            val paint = if (line.color == Color.YELLOW) cuePaint else targetPaint
            canvas.drawLine(line.start.x, line.start.y, line.end.x, line.end.y, paint)
        }

        // Çarpışma anındaki hayalet top (Ghost Ball) dairesi
        ghostCenter?.let {
            canvas.drawCircle(it.x, it.y, ballRadius, ghostBallPaint)
        }
    }
}
