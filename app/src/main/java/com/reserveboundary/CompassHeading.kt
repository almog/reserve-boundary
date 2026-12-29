package com.reserveboundary

import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.Surface
import kotlin.math.cos

/** Magnetic heading of the top of the display, usable only while the phone is face up. */
internal class CompassHeading {
    enum class Status(val showsArrow: Boolean = false) {
        WAITING, GOOD(true), LOW(true), UNRELIABLE, TILTED
    }

    private val device = FloatArray(9)
    private val screen = FloatArray(9)
    private val orientation = FloatArray(3)
    private var rotationAccuracy = SensorManager.SENSOR_STATUS_ACCURACY_HIGH
    private var magneticAccuracy = SensorManager.SENSOR_STATUS_ACCURACY_HIGH
    private var errorRadians = -1f
    private var tilted = false
    private var azimuth: Float? = null
    private var lastReading = Status.WAITING
    private var usableSinceMs = 0L
    private var goodSinceMs = 0L

    var status = Status.WAITING
        private set
    val degrees: Float?
        get() = if (status.showsArrow) azimuth else null

    fun onAccuracyChanged(type: Int, accuracy: Int) {
        when (type) {
            Sensor.TYPE_MAGNETIC_FIELD -> magneticAccuracy = accuracy
            Sensor.TYPE_ROTATION_VECTOR -> rotationAccuracy = accuracy
            else -> return
        }
        if (status != Status.WAITING) updateStatus(freshHeading = false)
    }

    fun onRotationVector(vector: FloatArray, rotation: Int, accuracy: Int) {
        rotationAccuracy = accuracy
        // Android uses -1 when the rotation vector has no heading error estimate.
        errorRadians = vector.getOrNull(4) ?: -1f
        azimuth = azimuthFor(vector, rotation)
        updateStatus(freshHeading = true)
    }

    private fun updateStatus(freshHeading: Boolean) {
        val accuracy = minOf(rotationAccuracy, magneticAccuracy)
        val next = when {
            tilted -> Status.TILTED
            azimuth == null || accuracy <= SensorManager.SENSOR_STATUS_UNRELIABLE ||
                !errorRadians.isFinite() || errorRadians >= HIDE_ERROR -> Status.UNRELIABLE
            accuracy == SensorManager.SENSOR_STATUS_ACCURACY_LOW || errorRadians >= WARN_ERROR -> Status.LOW
            else -> Status.GOOD
        }

        // Suppress a bad reading immediately. Track recovery separately so readings
        // alternating between LOW and GOOD can restore an amber arrow.
        val now = SystemClock.elapsedRealtime()
        if (next.showsArrow && !lastReading.showsArrow) usableSinceMs = now
        if (next == Status.GOOD && lastReading != Status.GOOD) goodSinceMs = now
        lastReading = next
        fun stable(since: Long) = freshHeading && now - since >= RECOVERY_MS
        status = when {
            status == Status.WAITING || !next.showsArrow -> next
            !status.showsArrow && !stable(usableSinceMs) -> status
            next == Status.GOOD && status != Status.GOOD && !stable(goodSinceMs) -> Status.LOW
            else -> next
        }
    }

    private fun azimuthFor(vector: FloatArray, rotation: Int): Float? {
        if (vector.size < 3) return null
        SensorManager.getRotationMatrixFromVector(device, vector)
        // The screen normal's vertical component is cos(tilt), independent of display
        // rotation. It stays negative past vertical, where azimuth would flip by 180°.
        tilted = device[8] <= if (tilted) RESUME_UP else MIN_UP
        if (tilted) return null

        val x: Int
        val y: Int
        when (rotation) {
            Surface.ROTATION_0 -> {
                x = SensorManager.AXIS_X
                y = SensorManager.AXIS_Y
            }
            Surface.ROTATION_90 -> {
                x = SensorManager.AXIS_Y
                y = SensorManager.AXIS_MINUS_X
            }
            Surface.ROTATION_180 -> {
                x = SensorManager.AXIS_MINUS_X
                y = SensorManager.AXIS_MINUS_Y
            }
            Surface.ROTATION_270 -> {
                x = SensorManager.AXIS_MINUS_Y
                y = SensorManager.AXIS_X
            }
            else -> return null
        }
        if (!SensorManager.remapCoordinateSystem(device, x, y, screen)) return null
        SensorManager.getOrientation(screen, orientation)
        return Math.toDegrees(orientation[0].toDouble()).toFloat().takeIf { it.isFinite() }
    }

    private companion object {
        val MIN_UP = cos(Math.toRadians(70.0)).toFloat()
        val RESUME_UP = cos(Math.toRadians(60.0)).toFloat()
        val WARN_ERROR = Math.toRadians(20.0).toFloat()
        val HIDE_ERROR = Math.toRadians(45.0).toFloat()
        const val RECOVERY_MS = 400L
    }
}
