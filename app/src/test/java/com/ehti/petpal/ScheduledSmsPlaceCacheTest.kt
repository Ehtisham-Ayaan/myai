package com.ehti.petpal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScheduledSmsPlaceCacheTest {
  private val lahore = ScheduledSmsPlace("Gulberg, Lahore", 31.52, 74.35, time = 1_000_000L)

  @Test
  fun reusesTheLastCityWhenTheGeocoderFailsNearby() {
    assertEquals("Gulberg, Lahore", reusableScheduledSmsPlace(lahore, 31.53, 74.36, now = 1_000_000L + 10 * 60_000L))
  }

  @Test
  fun doesNotReuseACityAfterThePhoneMovesAway() {
    // Sheikhupura is about 35 km from Lahore.
    assertNull(reusableScheduledSmsPlace(lahore, 31.71, 73.98, now = 1_000_000L + 60_000L))
  }

  @Test
  fun doesNotReuseAStaleOrMissingCity() {
    assertNull(reusableScheduledSmsPlace(lahore, 31.52, 74.35, now = 1_000_000L + 7 * 60 * 60_000L))
    assertNull(reusableScheduledSmsPlace(null, 31.52, 74.35, now = 1_000_000L))
    assertNull(reusableScheduledSmsPlace(lahore.copy(place = " "), 31.52, 74.35, now = 1_000_000L))
    assertNull(reusableScheduledSmsPlace(lahore, 31.52, 74.35, now = 0L))
  }

  @Test
  fun choosesTheNewestRecentFix() {
    val fixes = listOf(20 * 60_000L to "network", 2 * 60_000L to "fused", 45 * 60_000L to "passive", -5L to "clock skew")
    assertEquals("fused", freshestScheduledSmsFix(fixes, maxAgeMs = 30 * 60_000L))
    assertNull(freshestScheduledSmsFix(listOf(45 * 60_000L to "passive"), maxAgeMs = 30 * 60_000L))
    assertNull(freshestScheduledSmsFix(emptyList<Pair<Long, String>>(), maxAgeMs = 30 * 60_000L))
  }
}

class ScheduledSmsLocationTextTest {
  @Test
  fun freshFixUsesThePlaceName() {
    assertEquals("Gulberg, Lahore", describeScheduledSmsLocation("Gulberg, Lahore", 31.5204, 74.3587, 5_000L, "2:05 PM"))
  }

  @Test
  fun missingPlaceNameSendsRoundedCoordinatesWithAMapLink() {
    assertEquals("31.52, 74.36 https://maps.google.com/?q=31.52,74.36",
      describeScheduledSmsLocation(null, 31.5204, 74.3587, 5_000L, "2:05 PM"))
    assertEquals("-33.87, 151.21 https://maps.google.com/?q=-33.87,151.21",
      describeScheduledSmsLocation(" ", -33.8688, 151.2093, 0L, "2:05 PM"))
  }

  @Test
  fun olderFixSaysWhenItWasTaken() {
    assertEquals("Gulberg, Lahore (as of 2:05 PM)",
      describeScheduledSmsLocation("Gulberg, Lahore", 31.52, 74.35, 6 * 60_000L, "2:05 PM"))
  }
}
