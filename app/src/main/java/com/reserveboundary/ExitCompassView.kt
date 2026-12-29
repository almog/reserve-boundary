package com.reserveboundary

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/** Ease along the shortest arc, including across north, at any display frame rate. */
internal fun smoothAngle(current: Float, target: Float, elapsedMs: Long): Float {
    val delta = ((target - current) % 360f + 540f) % 360f - 180f
    if (abs(delta) < 0.2f) return target
    val fraction = 1f - exp(-elapsedMs / 100f)
    return (current + delta * fraction) % 360f
}

class ExitCompassView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var rotationDeg = 0f
    private var targetDeg = 0f
    private var lastFrameMs = 0L
    private val green = context.getColor(R.color.green_yes)
    private val amber = context.getColor(R.color.amber_warn)

    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
        color = 0xFF9E9E9E.toInt()
    }

    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = green
    }

    private val arrowPath = Path()

    fun setDirection(bearingToExit: Float, deviceHeading: Float, lowAccuracy: Boolean) {
        if (rotationDeg == targetDeg) lastFrameMs = SystemClock.uptimeMillis()
        targetDeg = bearingToExit - deviceHeading
        // Never animate from an old direction after a loss of signal or a pause.
        if (visibility != VISIBLE) rotationDeg = targetDeg
        arrowPaint.color = if (lowAccuracy) amber else green
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        rotationDeg = smoothAngle(rotationDeg, targetDeg, now - lastFrameMs)
        lastFrameMs = now
        if (rotationDeg != targetDeg) postInvalidateOnAnimation()

        val cx = width / 2f
        val cy = height / 2f
        val radius = min(cx, cy) - circlePaint.strokeWidth

        canvas.drawCircle(cx, cy, radius, circlePaint)

        canvas.save()
        canvas.rotate(rotationDeg, cx, cy)

        arrowPath.reset()
        arrowPath.moveTo(cx, cy - radius * 0.75f)
        arrowPath.lineTo(cx - radius * 0.22f, cy + radius * 0.15f)
        arrowPath.lineTo(cx, cy - radius * 0.05f)
        arrowPath.lineTo(cx + radius * 0.22f, cy + radius * 0.15f)
        arrowPath.close()
        canvas.drawPath(arrowPath, arrowPaint)

        canvas.restore()
    }
}
