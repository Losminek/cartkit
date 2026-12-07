package cz.cartkit.app.reminders.nearby

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.CancellationSignal
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import cz.cartkit.shared.reminder.Coordinates
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

internal data class LocationFix(val point: Coordinates, val accuracyM: Double)

internal interface LocationPort {
    fun precise(): Boolean
    suspend fun current(): LocationFix?
}

@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
internal fun supportsHighAccuracyRequest(sdkInt: Int = Build.VERSION.SDK_INT) = sdkInt >= Build.VERSION_CODES.S

internal class AndroidLocationPort(private val context: Context) : LocationPort {
    override fun precise() = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

    override suspend fun current(): LocationFix? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        val provider = listOf("fused", LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .firstOrNull { LocationManagerCompat.hasProvider(manager, it) && manager.isProviderEnabled(it) } ?: return null
        return suspendCancellableCoroutine { result ->
            val signal = CancellationSignal()
            result.invokeOnCancellation { signal.cancel() }
            val onLocation: (Location?) -> Unit = { location ->
                val fix = location?.takeIf { it.hasAccuracy() }?.let {
                    LocationFix(Coordinates(it.latitude, it.longitude), it.accuracy.toDouble())
                }
                result.resume(fix)
            }
            if (supportsHighAccuracyRequest()) {
                val request = LocationRequest.Builder(0L)
                    .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                    .setDurationMillis(20_000L)
                    .build()
                manager.getCurrentLocation(provider, request, signal, context.mainExecutor, onLocation)
            } else {
                LocationManagerCompat.getCurrentLocation(manager, provider, signal, context.mainExecutor, onLocation)
            }
        }
    }
}
