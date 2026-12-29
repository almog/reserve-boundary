package com.reserveboundary

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor
import java.util.Locale
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val main = shadowOf(Looper.getMainLooper())
    private val locations = shadowOf(app.getSystemService(LocationManager::class.java))
    private lateinit var controller: ActivityController<MainActivity>
    private val activity get() = controller.get()
    private val button get() = activity.findViewById<Button>(R.id.primaryButton)

    @Before fun setup() {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        locations.setLocationEnabled(true)
        locations.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        waitUntil { button.visibility == View.VISIBLE }
        assertEquals(activity.getString(R.string.grant_permission), button.text.toString())
    }

    @After fun cleanup() {
        if (::controller.isInitialized) controller.close()
    }

    private fun waitUntil(condition: () -> Boolean) {
        // Index loading and geometry queries run on real background dispatchers.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition() && System.nanoTime() < deadline) {
            main.idle()
            Thread.sleep(5)
        }
        assertTrue(activity.findViewById<TextView>(R.id.detail).text.toString(), condition())
    }

    private fun grantInSettings() {
        controller.pause()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        controller.resume()
        main.idle()
    }

    private fun simulateFix(lat: Double, lon: Double, accuracyMeters: Float) {
        locations.simulateLocation(Location(LocationManager.GPS_PROVIDER).apply {
            latitude = lat
            longitude = lon
            accuracy = accuracyMeters
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        })
        val expected = String.format(Locale.US, "%.5f, %.5f", lat, lon)
        waitUntil { activity.findViewById<TextView>(R.id.coords).text.startsWith(expected) }
    }

    private fun simulateHarTavorFix() = simulateFix(32.684290, 35.386715, 4f)

    private fun sendReading(
        sensor: Sensor,
        accuracy: Int = SensorManager.SENSOR_STATUS_ACCURACY_HIGH,
        values: FloatArray = floatArrayOf(0f, 0f, 0f, 1f),
    ) {
        val event = SensorEventBuilder.newBuilder().setSensor(sensor)
            .setValues(values).setAccuracy(accuracy).build()
        shadowOf(activity.getSystemService(SensorManager::class.java))
            .sendSensorEventToListeners(event, sensor)
        main.idle()
    }

    private fun arrowColor(): Int? {
        val canvas = Canvas()
        activity.findViewById<ExitCompassView>(R.id.exitCompass).draw(canvas)
        val drawn = shadowOf(canvas)
        return if (drawn.hasDrawnPath()) drawn.getDrawnPathPaint(0).color else null
    }

    @Test fun warnsOnBothSidesOfReserveBoundaryAndClearsWithBetterSeparation() {
        grantInSettings()
        val caveat = activity.findViewById<TextView>(R.id.caveat)
        val fire = activity.findViewById<TextView>(R.id.fireRangeDetail)
        val verdict = activity.findViewById<TextView>(R.id.verdict)
        for ((lat, lon) in listOf(32.68067 to 35.3848, 32.68072 to 35.38483)) {
            simulateFix(lat, lon, 10f)
            assertEquals(View.VISIBLE, caveat.visibility)
            assertEquals(activity.getString(R.string.boundary_caveat), caveat.text.toString())
            assertEquals(activity.getString(R.string.uncertain_verdict), verdict.text.toString())
            assertEquals(activity.getString(R.string.uncertain_description), verdict.contentDescription)
            assertEquals(activity.getString(R.string.fire_range_status_clear), fire.text.toString())
            main.idleFor(6, TimeUnit.SECONDS)
        }
        simulateHarTavorFix()
        assertEquals(View.GONE, caveat.visibility)
        assertEquals(activity.getString(R.string.yes_in_reserve), verdict.text.toString())
        assertTrue(verdict.contentDescription.isNullOrEmpty())
    }

    @Test fun warnsOnBothSidesOfFireRangeBoundaryAndKeepsMatchedRangeDetails() {
        grantInSettings()
        val caveat = activity.findViewById<TextView>(R.id.caveat)
        val fire = activity.findViewById<TextView>(R.id.fireRangeDetail)
        val verdict = activity.findViewById<TextView>(R.id.verdict)
        val warning = activity.getString(R.string.fire_range_status_uncertain, "").trimEnd()
        simulateFix(32.61650, 35.38902, 10f)
        assertEquals(View.VISIBLE, caveat.visibility)
        assertEquals(warning, fire.text.toString())
        assertEquals(activity.getString(R.string.no_not_in_reserve), verdict.text.toString())
        main.idleFor(6, TimeUnit.SECONDS)
        simulateFix(32.61650, 35.38898, 10f)
        assertEquals(View.VISIBLE, caveat.visibility)
        assertTrue(fire.text.startsWith(warning))
        assertTrue(fire.text.contains("106"))
        main.idleFor(6, TimeUnit.SECONDS)
        simulateFix(32.61650, 35.38880, 10f)
        assertEquals(View.GONE, caveat.visibility)
        assertTrue(fire.text.startsWith(activity.getString(R.string.fire_range_status_inside, "106")))
    }

    @Test fun lowAccuracyFarFromBoundariesAndMissingAccuracyUseDifferentWarnings() {
        grantInSettings()
        val caveat = activity.findViewById<TextView>(R.id.caveat)
        val verdict = activity.findViewById<TextView>(R.id.verdict)
        simulateFix(32.684290, 35.386715, 45f)
        assertEquals(activity.getString(R.string.accuracy_caveat), caveat.text.toString())
        assertEquals(activity.getString(R.string.yes_in_reserve), verdict.text.toString())

        main.idleFor(6, TimeUnit.SECONDS)
        simulateFix(32.684300, 35.386715, 0f)
        assertEquals(activity.getString(R.string.accuracy_unavailable), caveat.text.toString())
        assertEquals(activity.getString(R.string.uncertain_verdict), verdict.text.toString())
        assertTrue('±' !in activity.findViewById<TextView>(R.id.coords).text)
    }

    @Test fun permanentDenialSurvivesResumeAndRecreationUntilPermissionGranted() {
        button.performClick()
        val request = shadowOf(activity).lastRequestedPermission
        controller.pause()
        activity.onRequestPermissionsResult(
            request.requestCode, request.requestedPermissions,
            IntArray(request.requestedPermissions.size) { PackageManager.PERMISSION_DENIED }
        )
        controller.resume()
        main.idle()
        assertEquals(activity.getString(R.string.open_settings), button.text.toString())
        controller.recreate()
        waitUntil { button.visibility == View.VISIBLE }
        assertEquals(activity.getString(R.string.open_settings), button.text.toString())
        grantInSettings()
        assertEquals(View.GONE, button.visibility)
        assertEquals(1, locations.getLocationRequests(LocationManager.GPS_PROVIDER).size)
    }

    @Test fun timeoutOffersRetryAndRetryRegistersAgain() {
        grantInSettings()
        main.idleFor(LocationHelper.MAX_AGE_MS + 1, TimeUnit.MILLISECONDS)
        assertEquals(View.VISIBLE, button.visibility)
        assertEquals(activity.getString(R.string.retry), button.text.toString())
        assertEquals(View.GONE, activity.findViewById<View>(R.id.spinner).visibility)
        button.performClick()
        main.idle()
        assertEquals(1, locations.getLocationRequests(LocationManager.GPS_PROVIDER).size)
        assertEquals(View.GONE, button.visibility)
    }

    @Test
    @Config(qualifiers = "iw-rIL")
    fun hebrewDefaultUsesRtlAndHebrewNamesAndNoArrowWithoutAHeading() {
        assertTrue(activity.findViewById<RadioButton>(R.id.languageHebrew).isChecked)
        assertEquals(View.LAYOUT_DIRECTION_RTL, activity.findViewById<View>(R.id.question).layoutDirection)
        grantInSettings()
        simulateHarTavorFix()
        assertTrue(activity.findViewById<TextView>(R.id.detail).text.contains("הר תבור"))
        val bearing = activity.findViewById<TextView>(R.id.targetBearing)
        assertTrue(bearing.isShown)
        assertEquals("SW 204°", bearing.text.toString())
        assertTrue(bearing.contentDescription.contains("ליציאה"))
        assertTrue(activity.findViewById<View>(R.id.exitCompass).isShown)
        assertTrue(activity.findViewById<View>(R.id.northUp).isShown)
        assertNull(arrowColor())
        controller.pause().resume()
        main.idle()
        assertEquals("", activity.findViewById<TextView>(R.id.verdict).text.toString())
        assertFalse(bearing.isShown)
    }

    @Test fun targetBearingFollowsTheFixEvenWhenTheCompassTurnsOrLosesAccuracy() {
        val rotation = ShadowSensor.newInstance(Sensor.TYPE_ROTATION_VECTOR)
        shadowOf(activity.getSystemService(SensorManager::class.java)).addSensor(rotation)
        grantInSettings()
        val bearing = activity.findViewById<TextView>(R.id.targetBearing)
        assertFalse(bearing.isShown)
        simulateHarTavorFix()
        assertTrue(bearing.isShown)
        assertEquals("SW 204°", bearing.text.toString())
        sendReading(rotation)
        sendReading(rotation, values = floatArrayOf(0f, 0f, -0.70710677f, 0.70710677f))
        assertEquals("SW 204°", bearing.text.toString())
        sendReading(rotation, SensorManager.SENSOR_STATUS_UNRELIABLE)
        assertTrue(activity.findViewById<View>(R.id.exitCompass).isShown)
        assertNull(arrowColor())
        assertTrue(bearing.isShown)
        assertEquals("SW 204°", bearing.text.toString())

        main.idleFor(6, TimeUnit.SECONDS)
        simulateFix(30.96936, 35.01583, 5f)
        assertTrue(bearing.isShown)
        assertEquals("NE 54°", bearing.text.toString())
        assertEquals(activity.getString(R.string.bearing_to_boundary, "NE", 54), bearing.contentDescription)
        main.idleFor(LocationHelper.MAX_AGE_MS + 1, TimeUnit.MILLISECONDS)
        assertFalse(bearing.isShown)
        assertTrue(bearing.text.isEmpty())
        assertNull(bearing.contentDescription)
    }

    @Test
    @Config(qualifiers = "w384dp-h776dp-xhdpi")
    fun dialStaysPutAsAnInitiallyUnreliableHeadingRecovers() {
        val rotation = ShadowSensor.newInstance(Sensor.TYPE_ROTATION_VECTOR)
        shadowOf(activity.getSystemService(SensorManager::class.java)).addSensor(rotation)
        grantInSettings()
        sendReading(rotation, SensorManager.SENSOR_STATUS_UNRELIABLE)
        simulateFix(30.96936, 35.01583, 5f)
        val dial = activity.findViewById<View>(R.id.exitCompass)
        val bearing = activity.findViewById<TextView>(R.id.targetBearing)
        val guide = activity.findViewById<View>(R.id.calibrationGuide)
        val northUp = activity.findViewById<View>(R.id.northUp)
        fun position(view: View) = IntArray(2).also { view.getLocationOnScreen(it) }.toList()
        assertTrue(dial.isShown && northUp.isShown && guide.isShown)
        assertNull(arrowColor())
        assertEquals("NE 54°", bearing.text.toString())
        val origin = position(dial)
        assertTrue(position(guide)[1] >= origin[1] + dial.height)
        assertEquals(origin[0] + dial.width / 2, position(guide)[0] + guide.width / 2)
        assertTrue(guide.width < dial.width && guide.height < dial.height / 2)
        assertEquals(dial.width / 2, bearing.left + bearing.width / 2)
        assertEquals(dial.height / 2, bearing.top + bearing.height / 2)

        sendReading(rotation, SensorManager.SENSOR_STATUS_ACCURACY_LOW)
        main.idleFor(500, TimeUnit.MILLISECONDS)
        sendReading(rotation, SensorManager.SENSOR_STATUS_ACCURACY_LOW)
        assertEquals(origin, position(dial))
        assertTrue(guide.isShown)
        assertFalse(northUp.isShown)
        assertEquals(activity.getColor(R.color.amber_warn), arrowColor())

        sendReading(rotation)
        main.idleFor(500, TimeUnit.MILLISECONDS)
        sendReading(rotation)
        assertTrue(dial.isShown)
        assertEquals(origin, position(dial))
        assertEquals("NE 54°", bearing.text.toString())
        assertFalse(guide.isShown)
        assertEquals(activity.getColor(R.color.green_yes), arrowColor())
    }

    @Test fun compassAccuracyChangesTheArrowAndHintWithoutChangingTheGpsResult() {
        val sensors = shadowOf(activity.getSystemService(SensorManager::class.java))
        val rotation = ShadowSensor.newInstance(Sensor.TYPE_ROTATION_VECTOR)
        val field = ShadowSensor.newInstance(Sensor.TYPE_MAGNETIC_FIELD)
        sensors.addSensor(rotation)
        sensors.addSensor(field)
        grantInSettings()
        simulateHarTavorFix()
        val row = activity.findViewById<View>(R.id.compassRow)
        val guide = activity.findViewById<CalibrationGuideView>(R.id.calibrationGuide)
        val arrow = activity.findViewById<View>(R.id.exitCompass)
        val hint = activity.findViewById<TextView>(R.id.compassHint)
        val detail = activity.findViewById<TextView>(R.id.detail).text.toString()
        sendReading(rotation)
        assertTrue(arrow.isShown)
        assertEquals(activity.getColor(R.color.green_yes), arrowColor())
        assertEquals(View.GONE, guide.visibility)
        assertFalse(hint.isShown)

        sendReading(field, SensorManager.SENSOR_STATUS_ACCURACY_LOW, floatArrayOf(1f, 2f, 3f))
        sendReading(rotation)
        assertTrue(arrow.isShown)
        assertEquals(activity.getColor(R.color.amber_warn), arrowColor())
        assertTrue(guide.isShown)
        assertTrue(hint.isShown)
        assertEquals(activity.getString(R.string.compass_low_accuracy), hint.text.toString())
        val help = activity.findViewById<View>(R.id.compassHelp)
        assertTrue(help.top >= row.bottom)
        assertTrue(activity.findViewById<View>(R.id.fireRangeDetail).top >= help.bottom)

        activity.onAccuracyChanged(field, SensorManager.SENSOR_STATUS_UNRELIABLE)
        main.idle()
        assertTrue(arrow.isShown)
        assertNull(arrowColor())
        assertTrue(guide.isShown)
        assertEquals(activity.getString(R.string.compass_unreliable), hint.text.toString())
        assertEquals(activity.getString(R.string.yes_in_reserve), activity.findViewById<TextView>(R.id.verdict).text)
        assertEquals(detail, activity.findViewById<TextView>(R.id.detail).text.toString())

        activity.onAccuracyChanged(field, SensorManager.SENSOR_STATUS_ACCURACY_HIGH)
        assertNull(arrowColor())
        sendReading(rotation)
        main.idleFor(500, TimeUnit.MILLISECONDS)
        sendReading(rotation)
        assertTrue(arrow.isShown)
        assertEquals(activity.getColor(R.color.green_yes), arrowColor())
        assertEquals(View.GONE, guide.visibility)
        assertFalse(hint.isShown)
        controller.pause()
        assertTrue(!sensors.hasListener(activity))
        assertFalse(arrow.isShown)
        controller.resume()
        main.idle()
        simulateFix(32.68430, 35.386715, 4f)
        assertTrue(arrow.isShown)
        assertNull(arrowColor())
        assertFalse(hint.isShown)
    }

    @Test
    @Config(qualifiers = "iw-rIL")
    fun tiltHintRecoversAndCannotOverrideAnUncertainLocation() {
        val rotation = ShadowSensor.newInstance(Sensor.TYPE_ROTATION_VECTOR)
        shadowOf(activity.getSystemService(SensorManager::class.java)).addSensor(rotation)
        grantInSettings()
        simulateHarTavorFix()
        val arrow = activity.findViewById<View>(R.id.exitCompass)
        val guide = activity.findViewById<CalibrationGuideView>(R.id.calibrationGuide)
        val hint = activity.findViewById<TextView>(R.id.compassHint)
        val bearing = activity.findViewById<TextView>(R.id.targetBearing)
        val upright = floatArrayOf(0.70710677f, 0f, 0f, 0.70710677f)
        sendReading(rotation, values = upright)
        assertTrue(bearing.isShown)
        assertTrue(arrow.isShown)
        assertNull(arrowColor())
        assertEquals(View.GONE, guide.visibility)
        assertTrue(hint.isShown)
        assertTrue(hint.text.contains("אופקי"))
        sendReading(rotation)
        main.idleFor(500, TimeUnit.MILLISECONDS)
        sendReading(rotation)
        assertTrue(arrow.isShown)
        assertFalse(hint.isShown)

        sendReading(rotation, SensorManager.SENSOR_STATUS_UNRELIABLE)
        assertTrue(arrow.isShown)
        assertNull(arrowColor())
        assertTrue(guide.isShown)
        assertTrue(hint.text.contains("מצפן"))
        main.idleFor(6, TimeUnit.SECONDS)
        simulateFix(32.68072, 35.38483, 10f)
        sendReading(rotation, values = upright)
        assertFalse(bearing.isShown)
        assertFalse(arrow.isShown)
        assertEquals(View.GONE, guide.visibility)
        assertFalse(hint.isShown)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.caveat).visibility)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land")
    fun landscapeCanScrollToTheCompassAndFireRangeStatus() {
        val sensors = shadowOf(activity.getSystemService(SensorManager::class.java))
        val rotation = ShadowSensor.newInstance(Sensor.TYPE_ROTATION_VECTOR)
        sensors.addSensor(rotation)
        grantInSettings()
        simulateHarTavorFix()
        sendReading(rotation)
        val compass = activity.findViewById<View>(R.id.compassRow)
        val range = activity.findViewById<View>(R.id.fireRangeDetail)
        val scroll = compass.parent.parent as ScrollView
        assertEquals(View.VISIBLE, compass.visibility)
        assertTrue(scroll.canScrollVertically(1))
        assertTrue(range.top >= compass.bottom)
        assertTrue(activity.findViewById<View>(R.id.coords).top >= range.bottom)
        main.idleFor(6, TimeUnit.SECONDS)
        simulateFix(32.68072, 35.38483, 10f)
        assertEquals(View.GONE, compass.visibility)
    }
}
