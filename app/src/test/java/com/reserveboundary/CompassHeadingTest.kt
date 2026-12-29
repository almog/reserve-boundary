package com.reserveboundary

import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.Surface
import com.reserveboundary.CompassHeading.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CompassHeadingTest {
    private val heading = CompassHeading()
    private val north = floatArrayOf(0f, 0f, 0f, 1f)
    private val high = SensorManager.SENSOR_STATUS_ACCURACY_HIGH

    private fun sample(
        vector: FloatArray = north,
        rotation: Int = Surface.ROTATION_0,
        accuracy: Int = high,
    ): Float? {
        heading.onRotationVector(vector, rotation, accuracy)
        return heading.degrees
    }

    @Test fun remapsTheSameDeviceVectorForEveryDisplayRotation() {
        assertEquals(0f, sample(rotation = Surface.ROTATION_0)!!, .01f)
        // ROTATION_90 places the display top on the natural right edge (east).
        assertEquals(90f, sample(rotation = Surface.ROTATION_90)!!, .01f)
        assertEquals(180f, abs(sample(rotation = Surface.ROTATION_180)!!), .01f)
        assertEquals(-90f, sample(rotation = Surface.ROTATION_270)!!, .01f)
    }

    @Test fun nearVerticalAndInvertedPhonesCannotShowAFlippedHeading() {
        fun atTilt(degrees: Double): Float? {
            val half = Math.toRadians(degrees) / 2
            return sample(floatArrayOf(sin(half).toFloat(), 0f, 0f, cos(half).toFloat()))
        }
        assertEquals(0f, atTilt(65.0)!!, .01f)
        for (angle in listOf(75.0, 89.0, 90.0, 91.0, 110.0, 180.0, -89.0, 65.0)) {
            assertNull("tilt $angle", atTilt(angle))
            assertEquals(Status.TILTED, heading.status)
        }
        assertNull(atTilt(50.0))
        SystemClock.sleep(450)
        assertEquals(0f, atTilt(50.0)!!, .01f)
        assertEquals(Status.GOOD, heading.status)
        val q = sin(Math.PI / 4).toFloat()
        assertNull(sample(floatArrayOf(0f, q, 0f, q), Surface.ROTATION_90))
        assertEquals(Status.TILTED, heading.status)
    }

    @Test fun headingErrorIsInRadiansAndMissingEstimatesUseSensorStatus() {
        fun withError(degrees: Double) = sample(north + Math.toRadians(degrees).toFloat())
        assertEquals(0f, sample(north + -1f)!!, .01f)
        assertEquals(Status.GOOD, heading.status)
        assertEquals(0f, withError(10.0)!!, .01f)
        assertEquals(Status.GOOD, heading.status)
        assertEquals(0f, withError(25.0)!!, .01f)
        assertEquals(Status.LOW, heading.status)
        assertNull(withError(50.0))
        assertEquals(Status.UNRELIABLE, heading.status)
        assertNull(sample(north + Float.NaN))
        assertNull(sample(accuracy = SensorManager.SENSOR_STATUS_UNRELIABLE))
        assertEquals(Status.UNRELIABLE, heading.status)
    }

    @Test fun goodRotationVectorCannotOverrideAnUnreliableMagnetometer() {
        val field = Sensor.TYPE_MAGNETIC_FIELD
        sample()
        heading.onAccuracyChanged(field, SensorManager.SENSOR_STATUS_ACCURACY_LOW)
        assertEquals(Status.LOW, heading.status)
        assertEquals(0f, sample()!!, .01f)
        assertEquals(Status.LOW, heading.status)
        heading.onAccuracyChanged(field, SensorManager.SENSOR_STATUS_UNRELIABLE)
        assertNull(heading.degrees)
        assertNull(sample())
        assertEquals(Status.UNRELIABLE, heading.status)

        heading.onAccuracyChanged(field, high)
        SystemClock.sleep(200)
        assertNull(sample())
        heading.onAccuracyChanged(field, SensorManager.SENSOR_STATUS_UNRELIABLE)
        heading.onAccuracyChanged(field, high)
        SystemClock.sleep(250)
        assertNull(sample())
        SystemClock.sleep(200)
        assertNull(heading.degrees)
        assertEquals(0f, sample()!!, .01f)
        assertEquals(Status.GOOD, heading.status)
    }

    @Test fun poorRotationAccuracyTakesEffectAtOnceAndRecoversAfterStableReadings() {
        assertEquals(0f, sample(accuracy = SensorManager.SENSOR_STATUS_ACCURACY_LOW)!!, .01f)
        assertEquals(Status.LOW, heading.status)
        sample()
        SystemClock.sleep(200)
        sample()
        assertEquals(Status.LOW, heading.status)
        SystemClock.sleep(250)
        sample()
        assertEquals(Status.GOOD, heading.status)
        heading.onAccuracyChanged(Sensor.TYPE_ROTATION_VECTOR, SensorManager.SENSOR_STATUS_UNRELIABLE)
        assertNull(heading.degrees)
        assertEquals(Status.UNRELIABLE, heading.status)
    }

    @Test fun fluctuatingErrorRestoresAnAmberArrowWithoutFlashingGreen() {
        fun withError(degrees: Double) = sample(north + Math.toRadians(degrees).toFloat())
        assertNull(withError(60.0))
        for (error in listOf(21.0, 19.0, 21.0, 19.0, 21.0, 19.0)) {
            withError(error)
            SystemClock.sleep(100)
            assertTrue(heading.status != Status.GOOD)
        }
        assertEquals(Status.LOW, heading.status)
        assertEquals(0f, heading.degrees!!, .01f)
        SystemClock.sleep(400)
        withError(15.0)
        assertEquals(Status.GOOD, heading.status)
    }

    @Test fun invalidReadingsCannotLeaveAnOldDirectionVisible() {
        sample()
        assertNull(sample(floatArrayOf(Float.NaN, 0f, 0f, 1f)))
        assertEquals(Status.UNRELIABLE, heading.status)
        assertNull(sample(floatArrayOf(0f, 1f)))
        assertEquals(Status.UNRELIABLE, heading.status)
    }

    @Test fun smoothingTakesTheShortPathAndIsIndependentOfFrameRate() {
        assertTrue(smoothAngle(359f, 1f, 50) in 359.1f..360f)
        assertTrue(smoothAngle(1f, 359f, 50) in 0f..0.9f)
        assertTrue(smoothAngle(179f, -179f, 50) in 179.1f..180f)
        val halfway = smoothAngle(0f, 90f, 50)
        assertTrue(halfway in 1f..89f)
        assertEquals(smoothAngle(0f, 90f, 100), smoothAngle(halfway, 90f, 50), .001f)
        assertEquals(90f, smoothAngle(89.95f, 90f, 16), 0f)
    }
}
