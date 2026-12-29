package com.reserveboundary

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private val compassPoints = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

internal fun bearingDegrees(trueBearing: Float): Int = trueBearing.roundToInt().mod(360)

internal fun compassPoint(trueBearing: Float): String =
    compassPoints[(trueBearing / 45f).roundToInt().mod(compassPoints.size)]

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

    private var bearing = 0f
    private var heading: Float? = null
    private var displayedHeading = 0f
    private var lastFrameMs = 0L
    private val green = context.getColor(R.color.green_yes)
    private val amber = context.getColor(R.color.amber_warn)
    private val northColor = context.getColor(R.color.red_no)
    private val labelColor = context.getColor(R.color.text_secondary)
    private val density = resources.displayMetrics.density

    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = 0xFFD2CFD6.toInt()
    }
    private val ticks = FloatArray(72 * 4) // One line every five degrees.
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = density
        color = 0xFF9E9BA2.toInt()
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val pointer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val arrowHead = Path()
    private val dialBounds = RectF()
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        textSize = 15f * density
    }
    private val baselineOffset = -(labelPaint.ascent() + labelPaint.descent()) / 2f
    private var radius = 0f

    fun setDirection(trueBearing: Float, trueHeading: Float?, lowAccuracy: Boolean) {
        if (displayedHeading == heading) lastFrameMs = SystemClock.uptimeMillis()
        // Return to a north-up map reference without a live pointer. On recovery
        // start at the new heading rather than animating from an obsolete one.
        if (trueHeading == null || heading == null) displayedHeading = trueHeading ?: 0f
        bearing = trueBearing.mod(360f)
        heading = trueHeading
        pointer.color = if (lowAccuracy) amber else green
        arc.color = if (trueHeading == null) labelColor else pointer.color
        postInvalidateOnAnimation()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) heading = null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        radius = min(w, h) * 0.37f
        dialBounds.set(-radius, -radius, radius, radius)
        for (i in 0 until 72) {
            val radians = Math.toRadians(i * 5.0)
            val x = sin(radians).toFloat()
            val y = -cos(radians).toFloat()
            val inner = radius * (if (i % 6 == 0) 0.84f else 0.91f)
            ticks[i * 4] = x * inner
            ticks[i * 4 + 1] = y * inner
            ticks[i * 4 + 2] = x * radius
            ticks[i * 4 + 3] = y * radius
        }

        arrowHead.rewind()
        arrowHead.moveTo(0f, -radius)
        arrowHead.lineTo(-radius * 0.115f, -radius * 0.78f)
        arrowHead.lineTo(0f, -radius * 0.82f)
        arrowHead.lineTo(radius * 0.115f, -radius * 0.78f)
        arrowHead.close()
    }

    override fun onDraw(canvas: Canvas) {
        val target = heading
        if (target != null) {
            val now = SystemClock.uptimeMillis()
            displayedHeading = smoothAngle(displayedHeading, target, now - lastFrameMs)
            lastFrameMs = now
            if (displayedHeading != target) postInvalidateOnAnimation()
        }

        val cx = width / 2f
        val cy = height / 2f
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(-displayedHeading)
        canvas.drawCircle(0f, 0f, radius, rim)
        canvas.drawLines(ticks, tickPaint)
        // The arc measures the absolute bearing clockwise from north.
        canvas.drawArc(dialBounds, -90f, bearing, false, arc)
        if (target != null) {
            canvas.rotate(bearing)
            // Keep the center clear for the upright direction and degree readout.
            canvas.drawLine(0f, -radius * 0.60f, 0f, -radius * 0.85f, pointer)
            canvas.drawPath(arrowHead, pointer)
        }
        canvas.restore()

        val labelRadius = min(cx, cy) * 0.89f
        for (i in compassPoints.indices step 2) {
            val angle = Math.toRadians(i * 45.0 - displayedHeading)
            labelPaint.color = if (i == 0) northColor else labelColor
            canvas.drawText(
                compassPoints[i],
                cx + labelRadius * sin(angle).toFloat(),
                cy - labelRadius * cos(angle).toFloat() + baselineOffset,
                labelPaint,
            )
        }
    }
}
