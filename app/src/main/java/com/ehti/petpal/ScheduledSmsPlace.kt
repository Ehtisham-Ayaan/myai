package com.ehti.petpal

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// The last place name that Android's geocoder returned for a scheduled SMS, with where and when it was found.
internal data class ScheduledSmsPlace(val place: String, val latitude: Double, val longitude: Double, val time: Long)

// A city or town name stays correct while the phone stays nearby, so a repeat can reuse it
// when the geocoder fails. Geocoding needs Google services and the network, and it fails more
// often in Doze than the location fix itself.
internal fun reusableScheduledSmsPlace(
  cached: ScheduledSmsPlace?, latitude: Double, longitude: Double, now: Long,
  maxAgeMs: Long = 6 * 60 * 60_000L, maxDistanceMeters: Double = 5_000.0,
): String? {
  if (cached == null || cached.place.isBlank()) return null
  val age = now - cached.time
  if (age < 0 || age > maxAgeMs) return null
  return cached.place.takeIf { distanceMeters(cached.latitude, cached.longitude, latitude, longitude) <= maxDistanceMeters }
}

// Choose the most recent location Android already has, if it is recent enough to describe where the phone is now.
// Each entry is a fix's age in milliseconds paired with the fix.
internal fun <T> freshestScheduledSmsFix(fixes: List<Pair<Long, T>>, maxAgeMs: Long): T? =
  fixes.filter { (age, _) -> age in 0..maxAgeMs }.minByOrNull { it.first }?.second

internal fun distanceMeters(latitude1: Double, longitude1: Double, latitude2: Double, longitude2: Double): Double {
  val radians = Math.PI / 180
  val dLatitude = (latitude2 - latitude1) * radians
  val dLongitude = (longitude2 - longitude1) * radians
  val a = sin(dLatitude / 2).pow(2) + cos(latitude1 * radians) * cos(latitude2 * radians) * sin(dLongitude / 2).pow(2)
  return 2 * 6_371_000.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
}

// On a train or bus the phone often has signal for SMS but no mobile data for the geocoder.
// Send the rounded coordinates instead of skipping, and say when an older fix was used.
internal fun describeScheduledSmsLocation(
  place: String?, latitude: Double, longitude: Double, ageMs: Long, fixTime: String,
): String {
  val coordinates = "%.2f, %.2f".format(java.util.Locale.ROOT, latitude, longitude)
  val text = place?.takeIf { it.isNotBlank() }
    ?: "$coordinates https://maps.google.com/?q=${coordinates.replace(" ", "")}"
  return if (ageMs > STALE_FIX_MS) "$text (as of $fixTime)" else text
}

internal const val STALE_FIX_MS = 2 * 60_000L

// All provider callbacks run on the same thread.
internal fun <T : Any> requestScheduledSmsLocation(
  providers: List<String>,
  request: (String, (T?) -> Unit) -> Unit,
  done: (T?) -> Unit,
) {
  if (providers.isEmpty()) {
    done(null)
    return
  }

  var remaining = providers.size
  var resolved = false
  for (provider in providers) {
    if (resolved) break
    request(provider) { location ->
      if (!resolved && (location != null || --remaining == 0)) {
        resolved = true
        done(location)
      }
    }
  }
}
