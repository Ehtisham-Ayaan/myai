package com.ehti.petpal

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import kotlin.math.round

/** Finds the phone's approximate place and names it: a city or area, or rounded coordinates with a map link. */
@android.annotation.SuppressLint("MissingPermission") // checked first in find
class PlaceFinder(private val context: Context) {
  private val main = Handler(Looper.getMainLooper())

  /** Calls [done] once on the main thread, with null when no place was found, unless [signal] is cancelled first. */
  fun find(signal: CancellationSignal, done: (String?) -> Unit) {
    val manager = context.getSystemService(LocationManager::class.java)
    if (manager == null || context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
      done(null)
      return
    }
    val enabled = manager.getProviders(true)
    val providers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      listOf(LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER)
    } else listOf(LocationManager.NETWORK_PROVIDER)
    val providerSignals = mutableListOf<CancellationSignal>()
    var settled = false
    var describing: Location? = null
    var describingStarted = false
    lateinit var lookupTimeout: Runnable
    lateinit var hardStop: Runnable
    fun settle(place: String?) {
      if (settled || signal.isCanceled) return
      settled = true
      main.removeCallbacks(lookupTimeout)
      main.removeCallbacks(hardStop)
      providerSignals.forEach { it.cancel() }
      done(place)
    }
    // Name the place once. If the geocoder fails, reuse the last name found near this spot.
    fun describe(location: Location?) {
      if (describingStarted || settled) return
      describingStarted = true
      main.removeCallbacks(lookupTimeout)
      providerSignals.forEach { it.cancel() }
      describing = location
      if (location == null) {
        settle(null)
        return
      }
      if (!Geocoder.isPresent()) {
        settle(describeLocation(cachedPlaceNear(location), location))
        return
      }
      geocode(location, signal) { place ->
        if (place != null) savePlace(place, location)
        settle(describeLocation(place ?: cachedPlaceNear(location), location))
      }
    }
    // A fresh fix often fails in Doze after a few repeats. Use Android's recent fix, labelled with its time.
    lookupTimeout = Runnable { describe(lastKnownLocation(manager)) }
    hardStop = Runnable { settle(describing?.let { describeLocation(cachedPlaceNear(it), it) }) }
    main.postDelayed(lookupTimeout, LOOKUP_TIMEOUT_MS)
    main.postDelayed(hardStop, HARD_TIMEOUT_MS)
    signal.setOnCancelListener {
      main.removeCallbacks(lookupTimeout)
      main.removeCallbacks(hardStop)
      providerSignals.forEach { it.cancel() }
    }
    requestScheduledSmsLocation<Location>(providers.filter { it in enabled }, { provider, received ->
      val providerSignal = CancellationSignal()
      providerSignals.add(providerSignal)
      try {
        manager.getCurrentLocation(provider, providerSignal, { main.post(it) }) { location ->
          if (!signal.isCanceled) received(location)
        }
      } catch (_: RuntimeException) {
        received(null)
      }
    }) { location -> if (!signal.isCanceled) describe(location ?: lastKnownLocation(manager)) }
  }

  private fun lastKnownLocation(manager: LocationManager): Location? {
    val providers = buildList {
      add(LocationManager.NETWORK_PROVIDER)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
      add(LocationManager.PASSIVE_PROVIDER)
    }
    val now = SystemClock.elapsedRealtimeNanos()
    val fixes = providers.mapNotNull { provider ->
      runCatching { manager.getLastKnownLocation(provider) }.getOrNull()?.let { (now - it.elapsedRealtimeNanos) / 1_000_000L to it }
    }
    return freshestScheduledSmsFix(fixes, LAST_KNOWN_MAX_AGE_MS)
  }

  private fun describeLocation(place: String?, location: Location): String {
    val ageMs = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000L
    val fixTime = DateFormat.getTimeFormat(context).format(Date(System.currentTimeMillis() - ageMs.coerceAtLeast(0L)))
    return describeScheduledSmsLocation(place, location.latitude, location.longitude, ageMs, fixTime)
  }

  private fun placeStorage() = context.getSharedPreferences("scheduled_sms_place", Context.MODE_PRIVATE)

  private fun cachedPlaceNear(location: Location): String? {
    val stored = placeStorage()
    val place = stored.getString("place", null) ?: return null
    val cached = ScheduledSmsPlace(
      place,
      stored.getString("latitude", null)?.toDoubleOrNull() ?: return null,
      stored.getString("longitude", null)?.toDoubleOrNull() ?: return null,
      stored.getLong("time", 0L),
    )
    return reusableScheduledSmsPlace(cached, location.latitude, location.longitude, System.currentTimeMillis())
  }

  private fun savePlace(place: String, location: Location) {
    placeStorage().edit().putString("place", place).putString("latitude", location.latitude.toString())
      .putString("longitude", location.longitude.toString()).putLong("time", System.currentTimeMillis()).apply()
  }

  @Suppress("DEPRECATION")
  private fun geocode(location: Location, signal: CancellationSignal, done: (String?) -> Unit) {
    val latitude = round(location.latitude * 100) / 100
    val longitude = round(location.longitude * 100) / 100
    val geocoder = Geocoder(context)
    fun postResult(address: Address?) {
      main.post {
        if (!signal.isCanceled) {
          val place = listOfNotNull(address?.subLocality, address?.locality ?: address?.subAdminArea)
            .map(String::trim).filter(String::isNotEmpty).distinct().joinToString(", ").ifBlank { null }
          done(place)
        }
      }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      try {
        geocoder.getFromLocation(latitude, longitude, 1, object : Geocoder.GeocodeListener {
          override fun onGeocode(addresses: MutableList<Address>) = postResult(addresses.firstOrNull())
          override fun onError(errorMessage: String?) = postResult(null)
        })
      } catch (_: RuntimeException) {
        postResult(null)
      }
    } else {
      legacyGeocoder.execute {
        if (!signal.isCanceled) {
          postResult(runCatching { geocoder.getFromLocation(latitude, longitude, 1)?.firstOrNull() }.getOrNull())
        }
      }
    }
  }

  companion object {
    private const val LOOKUP_TIMEOUT_MS = 25_000L
    // Stay inside ScheduledSms's 45 second watchdog, leaving time to geocode a last known fix.
    const val HARD_TIMEOUT_MS = 38_000L
    // On a moving train or bus an older fix can be far away. Older fixes are labelled with their time.
    private const val LAST_KNOWN_MAX_AGE_MS = 15 * 60_000L
    private val legacyGeocoder = Executors.newSingleThreadExecutor()
  }
}
