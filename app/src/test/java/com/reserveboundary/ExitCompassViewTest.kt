package com.reserveboundary

import android.graphics.Canvas
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExitCompassViewTest {
    @Test fun eightPointBearingsWrapAcrossNorthAndHandleNegativeAngles() {
        val points = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        for ((i, point) in points.withIndex()) {
            val center = 45f * i
            assertEquals(point, compassPoint(center - 22.5f))
            assertEquals(point, compassPoint(center + 22.49f))
            assertEquals(point, compassPoint(center - 360f))
        }
        assertEquals("N", compassPoint(359.9f))
        assertEquals(0, bearingDegrees(359.9f))
        assertEquals(0, bearingDegrees(-0.1f))
        assertEquals(359, bearingDegrees(-0.6f))
        assertEquals(270, bearingDegrees(-90f))
    }

    @Test fun dialRotatesWithThePhoneAndKeepsEastAndWestInGeographicOrder() {
        val compass = ExitCompassView(RuntimeEnvironment.getApplication())
        compass.layout(0, 0, 240, 240)
        fun labelsClockwiseFromTop(heading: Float?): List<String> {
            compass.setDirection(trueBearing = 135f, trueHeading = heading, lowAccuracy = false)
            val canvas = Canvas()
            compass.draw(canvas)
            val drawn = shadowOf(canvas)
            assertEquals(heading != null, drawn.hasDrawnPath())
            val labels = (0 until drawn.textHistoryCount).map { drawn.getDrawnTextEvent(it) }
            assertEquals(4, labels.size)
            return listOf(
                labels.minBy { it.y }.text, labels.maxBy { it.x }.text,
                labels.maxBy { it.y }.text, labels.minBy { it.x }.text,
            )
        }
        assertEquals(listOf("N", "E", "S", "W"), labelsClockwiseFromTop(0f))
        assertEquals(listOf("N", "E", "S", "W"), labelsClockwiseFromTop(null))
        assertEquals(listOf("E", "S", "W", "N"), labelsClockwiseFromTop(90f))
        assertEquals(listOf("N", "E", "S", "W"), labelsClockwiseFromTop(null))
        assertEquals(listOf("W", "N", "E", "S"), labelsClockwiseFromTop(-90f))
    }

    @Test fun arcStartsAtNorthAndPreservesTheMapAngleWithoutAHeading() {
        val compass = ExitCompassView(RuntimeEnvironment.getApplication())
        compass.layout(0, 0, 352, 352)
        for ((bearing, degrees) in listOf(71f to 71f, -86f to 274f)) {
            for (heading in listOf(40f, null)) {
                compass.setDirection(bearing, heading, lowAccuracy = false)
                val canvas = Canvas()
                compass.draw(canvas)
                val drawn = shadowOf(canvas)
                val arc = drawn.getDrawnArc(0)
                assertEquals(-90f, arc.startAngle, 0.001f)
                assertEquals(degrees, arc.sweepAngle, 0.001f)
                assertEquals(heading != null, drawn.hasDrawnPath())
            }
        }
    }
}
