package com.ehti.petpal

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.CancellationSignal
import android.os.IBinder
import android.os.PowerManager

/** Finds the phone's place when a scheduled text is due, also with the app closed. */
class ScheduledSmsLocationService : Service() {
  private val active = mutableMapOf<Pair<String, Long>, Lookup>()
  private var latestStartId = 0

  private class Lookup(val signal: CancellationSignal, val wakeLock: PowerManager.WakeLock) {
    fun close() {
      signal.cancel()
      if (wakeLock.isHeld) wakeLock.release()
    }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    latestStartId = startId
    val id = intent?.getStringExtra("id")
    val whenMs = intent?.getLongExtra("when", 0L) ?: 0L
    if (id == null || whenMs == 0L) {
      stopIfIdle()
      return START_NOT_STICKY
    }
    val occurrence = id to whenMs
    if (occurrence in active) return START_NOT_STICKY

    try {
      startLocationNotification()
      val power = checkNotNull(getSystemService(PowerManager::class.java))
      val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:ScheduledSmsLocation")
      lock.setReferenceCounted(false)
      lock.acquire(PlaceFinder.HARD_TIMEOUT_MS + 5_000L)
      val lookup = Lookup(CancellationSignal(), lock)
      active[occurrence] = lookup
      PlaceFinder(this).find(lookup.signal) { finish(occurrence, it) }
    } catch (_: RuntimeException) {
      finish(occurrence, null)
    }
    return START_NOT_STICKY
  }

  private fun startLocationNotification() {
    checkNotNull(getSystemService(NotificationManager::class.java))
      .createNotificationChannel(NotificationChannel(CHANNEL, "Scheduled SMS location", NotificationManager.IMPORTANCE_LOW))
    val builder = Notification.Builder(this, CHANNEL)
      .setSmallIcon(R.drawable.ic_sms)
      .setContentTitle("Updating location for scheduled SMS")
      .setOngoing(true)
      .setShowWhen(false)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    startForeground(NOTIFICATION_ID, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
  }

  private fun finish(occurrence: Pair<String, Long>, place: String?) {
    val lookup = active.remove(occurrence)
    try {
      ScheduledSms.locationFinished(this, occurrence.first, occurrence.second, place)
    } finally {
      lookup?.close()
      stopIfIdle()
    }
  }

  private fun stopIfIdle() {
    if (active.isEmpty()) stopSelfResult(latestStartId)
  }

  override fun onDestroy() {
    active.values.forEach { it.close() }
    active.clear()
    stopForeground(STOP_FOREGROUND_REMOVE)
    super.onDestroy()
  }

  companion object {
    private const val CHANNEL = "scheduled-sms-location"
    private const val NOTIFICATION_ID = 403
  }
}
