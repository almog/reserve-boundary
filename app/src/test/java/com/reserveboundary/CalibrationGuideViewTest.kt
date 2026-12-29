package com.reserveboundary

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowValueAnimator
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalibrationGuideViewTest {
    private val guide = CalibrationGuideView(RuntimeEnvironment.getApplication()).apply {
        layout(0, 0, 352, 216)
    }

    @Before fun controlFrameTime() {
        ShadowChoreographer.setPaused(true)
    }

    private fun frame(): Bitmap =
        Bitmap.createBitmap(guide.width, guide.height, Bitmap.Config.ARGB_8888).also {
            guide.draw(Canvas(it))
        }

    private fun showGuide(): Bitmap {
        guide.onVisibilityAggregated(true)
        // Android records the start time on the first frame.
        shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
        return frame()
    }

    @Test fun motionStopsAndResetsWhenHidden() {
        val start = showGuide()
        shadowOf(Looper.getMainLooper()).idleFor(800, TimeUnit.MILLISECONDS)
        assertFalse(start.sameAs(frame()))
        guide.onVisibilityAggregated(false)
        assertTrue(start.sameAs(frame()))
    }

    private class AnimationSettings : ShadowValueAnimator() {
        fun disable() = setDurationScale(0f)
    }

    @Test fun disabledSystemAnimationsLeaveTheFigureEightVisibleAndStill() {
        AnimationSettings().disable()
        val start = showGuide()
        assertFalse(start.sameAs(Bitmap.createBitmap(guide.width, guide.height, Bitmap.Config.ARGB_8888)))
        shadowOf(Looper.getMainLooper()).idleFor(800, TimeUnit.MILLISECONDS)
        assertTrue(start.sameAs(frame()))
        guide.onVisibilityAggregated(false)
    }
}
