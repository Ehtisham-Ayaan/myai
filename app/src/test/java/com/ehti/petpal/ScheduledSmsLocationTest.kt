package com.ehti.petpal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScheduledSmsLocationTest {
  @Test
  fun laterRepeatUsesFusedLocationWhenNetworkStopsReturningFixes() {
    val places = mutableListOf<String?>()
    for (occurrence in 1..3) {
      val callbacks = mutableMapOf<String, (String?) -> Unit>()
      requestScheduledSmsLocation<String>(listOf("network", "fused"), { provider, callback ->
        callbacks[provider] = callback
      }, places::add)

      callbacks.getValue("network")(if (occurrence < 3) "Lahore" else null)
      if (occurrence == 3) assertEquals(listOf("Lahore", "Lahore"), places)
      callbacks["fused"]?.invoke("Sheikhupura")
    }
    assertEquals(listOf("Lahore", "Lahore", "Sheikhupura"), places)
  }

  @Test
  fun allProvidersFailExactlyOnce() {
    val places = mutableListOf<String?>()
    val callbacks = mutableListOf<(String?) -> Unit>()
    requestScheduledSmsLocation<String>(listOf("network", "fused"), { _, callback ->
      callbacks.add(callback)
    }, places::add)

    callbacks[1](null)
    assertEquals(emptyList<String>(), places)
    callbacks[0](null)
    assertEquals(listOf<String?>(null), places)
  }

  @Test
  fun failedSecondFiveMinuteSendKeepsThirdSendOnItsOriginalSchedule() {
    val interval = 300_000L
    val second = 600_000L
    val third = 900_000L
    assertEquals(third, nextScheduledSmsInterval(second, second + 25_000L, interval, third))
  }

  @Test
  fun lateRepeatsAdvanceToTheNextFutureSlotWithoutExtendingTheWindow() {
    val interval = 300_000L
    val second = 600_000L
    val fourth = 1_200_000L
    assertEquals(fourth, nextScheduledSmsInterval(second, 920_000L, interval, fourth))
    assertNull(nextScheduledSmsInterval(second, 920_000L, interval, 900_000L))
  }

  @Test
  fun noEnabledProviderCompletesImmediately() {
    val places = mutableListOf<String?>()
    requestScheduledSmsLocation<String>(emptyList(), { _, _ ->
      error("No provider was enabled")
    }, places::add)
    assertEquals(listOf<String?>(null), places)
  }
}
