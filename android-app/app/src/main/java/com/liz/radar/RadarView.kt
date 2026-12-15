package com.liz.radar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** One parsed radar frame. */
data class RadarPoint(val angleDeg: Float, val distCm: Float, val level: String, val timeMs: Long)

object LevelColors {
    fun colorFor(level: String): Int = when (level.trim().uppercase()) {
        "SAFE" -> Color.rgb(46, 204, 113)
        "CAUTION" -> Color.rgb(163, 230, 53)
        "WARNING" -> Color.rgb(250, 204, 21)
        "DANGER" -> Color.rgb(249, 115, 22)
        "HIGH DANGER" -> Color.rgb(239, 68, 68)
        "SERVER" -> Color.rgb(220, 38, 38)
        "CRITICAL" -> Color.rgb(255, 0, 128)
        "BLIND" -> Color.rgb(156, 163, 175)
        // Laser timeout: DIST is a fake safe value (40.0000), not a measurement.
        "ERR" -> Color.rgb(125, 149, 179)
        else -> Color.rgb(96, 165, 250) // unknown level: blue, shown raw
    }
}

/**
 * 180° semicircle radar. Device angle: 0° right, 90° up, 180° left (mirrored to match servo).
 * Points fade out over [FADE_MS]; sweep line follows the latest angle.
 */
class RadarView(context: Context) : View(context) {

    var maxRangeCm: Float = 100f
        set(value) { field = value; invalidate() }

    private val points = ArrayList<RadarPoint>()
    private var sweepAngle: Float = -1f

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(45, 85, 60); style = Paint.Style.STROKE; strokeWidth = 1.5f
    }
    private val spokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(35, 65, 47); style = Paint.Style.STROKE; strokeWidth = 1f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(140, 180, 155); textSize = 30f
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 74, 222, 128); style = Paint.Style.STROKE; strokeWidth = 3f
    }
    private val wedgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(36, 74, 222, 128); style = Paint.Style.FILL
    }
    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    fun addPoint(p: RadarPoint) {
        // Sweep always follows the reported angle, even on laser timeout.
        sweepAngle = p.angleDeg
        // ERR frames carry a fake DIST (40.0000); never plot them.
        if (p.level.trim().equals("ERR", ignoreCase = true)) return
        synchronized(points) {
            points.add(p)
            if (points.size > 3000) points.subList(0, points.size - 3000).clear()
        }
    }

    fun clearPoints() {
        synchronized(points) { points.clear() }
        sweepAngle = -1f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(10, 18, 13))
        val pad = 56f
        val cx = width / 2f
        val cy = height - 70f
        val radius = min(width / 2f - pad, cy - pad)
        if (radius <= 0) return

        // range rings + labels
        val arcRect = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
        for (frac in floatArrayOf(0.25f, 0.5f, 0.75f, 1f)) {
            val r = radius * frac
            canvas.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), 180f, 180f, false, ringPaint)
            val ringLabel = if (maxRangeCm >= 1000f) {
                val m = maxRangeCm * frac / 100f
                if (m == m.toInt().toFloat()) "${m.toInt()}m" else "${m}m"
            } else "${(maxRangeCm * frac).toInt()}cm"
            labelPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(ringLabel, cx + 8f, cy - r + 30f, labelPaint)
        }
        // baseline
        canvas.drawLine(cx - radius, cy, cx + radius, cy, ringPaint)
        // spokes every 30° with angle labels (device angle)
        for (deg in 0..180 step 30) {
            val (x, y) = polar(cx, cy, radius, deg.toFloat())
            canvas.drawLine(cx, cy, x, y, spokePaint)
            val (lx, ly) = polar(cx, cy, radius + 34f, deg.toFloat())
            labelPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("$deg°", lx, ly + 10f, labelPaint)
        }

        // sweep wedge + line
        if (sweepAngle in 0f..180f) {
            // canvas arc angles clockwise from right; device a -> -a, wedge trails behind
            val start = -sweepAngle
            canvas.drawArc(arcRect, start, 14f, true, wedgePaint)
            val (x, y) = polar(cx, cy, radius, sweepAngle)
            canvas.drawLine(cx, cy, x, y, sweepPaint)
        }

        // points with fade
        val now = System.currentTimeMillis()
        var alive = false
        synchronized(points) {
            val it = points.iterator()
            while (it.hasNext()) {
                val p = it.next()
                val age = now - p.timeMs
                if (age > FADE_MS) { it.remove(); continue }
                if (p.distCm > maxRangeCm || p.angleDeg < 0f || p.angleDeg > 180f) continue
                alive = true
                val alpha = (255f * (1f - age.toFloat() / FADE_MS)).toInt().coerceIn(0, 255)
                val r = radius * (p.distCm / maxRangeCm)
                val (x, y) = polar(cx, cy, r, p.angleDeg)
                val c = LevelColors.colorFor(p.level)
                pointPaint.color = Color.argb(alpha / 4, Color.red(c), Color.green(c), Color.blue(c))
                canvas.drawCircle(x, y, 16f, pointPaint)
                pointPaint.color = Color.argb(alpha, Color.red(c), Color.green(c), Color.blue(c))
                canvas.drawCircle(x, y, 7f, pointPaint)
            }
        }
        // origin
        pointPaint.color = Color.rgb(74, 222, 128)
        canvas.drawCircle(cx, cy, 6f, pointPaint)

        if (alive) postInvalidateDelayed(33) // ~30fps while trail is fading
    }

    /** Device angle -> canvas point. 0° right, 90° up, 180° left. */
    private fun polar(cx: Float, cy: Float, r: Float, deviceDeg: Float): Pair<Float, Float> {
        val mathRad = Math.toRadians(deviceDeg.toDouble())
        return Pair(cx + r * cos(mathRad).toFloat(), cy - r * sin(mathRad).toFloat())
    }

    companion object {
        const val FADE_MS = 4000L
    }
}
