package dev.ridehailing.mobile.debug

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import dev.ridehailing.mobile.RideHailingApp
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.platform.permission.PermissionCoordinator
import dev.ridehailing.mobile.service.LocationForegroundService
import kotlinx.coroutines.launch

/**
 * Debug-only harness activity for verifying Android platform location, permission,
 * notification, and foreground-service behavior without production auth role bypass.
 *
 * Excluded from release builds (located in app/src/debug).
 */
// registerForActivityResult here is the androidx.activity ComponentActivity
// API (project has no androidx.fragment dependency at all, so the
// InvalidFragmentVersionForActivityResult version lookup cannot succeed).
@SuppressLint("InvalidFragmentVersionForActivityResult")
class DriverPlatformHarnessActivity : ComponentActivity() {

    private val permissionCoordinator = PermissionCoordinator()
    private var notificationGranted by mutableStateOf(false)
    private var locationServiceState by mutableStateOf<LocationServiceState>(LocationServiceState.Disabled)

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val fineGranted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarseGranted = results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        val rationale = shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) ||
            shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
        permissionCoordinator.onPermissionResult(coarseGranted, fineGranted, rationale)
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        notificationGranted = isGranted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshPlatformStates()

        setContent {
            RideHailingTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val locationPermissionState by permissionCoordinator.permissionState.collectAsState()
                    val isServiceRunning by LocationForegroundService.isServiceRunning.collectAsState()
                    val latestLocation by LocationForegroundService.latestLocation.collectAsState()

                    HarnessScreen(
                        locationPermissionState = locationPermissionState,
                        notificationGranted = notificationGranted,
                        locationServiceState = locationServiceState,
                        isServiceRunning = isServiceRunning,
                        latestLocation = latestLocation,
                        onRequestLocationPermission = {
                            permissionCoordinator.markRequestInitiated()
                            locationPermissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        },
                        onRequestNotificationPermission = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onOpenLocationSettings = {
                            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                        },
                        onOpenAppSettings = {
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.fromParts("package", packageName, null)
                            }
                            startActivity(intent)
                        },
                        onStartForegroundService = {
                            LocationForegroundService.start(this)
                        },
                        onStopForegroundService = {
                            LocationForegroundService.stop(this)
                        },
                        onRefresh = {
                            refreshPlatformStates()
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPlatformStates()
    }

    private fun refreshPlatformStates() {
        // Location permissions
        val fineGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val rationale = shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) ||
            shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
        permissionCoordinator.checkPermission(coarseGranted, fineGranted, rationale)

        // Notification permission
        notificationGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        // Location services (queried via domain checker on background scope)
        val app = application as? RideHailingApp
        val checker = app?.container?.locationServicesChecker
        lifecycleScope.launch {
            val isEnabled = checker?.isLocationEnabled() ?: false
            locationServiceState = if (isEnabled) LocationServiceState.Enabled else LocationServiceState.Disabled
        }
    }
}

@Composable
private fun HarnessScreen(
    locationPermissionState: PermissionState,
    notificationGranted: Boolean,
    locationServiceState: LocationServiceState,
    isServiceRunning: Boolean,
    latestLocation: LocationSample?,
    onRequestLocationPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onStartForegroundService: () -> Unit,
    onStopForegroundService: () -> Unit,
    onRefresh: () -> Unit
) {
    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Driver Platform Harness",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Debug tool for testing Member D Week 4 platform layer interactions (OS permissions, location services, and foreground service).",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Dimension 1: Location Permission
            PlatformCard(title = "1. Location Permission") {
                Text(
                    text = "Status: ${locationPermissionState::class.simpleName ?: locationPermissionState.toString()}",
                    fontWeight = FontWeight.SemiBold
                )
                when (locationPermissionState) {
                    is PermissionState.Granted -> Text("Precision: ${locationPermissionState.precision}")
                    is PermissionState.PermanentlyDenied -> Text("Permanently denied: app settings required to grant.")
                    else -> Text("Not determined / Denied: user can be prompted directly.")
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onRequestLocationPermission) {
                        Text("Request Permission")
                    }
                    OutlinedButton(onClick = onOpenAppSettings) {
                        Text("App Settings")
                    }
                }
            }

            // Dimension 2: Notification Permission
            PlatformCard(title = "2. Notification Permission (API 33+)") {
                Text(
                    text = "Status: ${if (notificationGranted) "Granted" else "Denied"}",
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Note: FGS will still run if notifications are denied, but ongoing notification won't appear in tray.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = onRequestNotificationPermission,
                    enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationGranted
                ) {
                    Text("Request Notification Permission")
                }
            }

            // Dimension 3: Location Service State
            PlatformCard(title = "3. Location Services (GPS/Provider)") {
                Text(
                    text = "Status: $locationServiceState",
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(onClick = onOpenLocationSettings) {
                    Text("Open Location Settings")
                }
            }

            // Dimension 4: Foreground Service & Tracking
            PlatformCard(title = "4. Location Foreground Service") {
                Text(
                    text = "FGS Running: $isServiceRunning",
                    fontWeight = FontWeight.Bold,
                    color = if (isServiceRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onStartForegroundService,
                        enabled = !isServiceRunning
                    ) {
                        Text("Start FGS")
                    }
                    Button(
                        onClick = onStopForegroundService,
                        enabled = isServiceRunning,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error
                        )
                    ) {
                        Text("Stop FGS")
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Latest Location Sample:",
                    fontWeight = FontWeight.SemiBold
                )
                if (latestLocation != null) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("Latitude: ${latestLocation.latitude}", fontFamily = FontFamily.Monospace)
                            Text("Longitude: ${latestLocation.longitude}", fontFamily = FontFamily.Monospace)
                            Text("Accuracy: ${latestLocation.accuracyMeters}m", fontFamily = FontFamily.Monospace)
                            Text("Session: ${latestLocation.deviceSessionId}", fontFamily = FontFamily.Monospace)
                            Text("Sequence: ${latestLocation.sequenceNo}", fontFamily = FontFamily.Monospace)
                            Text("CapturedAt: ${latestLocation.capturedAt}ms", fontFamily = FontFamily.Monospace)
                            Text("MessageId: ${latestLocation.messageId}", fontFamily = FontFamily.Monospace)
                        }
                    }
                } else {
                    Text(
                        text = "No samples received yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            OutlinedButton(
                onClick = onRefresh,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Refresh All Statuses")
            }
        }
    }
}

@Composable
private fun PlatformCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            HorizontalDivider()
            content()
        }
    }
}
