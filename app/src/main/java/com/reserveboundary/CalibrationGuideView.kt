package com.reserveboundary

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.appcompat.content.res.AppCompatResources
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** A phone tracing a sideways figure eight beside the compass calibration hint. */
class CalibrationGuideView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private val track = Path().apply {
        moveTo(-64f, 0f)
        cubicTo(-64f, 34f, -36f, 34f, 0f, 0f)
        cubicTo(36f, -34f, 64f, -34f, 64f, 0f)
        cubicTo(64f, 34f, 36f, 34f, 0f, 0f)
        cubicTo(-36f, -34f, -64f, -34f, -64f, 0f)
        close()
    }
    private val route = PathMeasure(track, true)
    private val point = FloatArray(2)
    private val trail = Path()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val chevrons = Path().apply {
        moveTo(-40f, -30f)
        lineTo(-46f, -25.5f)
        lineTo(-40f, -21f)
        moveTo(40f, -30f)
        lineTo(46f, -25.5f)
        lineTo(40f, -21f)
    }
    private val amber = context.getColor(R.color.amber_warn)
    private val ink = context.getColor(R.color.compass_hint)
    private val camera = Camera()
    private var scale = 0f
    private val phone = requireNotNull(AppCompatResources.getDrawable(context, R.drawable.calibration_phone))
    private val motion = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 3200L
        interpolator = LinearInterpolator()
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { invalidate() }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible || !ValueAnimator.areAnimatorsEnabled()) {
            motion.cancel()
        } else if (!motion.isStarted) {
            motion.start()
        }
    }

    override fun onDetachedFromWindow() {
        motion.cancel()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        scale = min(w / 176f, h / 108f)
        // Give the vector a full-resolution raster even when the canvas is rotated.
        val halfWidth = (12 * scale).roundToInt()
        val halfHeight = (21 * scale).roundToInt()
        phone.setBounds(-halfWidth, -halfHeight, halfWidth, halfHeight)
    }

    override fun onDraw(canvas: Canvas) {
        if (scale <= 0f) return
        val fraction = if (motion.isStarted) motion.animatedFraction else 0f
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(scale, scale)
        stroke.color = 0xFFE8BE82.toInt()
        stroke.strokeWidth = 3f
        canvas.drawPath(track, stroke)

        // Measure distance along the curve so the phone keeps a steady pace.
        val distance = route.length * fraction
        val start = distance - route.length * 0.16f
        trail.rewind()
        if (start < 0f) route.getSegment(route.length + start, route.length, trail, true)
        route.getSegment(start.coerceAtLeast(0f), distance, trail, true)
        stroke.color = amber
        stroke.strokeWidth = 4f
        canvas.drawPath(trail, stroke)
        stroke.color = ink
        stroke.strokeWidth = 2.5f
        canvas.drawPath(chevrons, stroke)

        // Roll and turn the handset as a wrist would through each loop.
        route.getPosTan(distance, point, null)
        canvas.translate(point[0], point[1])
        val phase = 2 * PI * fraction
        canvas.rotate(-20f * cos(phase).toFloat())
        camera.save()
        camera.rotateY(32f * sin(phase).toFloat())
        camera.rotateX(20f * cos(2 * phase).toFloat())
        camera.applyToCanvas(canvas)
        camera.restore()
        canvas.scale(1f / scale, 1f / scale)
        phone.draw(canvas)
        canvas.restore()
    }
}
