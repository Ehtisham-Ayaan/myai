package com.ehti.petpal

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.text.format.DateFormat
import java.util.Date
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

class ScheduledSms : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    when (intent.action) {
      SEND -> intent.data?.lastPathSegment?.let { runOccurrence(context, it) }
      RESULT -> {
        val path = intent.data?.pathSegments ?: return
        if (path.size == 3) recordResult(context, path[0], path[1], path[2], resultCode)
      }
      Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
      AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> restore(context)
    }
  }

  companion object {
    private const val RESULT = "com.ehti.petpal.SCHEDULED_SMS_RESULT"
    private const val CHANNEL = "scheduled-sms"
    private const val MIN_LEAD_MS = 120_000L
    private const val SEND = "com.ehti.petpal.SCHEDULED_SMS"
    private const val LOCATION_WATCHDOG_MS = 45_000L
    private const val BACKGROUND_LOCATION_OFF =
      "SMS skipped because background location access is off. Allow location all the time in Android Settings."
    private const val LOCATION_UNAVAILABLE = "SMS skipped because a fresh city or town name was unavailable."
    private const val MISSED_OCCURRENCE = "SMS skipped because Android missed its scheduled time."
    // When Android stopped the app at send time, a send this late still goes out once the app or phone is back.
    private const val LATE_SEND_MS = 15 * 60_000L

    internal fun backgroundLocationAllowed(context: Context): Boolean =
      listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        .all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun needsLocation(job: JSONObject): Boolean = job.has("nextMessage")

    /** The first text still goes out when the place can't be refreshed: it names the place and time found on saving. */
    private fun withoutFreshPlace(context: Context, id: String, job: JSONObject, terminal: Boolean, status: String) {
      if (job.getLong("when") == job.getLong("initialWhen")) deliver(context, id, job, terminal)
      else skipOccurrence(context, id, job, terminal, status)
    }

    private fun isFinalOccurrence(job: JSONObject): Boolean =
      job.getString("recurrence") == "once" ||
        job.getString("recurrence") == "interval" && job.getLong("when") + job.getLong("interval") > job.getLong("until")

    private fun missedInterval(job: JSONObject, now: Long): Boolean =
      job.getString("recurrence") == "interval" && now >= job.getLong("when") + job.getLong("interval")

    @Synchronized
    private fun runOccurrence(context: Context, id: String) {
      val job = storage(context).getString(id, null)?.let(::JSONObject) ?: return
      val whenMs = job.getLong("when")
      val now = System.currentTimeMillis()
      if (job.optString("status").isNotEmpty()) return
      if (whenMs > now) {
        job.remove("locationDeadline")
        armNext(context, id, job, whenMs)
        return
      }
      val terminal = isFinalOccurrence(job)
      if (missedInterval(job, now)) {
        skipOccurrence(context, id, job, terminal, MISSED_OCCURRENCE)
        return
      }
      if (!needsLocation(job)) {
        deliver(context, id, job, terminal)
        return
      }
      if (!backgroundLocationAllowed(context)) {
        withoutFreshPlace(context, id, job, terminal, BACKGROUND_LOCATION_OFF)
        return
      }
      val deadline = job.optLong("locationDeadline")
      if (deadline != 0L) {
        if (now >= deadline) withoutFreshPlace(context, id, job, terminal, LOCATION_UNAVAILABLE)
        else arm(context, id, deadline)
        return
      }
      // If Android stops the location service before it returns, the alarm still advances the schedule.
      val watchdogAt = now + LOCATION_WATCHDOG_MS
      try {
        arm(context, id, watchdogAt)
        save(context, id, job.put("locationDeadline", watchdogAt))
        context.startForegroundService(Intent(context, ScheduledSmsLocationService::class.java)
          .putExtra("id", id).putExtra("when", whenMs))
      } catch (_: RuntimeException) {
        withoutFreshPlace(context, id, job, terminal, "SMS skipped because Android could not start the location lookup.")
      }
    }

    @Synchronized
    internal fun locationFinished(context: Context, id: String, expected: Long, place: String?) {
      val job = storage(context).getString(id, null)?.let(::JSONObject) ?: return
      if (job.getLong("when") != expected || !job.has("locationDeadline") ||
        job.optString("status").isNotEmpty()) return
      val now = System.currentTimeMillis()
      if (expected > now) {
        job.remove("locationDeadline")
        armNext(context, id, job, expected)
        return
      }
      val terminal = isFinalOccurrence(job)
      when {
        missedInterval(job, now) ->
          skipOccurrence(context, id, job, terminal, MISSED_OCCURRENCE)
        !backgroundLocationAllowed(context) -> withoutFreshPlace(context, id, job, terminal, BACKGROUND_LOCATION_OFF)
        place == null || now >= job.getLong("locationDeadline") ->
          withoutFreshPlace(context, id, job, terminal, LOCATION_UNAVAILABLE)
        else -> deliver(context, id, job, terminal, place)
      }
    }

    private fun storage(context: Context) = context.getSharedPreferences("scheduled_sms", Context.MODE_PRIVATE)
    private fun alarms(context: Context) = checkNotNull(context.getSystemService(AlarmManager::class.java)) {
      "Android alarm service is unavailable."
    }
    private fun alarm(context: Context, id: String) = PendingIntent.getBroadcast(context, 0,
      Intent(context, ScheduledSms::class.java).setAction(SEND).setData(Uri.parse("orb://sms/$id")),
      PendingIntent.FLAG_IMMUTABLE)
    fun supported(context: Context): Boolean {
      if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return false
      val telephony = context.getSystemService(TelephonyManager::class.java) ?: return false
      return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        telephony.isDeviceSmsCapable
      } else {
        @Suppress("DEPRECATION")
        telephony.isSmsCapable
      }
    }

    fun smsManager(context: Context): SmsManager {
      check(supported(context)) { "This phone can't send texts by itself." }
      val subscription = SubscriptionManager.getDefaultSmsSubscriptionId()
      check(SubscriptionManager.isValidSubscriptionId(subscription)) {
        "Choose a default SMS SIM in Android Settings before sending a text."
      }
      return checkNotNull(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
          context.getSystemService(SmsManager::class.java)?.createForSubscriptionId(subscription)
        else {
          @Suppress("DEPRECATION")
          SmsManager.getSmsManagerForSubscriptionId(subscription)
        }
      ) { "Android SMS service is unavailable." }
    }

    private fun openApp(context: Context, id: String): PendingIntent? =
      context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
        PendingIntent.getActivity(context, 0, launch.setData(Uri.parse("orb://sms/$id")),
          PendingIntent.FLAG_IMMUTABLE)
      }

    private fun notify(
      context: Context, id: String, notificationId: Int, title: String, message: String, scheduled: Boolean = false,
    ) {
      val manager = context.getSystemService(NotificationManager::class.java) ?: return
      if (!manager.areNotificationsEnabled()) return
      runCatching {
        createChannel(context)
        val builder = Notification.Builder(context, CHANNEL)
          .setSmallIcon(R.drawable.ic_sms)
          .setContentTitle(title)
          .setContentText(message)
          .setStyle(Notification.BigTextStyle().bigText(message))
          .setVisibility(Notification.VISIBILITY_PRIVATE)
          .setAutoCancel(!scheduled)
        openApp(context, id)?.let { builder.setContentIntent(it) }
        if (scheduled) {
          // The scheduled time is in the message. Android's chronometer can run past zero.
          builder.setShowWhen(false).setOngoing(true).setOnlyAlertOnce(true)
        }
        manager.notify(id, notificationId, builder.build())
      }
    }

    private fun scheduleText(context: Context, job: JSONObject): String {
      val whenMs = job.getLong("when")
      val date = Date(whenMs)
      val localTime = "${DateFormat.getMediumDateFormat(context).format(date)} ${DateFormat.getTimeFormat(context).format(date)}"
      val phone = job.getString("phone")
      val recurrence = job.getString("recurrence")
      val repeats = when (recurrence) {
        "once" -> ""
        "interval" -> " Repeats every ${job.getLong("interval") / 60_000L} minutes until the schedule ends."
        else -> " Repeats $recurrence."
      }
      return "Orb will send an SMS to $phone on $localTime.$repeats"
    }

    private fun activeSchedules(context: Context) =
      entries(context).filter { it.second.optString("status").isEmpty() }.sortedBy { it.second.getLong("when") }

    /** The ongoing notification for [ScheduledSmsService]: the next SMS due, or null when nothing is scheduled. */
    internal fun serviceNotification(context: Context): Notification? {
      val active = activeSchedules(context)
      val (id, job) = active.firstOrNull() ?: return null
      val more = active.size - 1
      val text = scheduleText(context, job) + if (more > 0) " $more more scheduled." else ""
      createChannel(context)
      val builder = Notification.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_sms)
        .setContentTitle(if (more > 0) "${active.size} SMS scheduled" else "SMS scheduled")
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setShowWhen(false).setOngoing(true).setOnlyAlertOnce(true)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
      }
      openApp(context, id)?.let { builder.setContentIntent(it) }
      return builder.build()
    }

    internal fun idleServiceNotification(context: Context): Notification {
      createChannel(context)
      return Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_sms)
        .setContentTitle("Checking scheduled SMS").setShowWhen(false).build()
    }

    /** Asks Android to stop putting Orb to sleep, so a scheduled SMS can go out with the app closed. */
    fun requestBackgroundAccess(context: Context, activity: Activity?): Boolean {
      val power = context.getSystemService(android.os.PowerManager::class.java) ?: return true
      if (power.isIgnoringBatteryOptimizations(context.packageName)) return true
      val request = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}"))
      runCatching {
        if (activity != null) activity.startActivity(request)
        else context.startActivity(request.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      }.onFailure {
        runCatching {
          context.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
      }
      return false
    }

    private fun createChannel(context: Context) {
      context.getSystemService(NotificationManager::class.java)
        ?.createNotificationChannel(NotificationChannel(CHANNEL, "Scheduled SMS", NotificationManager.IMPORTANCE_DEFAULT))
    }

    /** Shows the waiting schedules. The foreground service keeps the app alive so the alarm can still send when the app is closed. */
    private fun refreshWaiting(context: Context) {
      val active = activeSchedules(context)
      val manager = context.getSystemService(NotificationManager::class.java)
      if (ScheduledSmsService.refresh(context, active.isNotEmpty())) {
        active.forEach { (id, _) -> manager?.cancel(id, 1) }
      } else {
        // Android refused the service, for example when started from the background. Fall back to plain notifications.
        active.forEach { (id, job) -> notify(context, id, 1, "SMS scheduled", scheduleText(context, job), scheduled = true) }
      }
    }

    private fun notifySchedule(context: Context) = refreshWaiting(context)

    private fun notifyResult(context: Context, id: String, status: String) {
      context.getSystemService(NotificationManager::class.java)?.cancel(id, 1)
      notify(context, id, 2, "Text message update", status)
      refreshWaiting(context)
    }

    private fun permitted(context: Context) =
      context.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
    private fun canSchedule(context: Context) =
      Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms(context).canScheduleExactAlarms()
    private fun arm(context: Context, id: String, whenMs: Long) {
      val send = alarm(context, id)
      alarms(context).setAlarmClock(AlarmManager.AlarmClockInfo(whenMs, openApp(context, id) ?: send), send)
    }
    private fun save(context: Context, id: String, job: JSONObject) {
      check(storage(context).edit().putString(id, job.toString()).commit()) { "Could not save the SMS schedule." }
    }
    private fun entries(context: Context) = storage(context).all.mapNotNull { (id, value) ->
      (value as? String)?.let { runCatching { id to JSONObject(it) }.getOrNull() }
    }

    @Synchronized
    fun schedule(context: Context, phone: String, message: String, whenMs: Long, recurrence: String, nextMessage: String? = null) {
      require(phone.matches(Regex("\\+?[0-9]{3,20}")) && message.isNotBlank() && message.length <= 2000)
      require(whenMs - System.currentTimeMillis() >= MIN_LEAD_MS) { "Choose an SMS time at least 2 minutes from now." }
      require(recurrence in setOf("once", "daily", "weekly"))
      createSchedule(context, phone, message, whenMs, recurrence, nextMessage = nextMessage)
    }

    @Synchronized
    fun scheduleSeries(context: Context, phone: String, message: String, intervalMinutes: Int, durationMinutes: Int, nextMessage: String? = null): Long {
      require(phone.matches(Regex("\\+?[0-9]{3,20}")) && message.isNotBlank() && message.length <= 2000)
      require(intervalMinutes >= 2 && durationMinutes >= intervalMinutes) {
        "Choose a repeat interval of at least 2 minutes and a duration that includes at least one send."
      }
      val now = System.currentTimeMillis()
      val interval = intervalMinutes * 60_000L
      val first = now + interval
      createSchedule(context, phone, message, first, "interval", interval, now + durationMinutes * 60_000L, nextMessage)
      return first
    }

    private fun createSchedule(
      context: Context, phone: String, message: String, whenMs: Long, recurrence: String,
      interval: Long = 0L, until: Long = 0L, nextMessage: String? = null,
    ) {
      smsManager(context)
      check(permitted(context)) { "Allow SMS permission to send scheduled texts." }
      check(canSchedule(context)) { "Allow alarms and reminders in Android Settings, then try again." }
      val id = UUID.randomUUID().toString()
      val job = JSONObject().put("phone", phone).put("message", message).put("when", whenMs).put("recurrence", recurrence)
      if (recurrence == "interval") job.put("interval", interval).put("until", until)
      if (nextMessage != null) {
        check(backgroundLocationAllowed(context)) { "Allow background location to refresh the location for this schedule." }
        job.put("nextMessage", nextMessage).put("initialWhen", whenMs)
      }
      save(context, id, job)
      try {
        arm(context, id, whenMs)
      } catch (failure: Exception) {
        cancel(context, id)
        throw failure
      }
      notifySchedule(context)
    }

    fun withPlace(message: String, place: String) =
      listOf(message, "My approximate location: $place").filter { it.isNotBlank() }.joinToString("\n")

    /** Sends right away. The result is recorded like that of a scheduled text. */
    @Synchronized
    fun sendNow(context: Context, phone: String, message: String) {
      require(phone.matches(Regex("\\+?[0-9]{3,20}")) && message.isNotBlank() && message.length <= 2000)
      smsManager(context)
      check(permitted(context)) { "Allow SMS permission to send texts." }
      val job = JSONObject().put("phone", phone).put("message", message).put("when", System.currentTimeMillis()).put("recurrence", "once")
      deliver(context, UUID.randomUUID().toString(), job, terminal = true)
    }

    fun list(context: Context) = entries(context).map { (id, job) ->
      SmsItem(id, job.getString("phone"), job.optString("nextMessage", job.getString("message")), job.getLong("when"), job.getString("recurrence"),
        job.optLong("interval") / 60_000L, job.optString("status"), job.optString("lastStatus"))
    }.sortedWith(compareBy<SmsItem> { it.status.isNotEmpty() }.thenBy { if (it.status.isEmpty()) it.time else -it.time })

    @Synchronized
    fun cancel(context: Context, id: String) {
      alarms(context).cancel(alarm(context, id))
      context.getSystemService(NotificationManager::class.java)?.let {
        it.cancel(id, 1)
        it.cancel(id, 2)
      }
      check(storage(context).edit().remove(id).commit()) { "Could not remove the SMS schedule." }
      refreshWaiting(context)
    }

    private fun deliver(context: Context, id: String, job: JSONObject, terminal: Boolean, place: String? = null) {
      val whenMs = job.getLong("when")
      val message = if (place != null) {
        withPlace(job.getString("nextMessage"), place)
      } else job.getString("message")
      // Persist the attempt before handing it to Android. Repeated alarm broadcasts must not resend it.
      job.remove("locationDeadline")
      job.put("attempt", whenMs.toString()).put("results", JSONObject())
      try {
        check(permitted(context)) { "SMS permission is off. Allow SMS in Android Settings and schedule again." }
        val sms = smsManager(context)
        val parts = sms.divideMessage(message)
        val phone = job.getString("phone")
        val callbacks = ArrayList(parts.indices.map { part ->
          val callback = Intent(context, ScheduledSms::class.java).setAction(RESULT)
            .setData(Uri.parse("orb://sms/$id/$whenMs/$part"))
          PendingIntent.getBroadcast(context, 0, callback, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
        })
        save(context, id, job.put("parts", parts.size).put("status", "Waiting for Android to report the send result."))
        if (parts.size == 1) sms.sendTextMessage(phone, null, message, callbacks[0], null)
        else sms.sendMultipartTextMessage(phone, null, parts, callbacks, null)
      } catch (failure: Exception) {
        val status = if (failure is IllegalStateException) failure.message ?: "SMS settings are unavailable."
          else "Android could not submit the SMS. Check permission and your default SMS SIM."
        skipOccurrence(context, id, job, terminal, status)
        return
      }
      if (terminal) {
        val status = "Submitted to Android for sending."
        finishSchedule(context, id, job, status)
      } else {
        advance(context, id, job, System.currentTimeMillis())
      }
    }

    private fun skipOccurrence(context: Context, id: String, job: JSONObject, terminal: Boolean, status: String) {
      // Keep the previous send's attempt so its late result broadcasts are still recorded.
      if (job.optString("attempt") == job.getLong("when").toString()) {
        job.remove("attempt")
        job.remove("results")
        job.remove("parts")
      }
      if (terminal) {
        finishSchedule(context, id, job, status)
      } else {
        advance(context, id, job.put("lastStatus", status), System.currentTimeMillis(), skippedStatus = status)
        if (job.optString("status").isEmpty()) notify(context, id, 2, "Text message update", status)
      }
    }

    private fun finishSchedule(context: Context, id: String, job: JSONObject, status: String) {
      job.remove("locationDeadline")
      save(context, id, job.put("status", status))
      alarms(context).cancel(alarm(context, id))
      notifyResult(context, id, status)
    }

    @Synchronized
    internal fun recordResult(context: Context, id: String, attempt: String, part: String, result: Int) {
      val job = storage(context).getString(id, null)?.let(::JSONObject) ?: return
      if (job.optString("attempt") != attempt) return
      val results = job.optJSONObject("results") ?: return
      if (results.has(part)) return
      val partIndex = part.toIntOrNull() ?: return
      if (partIndex !in 0 until job.optInt("parts")) return
      results.put(part, when (result) {
        Activity.RESULT_OK -> "sent"
        SmsManager.RESULT_ERROR_NO_SERVICE -> "No mobile service. Check signal and SIM service."
        SmsManager.RESULT_ERROR_RADIO_OFF -> "Mobile radio is off. Check airplane mode."
        SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> "Android blocked the SMS because the sending limit was reached."
        else -> "Android reported SMS error $result. Check the default SMS SIM and carrier service."
      })
      if (results.length() == job.optInt("parts")) {
        val outcomes = results.keys().asSequence().map { results.optString(it) }.toList()
        val sent = outcomes.count { it == "sent" || it == "true" }
        val status = when {
          sent == results.length() -> "Android reported the SMS as sent. Recipient delivery is unconfirmed."
          sent == 0 -> outcomes.firstOrNull { it != "false" } ?: "SMS failed. Check your default SIM, signal, and carrier service."
          else -> "Android reported a partial SMS send. Check before sending again."
        }
        val once = job.getLong("when").toString() == attempt
        job.put(if (once) "status" else "lastStatus", status)
        if (once) notifyResult(context, id, status)
        else notify(context, id, 2, "Text message update", status)
      }
      save(context, id, job)
    }

    private fun armNext(context: Context, id: String, job: JSONObject, next: Long) {
      save(context, id, job.put("when", next).put("status", ""))
      try {
        arm(context, id, next)
      } catch (_: RuntimeException) {
        finishSchedule(context, id, job, "Android could not schedule the next SMS. Check alarms and reminders.")
        return
      }
      notifySchedule(context)
    }

    private fun advance(context: Context, id: String, job: JSONObject, now: Long, skippedStatus: String? = null) {
      job.remove("locationDeadline")
      val previous = job.getLong("when")
      if (job.getString("recurrence") == "interval") {
        val next = nextScheduledSmsInterval(previous, now, job.getLong("interval"), job.getLong("until"))
        if (next == null) finishSchedule(context, id, job, skippedStatus ?: "The repeat window has ended.")
        else armNext(context, id, job, next)
        return
      }
      val next = Calendar.getInstance().apply { timeInMillis = previous }
      val interval = if (job.getString("recurrence") == "daily") 1 else 7
      do { next.add(Calendar.DAY_OF_YEAR, interval) } while (next.timeInMillis <= now)
      armNext(context, id, job, next.timeInMillis)
    }

    /**
     * Re-arms every waiting SMS. Runs after a reboot or update, when the app opens, and when Android restarts the
     * scheduled SMS service, because some phones drop an app's alarms when it is swiped away.
     */
    @Synchronized
    internal fun restore(context: Context) {
      if (!canSchedule(context)) return
      val now = System.currentTimeMillis()
      for ((id, job) in entries(context)) {
        if (job.optString("status").isNotEmpty()) continue
        val whenMs = job.getLong("when")
        val locationDeadline = job.optLong("locationDeadline")
        if (whenMs > now) {
          job.remove("locationDeadline")
          armNext(context, id, job, whenMs)
        } else if (locationDeadline > now) {
          // The alarm fired on time and its location lookup is still running. Keep its watchdog.
          try {
            arm(context, id, locationDeadline)
          } catch (_: RuntimeException) {
            withoutFreshPlace(context, id, job, isFinalOccurrence(job), LOCATION_UNAVAILABLE)
          }
        } else if (locationDeadline == 0L && now - whenMs <= LATE_SEND_MS && !missedInterval(job, now)) {
          runOccurrence(context, id)
        } else {
          skipOccurrence(context, id, job, isFinalOccurrence(job), MISSED_OCCURRENCE)
        }
      }
      refreshWaiting(context)
    }
  }
}

/** A waiting or finished text, for the screen. An empty [status] means that it is still waiting. */
class SmsItem(val id: String, val phone: String, val message: String, val time: Long, val recurrence: String,
  val minutes: Long, val status: String, val lastStatus: String)

internal fun nextScheduledSmsInterval(previous: Long, now: Long, interval: Long, until: Long): Long? {
  val elapsed = (now - previous).coerceAtLeast(0)
  val next = previous + (elapsed / interval + 1) * interval
  return next.takeIf { it <= until }
}
