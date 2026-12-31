package com.ehti.petpal

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * Runs while any automatic SMS is waiting, and shows the "SMS scheduled" notification.
 *
 * The alarm in [ScheduledSms] still does the sending. This service only keeps the app's process important enough
 * that phones which kill swiped-away apps also keep its alarms. If Android stops it anyway, START_STICKY brings it
 * back and it re-arms every waiting SMS.
 */
class ScheduledSmsService : Service() {
  private var foreground = false

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    running = this
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    // A null intent means Android restarted the service after stopping the app.
    if (intent == null) runCatching { ScheduledSms.restore(this) }
    update()
    return START_STICKY
  }

  override fun onDestroy() {
    if (running === this) running = null
    super.onDestroy()
  }

  private fun update() {
    val notification = ScheduledSms.serviceNotification(this)
    if (notification == null && foreground) {
      stop()
      return
    }
    try {
      // startForegroundService must be answered with startForeground, even when nothing is left to wait for.
      val shown = notification ?: ScheduledSms.idleServiceNotification(this)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        startForeground(NOTIFICATION_ID, shown, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
      } else {
        startForeground(NOTIFICATION_ID, shown)
      }
      foreground = true
    } catch (_: RuntimeException) {
      stopSelf()
      return
    }
    if (notification == null) stop()
  }

  private fun stop() {
    stopForeground(STOP_FOREGROUND_REMOVE)
    foreground = false
    stopSelf()
  }

  companion object {
    private const val NOTIFICATION_ID = 4120
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var running: ScheduledSmsService? = null

    val waiting get() = running != null

    /** Starts, updates or stops the service. Returns false when Android refused to start it. */
    fun refresh(context: Context, waiting: Boolean): Boolean {
      running?.let { service ->
        main.post { service.update() }
        return true
      }
      if (!waiting) return true
      return try {
        context.startForegroundService(Intent(context, ScheduledSmsService::class.java))
        true
      } catch (_: RuntimeException) {
        false
      }
    }
  }
}
