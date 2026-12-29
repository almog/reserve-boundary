package com.reserveboundary

import android.Manifest
import android.content.Intent
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.reserveboundary.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * UI states. We enumerate them up-front so the view logic is a single `render(state)`
 * call rather than scattered if/else chains.
 */
sealed class UiState {
    object LoadingData : UiState()
    data class LoadFailed(val message: String) : UiState()
    object NeedsPermission : UiState()
    object PermissionPermanentlyDenied : UiState()
    object LocationDisabled : UiState()
    object WaitingForFix : UiState()
    data class FixFailed(val message: String?) : UiState()
    data class HasFix(
        val reserveMatches: List<ReserveIndex.Match>,
        val fireRangeMatches: List<FireRangeIndex.Match>,
        val lat: Double,
        val lon: Double,
        val accuracyMeters: Float?,
        val fireRangeBoundaryMeters: Float?,
        val exitPoint: ReserveIndex.ExitPoint? = null,
        val nearbyReserve: ReserveIndex.NearbyReserve? = null,
    ) : UiState() {
        // Compare unrounded distances on either side of each boundary independently.
        private fun uncertain(distance: Float?) =
            accuracyMeters == null || distance == null || distance <= accuracyMeters

        val reserveUncertain = uncertain(exitPoint?.distanceMeters ?: nearbyReserve?.distanceMeters)
        val fireRangeUncertain = uncertain(fireRangeBoundaryMeters)

        // The map bearing is usable even when the phone has no reliable heading.
        val trueBearing: Float? = when {
            reserveUncertain -> null
            exitPoint != null -> bearingTo(exitPoint.lat, exitPoint.lon)
            nearbyReserve != null -> bearingTo(nearbyReserve.lat, nearbyReserve.lon)
            else -> null
        }

        private fun bearingTo(targetLat: Double, targetLon: Double): Float? {
            val results = FloatArray(2)
            Location.distanceBetween(lat, lon, targetLat, targetLon, results)
            return results[1].takeIf { results[0] > 0f && it.isFinite() }
        }
    }
}

private data class BoundaryIndexes(
    val reserveIndex: ReserveIndex,
    val fireRangeIndex: FireRangeIndex,
)

class MainActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var locationHelper: LocationHelper
    private lateinit var sensorManager: SensorManager

    private lateinit var indexes: BoundaryIndexes
    private var permissionDeniedPermanently = false
    private val hebrew: Boolean
        get() = AppLanguage.isHebrew(resources.configuration.locales[0]?.language)

    private var trueBearing: Float? = null
    private var heading = CompassHeading()
    private var displayedCompassStatus = CompassHeading.Status.WAITING
    private var declination = 0f
    private var locationJob: Job? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        permissionDeniedPermanently = grants.isNotEmpty() && grants.values.none { it } &&
            !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) &&
            !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (::indexes.isInitialized) startLocationUpdates()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("permissionDeniedPermanently", permissionDeniedPermanently)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        permissionDeniedPermanently = savedInstanceState?.getBoolean("permissionDeniedPermanently") == true
        binding.root.layoutDirection = if (hebrew) {
            View.LAYOUT_DIRECTION_RTL
        } else {
            View.LAYOUT_DIRECTION_LTR
        }

        locationHelper = LocationHelper(this)
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        setupLanguagePicker()

        loadIndex()
    }

    private fun loadIndex() {
        render(UiState.LoadingData)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    BoundaryIndexes(
                        reserveIndex = ReserveIndex.loadFromAssets(this@MainActivity),
                        fireRangeIndex = FireRangeIndex.loadFromAssets(this@MainActivity),
                    )
                }
            }
            result.onSuccess {
                indexes = it
                startLocationUpdates()
            }.onFailure { t ->
                render(UiState.LoadFailed(t.message ?: t.javaClass.simpleName))
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val rotation = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: return
        if (sensorManager.registerListener(this, rotation, SensorManager.SENSOR_DELAY_UI)) {
            // Rotation vectors may report HIGH even when the magnetometer needs calibration.
            sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let {
                sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
            }
        }
    }

    override fun onPause() {
        sensorManager.unregisterListener(this)
        heading = CompassHeading()
        setCompassTarget(null)
        super.onPause()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_MAGNETIC_FIELD) {
            // A first reading of UNRELIABLE may arrive without a change callback.
            onAccuracyChanged(event.sensor, event.accuracy)
            return
        }
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        val rotation = binding.root.display?.rotation ?: return
        heading.onRotationVector(event.values, rotation, event.accuracy)
        updateCompass()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        val before = heading.status
        heading.onAccuracyChanged(sensor?.type ?: return, accuracy)
        if (heading.status != before) updateCompass()
    }

    private fun setCompassTarget(fix: UiState.HasFix?) {
        val bearing = fix?.trueBearing
        trueBearing = bearing
        val showDial = bearing != null
        if (binding.compassRow.isVisible != showDial) {
            // A centered chain would move the dial vertically as the guide comes and goes.
            binding.question.updateLayoutParams<ConstraintLayout.LayoutParams> {
                verticalBias = if (showDial) 0f else 0.5f
            }
            binding.compassRow.isVisible = showDial
        }
        if (bearing == null) {
            binding.targetBearing.text = null
            binding.targetBearing.contentDescription = null
        } else {
            declination = GeomagneticField(
                fix.lat.toFloat(), fix.lon.toFloat(), 0f, System.currentTimeMillis()
            ).declination
            val point = compassPoint(bearing)
            val degrees = bearingDegrees(bearing)
            binding.targetBearing.text = getString(R.string.compass_bearing, point, degrees)
            val label = if (fix.exitPoint != null) R.string.bearing_to_exit else R.string.bearing_to_boundary
            binding.targetBearing.contentDescription = getString(label, point, degrees)
        }
        updateCompass()
    }

    private fun updateCompass() {
        val bearing = trueBearing
        val status = if (bearing == null) CompassHeading.Status.WAITING else heading.status
        if (bearing != null) {
            // Convert only the sensor heading to true north. The map bearing is already true.
            val trueHeading = heading.degrees?.plus(declination)
            binding.exitCompass.setDirection(bearing, trueHeading, status == CompassHeading.Status.LOW)
        }

        if (status == displayedCompassStatus) return
        displayedCompassStatus = status
        val calibrating = status == CompassHeading.Status.LOW || status == CompassHeading.Status.UNRELIABLE
        binding.northUp.isVisible = !status.showsArrow
        binding.calibrationGuide.isVisible = calibrating
        val hint = when (status) {
            CompassHeading.Status.TILTED -> getString(R.string.compass_tilted)
            CompassHeading.Status.UNRELIABLE -> getString(R.string.compass_unreliable)
            CompassHeading.Status.LOW -> getString(R.string.compass_low_accuracy)
            else -> null
        }
        binding.compassHint.text = hint
        binding.compassHelp.isVisible = hint != null
    }

    private fun permissionState(): UiState =
        if (permissionDeniedPermanently) UiState.PermissionPermanentlyDenied else UiState.NeedsPermission

    private fun startLocationUpdates() {
        locationJob?.cancel()
        locationJob = lifecycleScope.launch {
            // Recheck permission and discard the previous verdict on each return
            // from the background, the permission dialog, or system settings.
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (!locationHelper.hasAnyLocationPermission()) {
                    render(permissionState())
                    return@repeatOnLifecycle
                }
                permissionDeniedPermanently = false
                render(UiState.WaitingForFix)
                locationHelper.locationUpdates().collectLatest { result ->
                    val newState = when (result) {
                        is LocationResult.PermissionMissing -> permissionState()
                        is LocationResult.LocationDisabled -> UiState.LocationDisabled
                        is LocationResult.Error -> UiState.FixFailed(result.message)
                        is LocationResult.Ok -> withContext(Dispatchers.Default) {
                            lookup(result.location)
                        }
                    }
                    render(newState)
                }
            }
        }
    }

    private fun lookup(loc: Location): UiState.HasFix {
        val lon = loc.longitude
        val lat = loc.latitude
        val reserves = indexes.reserveIndex
        val matches = reserves.query(lon, lat)
        return UiState.HasFix(
            reserveMatches = matches,
            fireRangeMatches = indexes.fireRangeIndex.query(lon, lat),
            lat = lat,
            lon = lon,
            accuracyMeters = loc.horizontalAccuracyMeters,
            fireRangeBoundaryMeters = indexes.fireRangeIndex.nearestBoundaryMeters(lon, lat),
            exitPoint = if (matches.isNotEmpty()) reserves.nearestExit(lon, lat) else null,
            nearbyReserve = if (matches.isEmpty()) reserves.nearestReserve(lon, lat) else null,
        )
    }

    private fun render(newState: UiState) {
        val v = binding
        v.spinner.visibility = View.GONE
        v.primaryButton.visibility = View.GONE
        v.caveat.visibility = View.GONE
        v.fireRangeDetail.visibility = View.GONE
        v.coords.text = ""
        v.verdict.contentDescription = null

        when (newState) {
            is UiState.LoadingData -> {
                v.verdict.text = ""
                v.detail.text = getString(R.string.loading_data)
                v.spinner.visibility = View.VISIBLE
            }
            is UiState.LoadFailed -> {
                v.verdict.text = ""
                v.detail.text = getString(R.string.load_failed, newState.message)
                v.primaryButton.text = getString(R.string.retry)
                v.primaryButton.visibility = View.VISIBLE
                v.primaryButton.setOnClickListener { loadIndex() }
            }
            is UiState.NeedsPermission -> {
                v.verdict.text = ""
                v.detail.text = getString(R.string.permission_rationale)
                v.primaryButton.text = getString(R.string.grant_permission)
                v.primaryButton.visibility = View.VISIBLE
                v.primaryButton.setOnClickListener {
                    permissionLauncher.launch(arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    ))
                }
            }
            is UiState.PermissionPermanentlyDenied -> {
                v.verdict.text = ""
                v.detail.text = getString(R.string.permission_denied)
                v.primaryButton.text = getString(R.string.open_settings)
                v.primaryButton.visibility = View.VISIBLE
                v.primaryButton.setOnClickListener {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.fromParts("package", packageName, null))
                    startActivity(intent)
                }
            }
            is UiState.LocationDisabled -> {
                v.verdict.text = ""
                v.detail.text = getString(R.string.location_disabled)
                v.primaryButton.text = getString(R.string.open_settings)
                v.primaryButton.visibility = View.VISIBLE
                v.primaryButton.setOnClickListener {
                    startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                }
            }
            is UiState.WaitingForFix -> {
                v.verdict.text = ""
                v.detail.text = getString(R.string.waiting_for_fix)
                v.spinner.visibility = View.VISIBLE
            }
            is UiState.FixFailed -> {
                v.verdict.text = ""
                val message = getString(R.string.fix_timeout)
                v.detail.text = newState.message?.let {
                    getString(R.string.fix_timeout_with_reason, message, it)
                } ?: message
                v.primaryButton.text = getString(R.string.retry)
                v.primaryButton.visibility = View.VISIBLE
                v.primaryButton.setOnClickListener { startLocationUpdates() }
            }
            is UiState.HasFix -> renderFix(newState)
        }
        setCompassTarget(newState as? UiState.HasFix)
    }

    private fun renderFix(s: UiState.HasFix) {
        val v = binding
        renderReserveFix(s)
        renderFireRangeStatus(s)

        val accuracy = s.accuracyMeters
        v.coords.text = if (accuracy == null) {
            String.format(Locale.US, "%.5f, %.5f", s.lat, s.lon)
        } else {
            String.format(Locale.US, "%.5f, %.5f  (±%dm)", s.lat, s.lon, ceil(accuracy).toInt())
        }

        val warning = when {
            accuracy == null -> R.string.accuracy_unavailable
            s.reserveUncertain || s.fireRangeUncertain -> R.string.boundary_caveat
            accuracy > 30f -> R.string.accuracy_caveat
            else -> return
        }
        v.caveat.setText(warning)
        v.caveat.visibility = View.VISIBLE
    }

    private fun renderReserveFix(s: UiState.HasFix) {
        val v = binding
        if (s.reserveUncertain) {
            v.verdict.setText(R.string.uncertain_verdict)
            v.verdict.contentDescription = getString(R.string.uncertain_description)
            v.verdict.setTextColor(ContextCompat.getColor(this, R.color.amber_warn))
        } else if (s.reserveMatches.isEmpty()) {
            v.verdict.text = getString(R.string.no_not_in_reserve)
            v.verdict.setTextColor(ContextCompat.getColor(this, R.color.red_no))
        } else {
            v.verdict.text = getString(R.string.yes_in_reserve)
            v.verdict.setTextColor(ContextCompat.getColor(this, R.color.green_yes))
        }

        if (s.reserveMatches.isEmpty()) {
            s.nearbyReserve?.let { nr ->
                val label = featureTypeLabel(nr.type)
                val displayName = reserveDisplayName(nr.name, nr.nameEn)
                val formatted = formatDistance(nr.distanceMeters)
                v.detail.text = getString(R.string.nearest_reserve, formatted, label, displayName)
            } ?: run {
                v.detail.text = getString(R.string.not_in_any_reserve)
            }
        } else {
            val lines = s.reserveMatches.map { m ->
                val label = featureTypeLabel(m.type)
                val displayName = reserveDisplayName(m.name, m.nameEn)
                "$label: $displayName"
            }
            val exitLine = s.exitPoint?.let { ep ->
                val formatted = formatDistance(ep.distanceMeters)
                getString(if (s.reserveUncertain) R.string.nearest_boundary else R.string.nearest_exit, formatted)
            }
            v.detail.text = if (exitLine != null) {
                (lines + "" + exitLine).joinToString("\n")
            } else {
                lines.joinToString("\n")
            }
        }
    }

    private fun renderFireRangeStatus(s: UiState.HasFix) {
        val v = binding
        v.fireRangeDetail.visibility = View.VISIBLE
        if (s.fireRangeMatches.isEmpty() && !s.fireRangeUncertain) {
            v.fireRangeDetail.text = getString(R.string.fire_range_status_clear)
            v.fireRangeDetail.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            return
        }

        val matches = s.fireRangeMatches.joinToString("\n\n") { match ->
            val name = match.name.ifBlank { getString(R.string.unnamed_fire_range) }
            if (match.remarks.isBlank()) {
                name
            } else {
                getString(R.string.fire_range_match_with_remarks, name, match.remarks)
            }
        }
        v.fireRangeDetail.text = if (s.fireRangeUncertain) {
            getString(R.string.fire_range_status_uncertain, matches).trimEnd()
        } else {
            getString(R.string.fire_range_status_inside, matches)
        }
        v.fireRangeDetail.setTextColor(ContextCompat.getColor(this, R.color.amber_warn))
    }

    private fun featureTypeLabel(type: ReserveIndex.Type): String =
        getString(
            if (type == ReserveIndex.Type.PARK) {
                R.string.feature_type_national_park
            } else {
                R.string.feature_type_nature_reserve
            }
        )

    private fun setupLanguagePicker() {
        binding.languageOptions.check(if (hebrew) R.id.languageHebrew else R.id.languageEnglish)
        binding.languageOptions.setOnCheckedChangeListener { _, checkedId ->
            when (checkedId) {
                R.id.languageHebrew -> AppLanguage.setLanguage(AppLanguage.HEBREW)
                R.id.languageEnglish -> AppLanguage.setLanguage(AppLanguage.ENGLISH)
            }
        }
    }

    private fun reserveDisplayName(nameHe: String, nameEn: String): String {
        val primary = if (hebrew) nameHe else nameEn
        val fallback = if (hebrew) nameEn else nameHe
        return primary.ifBlank { fallback }.ifBlank { getString(R.string.unnamed_reserve) }
    }

    private fun formatDistance(distanceMeters: Float): String =
        if (distanceMeters >= 1000f) {
            getString(R.string.distance_kilometers, distanceMeters / 1000f)
        } else {
            getString(R.string.distance_meters, distanceMeters.roundToInt())
        }
}
