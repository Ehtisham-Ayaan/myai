package com.ehti.petpal

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSmsManager
import org.robolectric.shadows.ShadowSubscriptionManager

/** Runs the scheduler against a pretend phone. Nothing here can send a real text. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScheduledSmsTest {
    private val app = RuntimeEnvironment.getApplication()
    private val number = "+12025550100"
    private val minute = 60_000L
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java))
    private val job get() = ScheduledSms.list(app).single()
    private val texts get() = shadowOf(app.getSystemService(SmsManager::class.java).createForSubscriptionId(1)) as ShadowSmsManager
    private val sent: String? get() = texts.lastSentTextMessageParams?.text

    @Before fun phone() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_TELEPHONY, true)
        shadowOf(app.getSystemService(TelephonyManager::class.java)).setIsSmsCapable(true)
        ShadowSubscriptionManager.setDefaultSmsSubscriptionId(1)
        ShadowAlarms.allow()
        shadowOf(app).grantPermissions(Manifest.permission.SEND_SMS, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }

    /** Pretends that the scheduled time has come and that Android runs the alarm. */
    private fun due(late: Long = 1000) {
        val prefs = app.getSharedPreferences("scheduled_sms", 0)
        val (id, raw) = prefs.all.entries.single()
        val o = org.json.JSONObject(raw as String)
        val shift = o.getLong("when") - (System.currentTimeMillis() - late)
        listOf("when", "initialWhen", "until").forEach { if (o.has(it)) o.put(it, o.getLong(it) - shift) }
        prefs.edit().putString(id, o.toString()).commit()
        fire(id)
    }
    private fun fire(id: String) = ScheduledSms().onReceive(app, Intent("com.ehti.petpal.SCHEDULED_SMS").setData(android.net.Uri.parse("orb://sms/$id")))
    private fun lookUp() = shadowOf(app).run { generateSequence { nextStartedService }.last { it.component!!.className.endsWith("LocationService") } }
    private fun found(place: String?) = lookUp().let { ScheduledSms.locationFinished(app, it.getStringExtra("id")!!, it.getLongExtra("when", 0), place) }

    @Test fun sendsAtOnceAndRecordsTheResult() {
        ScheduledSms.sendNow(app, number, "hello")
        assertEquals("hello", sent)
        assertEquals("Submitted to Android for sending.", job.status)
        val (id, attempt, part) = shadowOf(texts.lastSentTextMessageParams.sentIntent).savedIntent.data!!.pathSegments
        ScheduledSms.recordResult(app, id, attempt, part, Activity.RESULT_OK)
        assertTrue(job.status, job.status.startsWith("Android reported the SMS as sent"))
    }

    @Test fun aScheduledTextGoesOutOnceAtItsTime() {
        val time = System.currentTimeMillis() + 10 * minute
        ScheduledSms.schedule(app, number, "later", time, "once")
        assertEquals(time, alarms.nextScheduledAlarm!!.triggerAtMs)
        assertNull(sent)
        due()
        assertEquals("later", sent)
        texts.clearLastSentTextMessageParams()
        fire(job.id)
        assertNull("a repeated alarm must not send twice", sent)
    }

    @Test fun repeatsKeepGoingAndThenStop() {
        ScheduledSms.scheduleSeries(app, number, "tick", 5, 10)
        due(); assertEquals("tick", sent); assertEquals("", job.status)
        due(); assertTrue(job.status.isNotEmpty())
        ScheduledSms.cancel(app, job.id)
        ScheduledSms.schedule(app, number, "daily", System.currentTimeMillis() + 5 * minute, "daily")
        due()
        assertEquals("", job.status)
        assertTrue(job.time > System.currentTimeMillis() + 23 * 60 * minute)
    }

    @Test fun cancelledTextsAreNeverSent() {
        ScheduledSms.schedule(app, number, "no", System.currentTimeMillis() + 5 * minute, "once")
        val id = job.id
        ScheduledSms.cancel(app, id)
        assertNull(alarms.nextScheduledAlarm)
        fire(id)
        assertNull(sent)
    }

    @Test fun everyScheduledTextCarriesANewPlace() {
        ScheduledSms.scheduleSeries(app, number, "Here\nMy approximate location: Old Town (on Monday)", 5, 15, "Here")
        due(); assertNull(sent)
        found("Gulberg, Lahore"); assertEquals("Here\nMy approximate location: Gulberg, Lahore", sent)
        due(); found("Model Town, Lahore"); assertEquals("Here\nMy approximate location: Model Town, Lahore", sent)
        texts.clearLastSentTextMessageParams()
        due(); found(null)
        assertNull("a later text is skipped when the place is unknown", sent)
    }

    @Test fun theFirstTextFallsBackToTheSavedPlace() {
        val saved = "Here\nMy approximate location: Old Town (on Monday)"
        ScheduledSms.schedule(app, number, saved, System.currentTimeMillis() + 5 * minute, "once", "Here")
        due(); assertNull(sent)
        found(null)
        assertEquals(saved, sent)
        assertEquals("Submitted to Android for sending.", job.status)
    }

    @Test fun aRestartSendsLateTextsOnlyWhileTheyStillMakeSense() {
        ScheduledSms.schedule(app, number, "x", System.currentTimeMillis() + 5 * minute, "once")
        val prefs = app.getSharedPreferences("scheduled_sms", 0)
        val id = job.id
        fun missedBy(ms: Long) = prefs.edit().putString(id, org.json.JSONObject(prefs.getString(id, "")!!)
            .put("when", System.currentTimeMillis() - ms).put("status", "").toString()).commit()
        missedBy(5 * minute)
        ScheduledSms().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals("x", sent)
        texts.clearLastSentTextMessageParams()
        missedBy(60 * minute)
        ScheduledSms().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(sent)
        assertTrue(job.status, job.status.contains("missed"))
    }

    @Test fun refusesWhatItCannotSend() {
        assertThrows(IllegalArgumentException::class.java) { ScheduledSms.schedule(app, number, "x", System.currentTimeMillis() + 1000, "once") }
        assertThrows(IllegalArgumentException::class.java) { ScheduledSms.sendNow(app, "not a number", "x") }
        shadowOf(app).denyPermissions(Manifest.permission.SEND_SMS)
        assertThrows(IllegalStateException::class.java) { ScheduledSms.sendNow(app, number, "x") }
        assertNull(sent)
    }

    private object ShadowAlarms { fun allow() = org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true) }
}
