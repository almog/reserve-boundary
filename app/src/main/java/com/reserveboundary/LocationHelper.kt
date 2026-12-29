package com.reserveboundary

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult as GmsLocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

sealed class LocationResult {
    data class Ok(val location: Location) : LocationResult()
    object PermissionMissing : LocationResult()
    object LocationDisabled : LocationResult()
    data class Error(val message: String? = null) : LocationResult()
}

internal val Location.horizontalAccuracyMeters: Float?
    get() = accuracy.takeIf { hasAccuracy() && it.isFinite() && it > 0f }

class LocationHelper(private val ctx: Context) {
    private val manager = ctx.getSystemService(LocationManager::class.java)

    private fun hasFinePermission(): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun hasAnyLocationPermission(): Boolean =
        hasFinePermission() ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

    private fun unavailable(): LocationResult? = when {
        !hasAnyLocationPermission() -> LocationResult.PermissionMissing
        !LocationManagerCompat.isLocationEnabled(manager) -> LocationResult.LocationDisabled
        else -> null
    }

    private fun playServicesAvailable(): Boolean =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(ctx) ==
            ConnectionResult.SUCCESS

    private fun Location.shouldReplace(previous: Location): Boolean {
        val elapsedNanos = elapsedRealtimeNanos - previous.elapsedRealtimeNanos
        if (elapsedNanos <= 0) return false

        // Android's GPS and network callbacks arrive independently. Give GPS two
        // normal update intervals before accepting a less accurate network fix.
        if (previous.provider != LocationManager.GPS_PROVIDER ||
            provider != LocationManager.NETWORK_PROVIDER ||
            elapsedNanos / 1_000_000L >= GPS_PREFERENCE_MS
        ) return true

        val gpsAccuracy = previous.horizontalAccuracyMeters ?: return true
        val networkAccuracy = horizontalAccuracyMeters ?: return false
        return networkAccuracy <= gpsAccuracy
    }

    @SuppressLint("MissingPermission")
    fun locationUpdates(intervalMs: Long = 5_000L): Flow<LocationResult> = callbackFlow<LocationResult> {
        fun finish(result: LocationResult) {
            trySend(result)
            close()
        }

        unavailable()?.let {
            finish(it)
            return@callbackFlow
        }

        // Use the monotonic fix timestamp for both providers. Delayed or repeated
        // callbacks must never extend the lifetime of an old verdict.
        var lastFix: Location? = null
        var timeout: Job? = null
        fun expireAfter(ms: Long) {
            timeout?.cancel()
            timeout = launch {
                delay(ms)
                finish(unavailable() ?: LocationResult.Error())
            }
        }
        fun onFix(location: Location) {
            val timestamp = location.elapsedRealtimeNanos
            val age = (SystemClock.elapsedRealtimeNanos() - timestamp) / 1_000_000L
            if (age !in 0 until MAX_AGE_MS) return
            val previous = lastFix
            if (previous != null && !location.shouldReplace(previous)) return
            lastFix = location
            trySend(LocationResult.Ok(location))
            expireAfter(MAX_AGE_MS - age)
        }

        var unregister: () -> Unit = {}
        try {
            expireAfter(MAX_AGE_MS)
            if (playServicesAvailable()) {
                val client = LocationServices.getFusedLocationProviderClient(ctx)
                val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
                    .setMinUpdateIntervalMillis(intervalMs / 2)
                    .setMaxUpdateAgeMillis(0)
                    .build()
                val callback = object : LocationCallback() {
                    override fun onLocationResult(result: GmsLocationResult) {
                        result.lastLocation?.let(::onFix)
                    }
                }
                unregister = { client.removeLocationUpdates(callback) }
                client.requestLocationUpdates(request, callback, Looper.getMainLooper())
                    .addOnFailureListener { close(it) }
                    .addOnCanceledListener { finish(LocationResult.Error()) }
            } else {
                val fine = hasFinePermission()
                val providers = manager.getProviders(true).filter {
                    it == LocationManager.NETWORK_PROVIDER || (fine && it == LocationManager.GPS_PROVIDER)
                }
                if (providers.isEmpty()) {
                    finish(LocationResult.Error())
                    return@callbackFlow
                }
                val listener = object : LocationListenerCompat {
                    override fun onLocationChanged(location: Location) = onFix(location)
                    override fun onProviderDisabled(provider: String) {
                        if (providers.none { manager.isProviderEnabled(it) }) {
                            finish(unavailable() ?: LocationResult.Error())
                        }
                    }
                }
                unregister = { manager.removeUpdates(listener) }
                for (provider in providers) {
                    manager.requestLocationUpdates(provider, intervalMs, 0f, listener, Looper.getMainLooper())
                }
            }
            awaitClose()
        } finally {
            timeout?.cancel()
            unregister()
        }
    }.catch { error ->
        if (error !is Exception) throw error
        emit(unavailable() ?: LocationResult.Error(error.message))
    }

    companion object {
        const val MAX_AGE_MS = 30_000L
        private const val GPS_PREFERENCE_MS = 10_000L
    }
}
