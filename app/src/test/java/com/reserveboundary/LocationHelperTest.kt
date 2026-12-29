package com.reserveboundary

import android.Manifest
import android.app.Application
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocationHelperTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val manager = shadowOf(app.getSystemService(LocationManager::class.java))
    private val gps = LocationManager.GPS_PROVIDER
    private val network = LocationManager.NETWORK_PROVIDER
    private val helper = LocationHelper(app)

    @Before fun setup() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        manager.setLocationEnabled(true)
        manager.setProviderEnabled(gps, true)
        manager.setProviderEnabled(network, true)
        SystemClock.sleep(60_000)
    }

    private fun fix(lat: Double, ageMs: Long = 0) = Location(gps).apply {
        latitude = lat
        longitude = 35.0
        accuracy = 3f
        time = System.currentTimeMillis() - ageMs
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos() - ageMs * 1_000_000L
    }

    private fun networkFix(lat: Double, accuracyMeters: Float) = fix(lat).apply {
        provider = network
        accuracy = accuracyMeters
    }

    @Test fun ignoresStaleCacheAndKeepsListeningUntilCancelled() = runTest {
        manager.simulateLocation(fix(30.0, 50_000))
        val results = mutableListOf<LocationResult>()
        val job = launch { helper.locationUpdates().toList(results) }
        runCurrent()
        assertTrue(results.toString(), results.isEmpty())
        assertEquals(1, manager.getLocationRequests(gps).size)

        for (lat in listOf(31.0, 32.0)) {
            SystemClock.sleep(6_000)
            manager.simulateLocation(fix(lat))
            shadowOf(Looper.getMainLooper()).idle()
            runCurrent()
        }
        assertEquals(listOf(31.0, 32.0), results.map { (it as LocationResult.Ok).location.latitude })
        job.cancelAndJoin()
        assertTrue(manager.getLocationRequests(gps).isEmpty())
        assertTrue(manager.getLocationRequests(network).isEmpty())
    }

    @Test fun expiresFromFixTimeAndIgnoresOlderDeliveries() = runTest {
        val results = mutableListOf<LocationResult>()
        val job = launch { helper.locationUpdates().toList(results) }
        runCurrent()
        // Bypass the provider's own filtering to deliver stale callbacks directly.
        @Suppress("DEPRECATION")
        val listener = manager.getLocationUpdateListeners(gps).single()
        listener.onLocationChanged(fix(30.0, 40_000))
        listener.onLocationChanged(fix(31.0, 10_000))
        listener.onLocationChanged(fix(32.0, 15_000))
        advanceTimeBy(19_999)
        assertEquals(31.0, (results.single() as LocationResult.Ok).location.latitude, 0.0)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(LocationResult.Error(), results.last())
        assertTrue(job.isCompleted)
        assertTrue(manager.getLocationRequests(gps).isEmpty())
    }

    @Test fun poorNetworkFixCannotDisplaceFreshGpsButCanTakeOverWhenGpsStops() = runTest {
        val results = mutableListOf<LocationResult>()
        val job = launch { helper.locationUpdates().toList(results) }
        runCurrent()
        fun deliver(location: Location) {
            manager.simulateLocation(location)
            shadowOf(Looper.getMainLooper()).idle()
            runCurrent()
        }
        deliver(fix(32.6812))
        SystemClock.sleep(1_000)
        deliver(networkFix(32.6805, 300f))
        assertEquals(listOf(32.6812), results.map { (it as LocationResult.Ok).location.latitude })

        SystemClock.sleep(10_000)
        deliver(networkFix(32.6801, 300f))
        assertEquals(listOf(gps, network), results.map { (it as LocationResult.Ok).location.provider })
        job.cancelAndJoin()
    }

    @Test fun betterNetworkFixCanReplaceGpsImmediately() = runTest {
        val results = mutableListOf<LocationResult>()
        val job = launch { helper.locationUpdates().toList(results) }
        runCurrent()
        manager.simulateLocation(fix(32.0).apply { accuracy = 100f })
        SystemClock.sleep(1_000)
        manager.simulateLocation(networkFix(32.1, 20f))
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(listOf(gps, network), results.map { (it as LocationResult.Ok).location.provider })
        job.cancelAndJoin()
    }

    @Test fun ignoredNetworkFixDoesNotRefreshGpsExpiry() = runTest {
        val results = mutableListOf<LocationResult>()
        val job = launch { helper.locationUpdates().toList(results) }
        runCurrent()
        manager.simulateLocation(fix(32.0))
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        advanceTimeBy(1_000)
        SystemClock.sleep(1_000)
        manager.simulateLocation(networkFix(32.1, 0f))
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        advanceTimeBy(LocationHelper.MAX_AGE_MS - 1_000)
        runCurrent()
        assertEquals(2, results.size)
        assertEquals(LocationResult.Error(), results.last())
        assertTrue(job.isCompleted)
    }

    @Test fun noFixTimesOutAndReleasesListeners() = runTest {
        val results = mutableListOf<LocationResult>()
        val job = launch { helper.locationUpdates().toList(results) }
        advanceTimeBy(LocationHelper.MAX_AGE_MS)
        runCurrent()
        assertEquals(listOf(LocationResult.Error()), results)
        assertTrue(job.isCompleted)
        assertTrue(manager.getLocationRequests(gps).isEmpty())
    }

    @Test fun approximatePermissionUsesNetworkOnly() = runTest {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val job = launch { helper.locationUpdates().toList() }
        runCurrent()
        assertTrue(manager.getLocationRequests(gps).isEmpty())
        assertEquals(1, manager.getLocationRequests(network).size)
        job.cancelAndJoin()
    }

    @Test fun missingPermissionsAndDisabledLocationAreTerminalStates() = runTest {
        manager.setLocationEnabled(false)
        assertEquals(listOf(LocationResult.LocationDisabled), helper.locationUpdates().toList())
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        assertEquals(listOf(LocationResult.PermissionMissing), helper.locationUpdates().toList())
    }
}
