package com.ehti.petpal

import android.Manifest
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.Settings
import android.text.InputType
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Date

/** Write, schedule and cancel text messages. Nothing is sent until the person taps the button here. */
class SmsPage(private val a: MainActivity, draft: SmsDraft, private val leave: () -> Unit) {
    private enum class Send { NOW, LATER, SERIES }

    private val log = a.getSharedPreferences("scheduled_sms", Context.MODE_PRIVATE)
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> if (open) showList() }
    private var open = true
    private var busy = false
    private var search: CancellationSignal? = null
    private var at: LocalDateTime? = draft.at

    private val phone = a.field(draft.phone, "Phone number").apply { inputType = InputType.TYPE_CLASS_PHONE }
    private val message = a.field(draft.message, "What to say", lines = true)
    private val place = a.toggle("Add my live location. The text names your area at the moment it is sent.", draft.location)
    private val mode = choices(listOf("Now", "Later", "On repeat"), if (draft.everyMinutes > 0) 2 else if (draft.timed) 1 else 0)
    private val repeat = choices(listOf("Once", "Daily", "Weekly"), listOf("once", "daily", "weekly").indexOf(draft.recurrence))
    private val time = a.outline("") { pickTime() }
    private val every = number(draft.everyMinutes)
    private val length = number(draft.forMinutes)
    private val seriesText = a.text("", 13f, MainActivity.DIM)
    private val later = a.column()
    private val series = a.column()
    private val note = a.text("", 15f, 0xFFFFD98A.toInt()).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; visibility = View.GONE }
    private val help = a.column()
    private val go = a.pill("") { submit() }
    private val list = a.column()
    private val scroller = ScrollView(a)
    val view: View

    init {
        val col = a.column().apply { setPadding(a.dp(24), a.dp(20), a.dp(24), a.dp(28)) }
        col.addView(a.text("Text messages", 28f, serif = true))
        col.addView(a.label(if (draft.name.isEmpty()) "To" else "To ${draft.name}. Choose their number."), a.row(18))
        col.addView(phone, a.row(6))
        col.addView(a.outline("Choose from contacts") { pickContact() }, a.row(10, a.dp(50)))
        col.addView(a.label("Message"), a.row(20)); col.addView(message, a.row(6))
        col.addView(place, a.row(14))
        col.addView(a.label("When to send"), a.row(20)); col.addView(mode, a.row(2))
        later.addView(time, a.row(4, a.dp(50))); later.addView(repeat, a.row(6))
        col.addView(later)
        series.addView(a.label("Every how many minutes"), a.row(6)); series.addView(every, a.row(6))
        series.addView(a.label("Keep going for how many minutes"), a.row(14)); series.addView(length, a.row(6))
        series.addView(seriesText, a.row(8))
        col.addView(series)
        col.addView(note, a.row(18)); col.addView(help)
        col.addView(go, a.row(18, a.dp(56)))
        col.addView(a.text("Texts go out from your SIM, so your network's usual charges apply.", 13f, MainActivity.DIM), a.row(10))
        col.addView(list, a.row(14))
        val page = a.column().apply { setBackgroundColor(0xF20B0922.toInt()); isClickable = true }
        page.addView(scroller.apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
        page.addView(a.outline("Close") { leave() }, a.row(8, a.dp(52)).apply { marginStart = a.dp(24); marginEnd = a.dp(24); bottomMargin = a.dp(16) })
        view = a.inset(page)

        mode.setOnCheckedChangeListener { _, _ -> refresh() }
        listOf(every, length).forEach { it.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(s: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = refresh()
        }) }
        refresh(); showList()
        log.registerOnSharedPreferenceChangeListener(changed)
    }

    fun close() { open = false; search?.cancel(); log.unregisterOnSharedPreferenceChangeListener(changed) }

    private fun choices(names: List<String>, chosen: Int) = RadioGroup(a).apply {
        orientation = LinearLayout.HORIZONTAL
        names.forEachIndexed { i, s ->
            addView(RadioButton(a).apply { id = i + 1; text = s; setTextColor(Color.WHITE); textSize = 16f; minHeight = a.dp(48); setPadding(a.dp(4), 0, a.dp(16), 0) })
        }
        check(chosen.coerceAtLeast(0) + 1)
    }
    private fun number(v: Int) = a.field(if (v > 0) "$v" else "", "Minutes").apply { inputType = InputType.TYPE_CLASS_NUMBER }
    private fun how() = Send.entries[mode.checkedRadioButtonId - 1]

    private fun refresh() {
        later.visibility = if (how() == Send.LATER) View.VISIBLE else View.GONE
        series.visibility = if (how() == Send.SERIES) View.VISIBLE else View.GONE
        time.text = at?.let { full(millis(it)) } ?: "Pick a day and time"
        val e = every.text.toString().toIntOrNull() ?: 0; val l = length.text.toString().toIntOrNull() ?: 0
        seriesText.text = if (e >= 2 && l >= e) "${l / e} texts. The first goes out $e minutes after you tap Schedule." else "At least 2 minutes apart."
        go.text = if (how() == Send.NOW) "Send now" else "Schedule"
    }

    private fun tell(s: String, vararg buttons: Pair<String, () -> Unit>) {
        note.text = s; note.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE
        help.removeAllViews()
        buttons.forEach { (name, f) -> help.addView(a.outline(name, f), a.row(10, a.dp(50))) }
        if (s.isNotEmpty()) note.post { note.requestRectangleOnScreen(android.graphics.Rect(0, 0, note.width, note.height + help.height + go.height)) }
    }
    private fun working(on: Boolean) { busy = on; go.isEnabled = !on; go.alpha = if (on) .5f else 1f }

    // ---------- choosing ----------
    private fun pickContact() {
        val pick = Intent(Intent.ACTION_PICK).setType(Phone.CONTENT_TYPE)
        try {
            a.open(pick) { data ->
                val uri = data?.data ?: return@open
                val number = runCatching {
                    a.contentResolver.query(uri, arrayOf(Phone.NUMBER), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                }.getOrNull()
                if (number.isNullOrBlank()) tell("I couldn't read that number. Please type it.") else phone.setText(number)
            }
        } catch (_: ActivityNotFoundException) { tell("There is no contacts app to choose from. Please type the number.") }
    }

    private fun pickTime() {
        a.hideKeyboard()
        val from = at ?: LocalDateTime.now().plusHours(1)
        DatePickerDialog(a, { _, y, m, d ->
            TimePickerDialog(a, { _, h, min -> at = LocalDateTime.of(y, m + 1, d, h, min); refresh() }, from.hour, from.minute, DateFormat.is24HourFormat(a)).show()
        }, from.year, from.monthValue - 1, from.dayOfMonth).apply { datePicker.minDate = System.currentTimeMillis() }.show()
    }

    // ---------- sending ----------
    private fun submit() {
        if (busy) return
        a.hideKeyboard(); tell("")
        val to = SmsWords.plain(phone.text.toString())
        val words = message.text.toString().trim()
        val e = every.text.toString().toIntOrNull() ?: 0; val l = length.text.toString().toIntOrNull() ?: 0
        val problem = when {
            !SmsWords.valid(to) -> "Enter a phone number, or choose a contact."
            words.isEmpty() && !place.isChecked -> "Write a message, or add your location."
            words.length > 1800 -> "That message is too long. Keep it under 1,800 characters."
            how() == Send.LATER && at == null -> "Pick a day and time."
            how() == Send.LATER && tooSoon() -> "Pick a time at least 2 minutes from now."
            how() == Send.SERIES && (e < 2 || l < e) -> "Use at least 2 minutes between texts, and a total that is at least as long."
            else -> null
        }
        if (problem != null) return tell(problem)
        if (!ScheduledSms.supported(a)) return tell("This phone can't send texts by itself.", "Open in messages app" to { compose(to, words) })
        try { ScheduledSms.smsManager(a) } catch (x: RuntimeException) {
            return tell(x.message ?: "No SIM is ready to send texts.", "Open in messages app" to { compose(to, words) })
        }
        a.ask(Manifest.permission.SEND_SMS) { ok ->
            if (!open) return@ask
            if (!ok) return@ask tell("I need permission to send texts. In App info, open Permissions and allow SMS. " +
                "If it can't be turned on there, tap the three dots at the top of App info, choose Allow restricted settings, and try again.",
                "Open App info" to ::appInfo, "Open in messages app" to { compose(to, words) })
            if (place.isChecked) allowPlace { send(to, words, e, l) } else send(to, words, e, l)
        }
    }
    private fun tooSoon() = millis(at!!) - System.currentTimeMillis() < 120_000L

    private fun allowPlace(then: () -> Unit) = a.ask(Manifest.permission.ACCESS_COARSE_LOCATION) { ok ->
        when {
            !open -> {}
            !ok -> tell("I need your location to add it. Allow it in App info, or turn off the location switch.", "Open App info" to ::appInfo)
            how() == Send.NOW || ScheduledSms.backgroundLocationAllowed(a) -> then()
            else -> AlertDialog.Builder(a).setTitle("Location for scheduled texts")
                .setMessage("When a scheduled text is due, Orb looks up your approximate location, even when it is closed, and sends it to the number you chose. On the next screen, choose Allow all the time.")
                .setPositiveButton("Continue") { _, _ ->
                    a.ask(Manifest.permission.ACCESS_BACKGROUND_LOCATION) { all ->
                        if (!open) return@ask
                        if (all) then() else tell("Scheduled texts need location set to Allow all the time.", "Open App info" to ::appInfo)
                    }
                }.setNegativeButton("Cancel", null).show()
        }
    }

    private fun send(to: String, words: String, e: Int, l: Int) {
        if (how() == Send.NOW) return if (place.isChecked) withPlace { finish { sendNow(to, ScheduledSms.withPlace(words, it)) } } else finish { sendNow(to, words) }
        if (Build.VERSION.SDK_INT in 31..32 && !a.getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms())
            return tell("Allow alarms and reminders for Orb, then tap Schedule again.", "Open setting" to {
                start(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${a.packageName}")))
            })
        // The notification that shows waiting texts is useful, but a text is sent without it too.
        if (Build.VERSION.SDK_INT >= 33) a.ask(Manifest.permission.POST_NOTIFICATIONS) { if (open) schedule(to, words, e, l) } else schedule(to, words, e, l)
    }

    private fun schedule(to: String, words: String, e: Int, l: Int) {
        fun save(first: String, next: String?) = finish {
            if (how() == Send.SERIES) ScheduledSms.scheduleSeries(a, to, first, e, l, next)
            else ScheduledSms.schedule(a, to, first, millis(at!!), listOf("once", "daily", "weekly")[repeat.checkedRadioButtonId - 1], next)
            tell("Scheduled.")
            ScheduledSms.requestBackgroundAccess(a, a)
        }
        if (!place.isChecked) save(words, null)
        // This place is only used if the phone can't find a newer one for the first text, so it carries its time.
        else withPlace { now -> save(ScheduledSms.withPlace(words, "$now (on ${full(System.currentTimeMillis())})"), words) }
    }

    private fun sendNow(to: String, text: String) { ScheduledSms.sendNow(a, to, text); tell("Handed to your phone to send. The result shows below.") }

    private fun finish(f: () -> Unit) {
        try { f(); message.setText(""); place.isChecked = false; at = null; mode.check(1); refresh() }
        catch (x: IllegalStateException) { tell(x.message ?: "That didn't work. Try again.") }
        catch (x: IllegalArgumentException) { tell(x.message ?: "Check the number and message.") }
        catch (_: RuntimeException) { tell("Android refused that. Check the SMS permission and your SIM.") }
    }

    private fun withPlace(then: (String) -> Unit) {
        working(true); tell("Finding where you are")
        val signal = CancellationSignal().also { search = it }
        PlaceFinder(a).find(signal) { found ->
            if (!open) return@find
            working(false); tell("")
            if (found == null) tell("I couldn't find your location. Turn on Location on your phone and try again, or turn off the location switch.",
                "Location settings" to { start(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) })
            else then(found)
        }
    }

    private fun compose(to: String, words: String) {
        val open = Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", to, null)).putExtra("sms_body", words)
        if (!start(open)) tell("This phone has no messages app.")
    }
    private fun appInfo() { start(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}"))) }
    private fun start(i: Intent) = runCatching { a.startActivity(i) }.isSuccess

    // ---------- waiting and sent ----------
    private fun showList() {
        list.removeAllViews()
        val all = ScheduledSms.list(a)
        val (waiting, past) = all.partition { it.status.isEmpty() }
        if (waiting.isNotEmpty()) list.addView(a.label("Waiting to be sent"), a.row(14))
        waiting.forEach { item(it) }
        if (past.isNotEmpty()) {
            list.addView(a.label("Earlier"), a.row(18))
            past.take(20).forEach { item(it) }
            list.addView(a.outline("Clear earlier texts") { past.forEach { ScheduledSms.cancel(a, it.id) } }, a.row(8, a.dp(50)))
        }
    }

    private fun item(t: SmsItem) {
        val repeats = when (t.recurrence) { "daily" -> ", then daily"; "weekly" -> ", then weekly"; "interval" -> ", then every ${t.minutes} minutes"; else -> "" }
        val waiting = t.status.isEmpty()
        list.addView(a.column().apply {
            setPadding(0, a.dp(12), 0, a.dp(12)); minimumHeight = a.dp(56)
            addView(a.text(t.phone, 16f))
            addView(a.text(full(t.time) + if (waiting) repeats else "", 13f, MainActivity.DIM))
            if (t.message.isNotBlank()) addView(a.text(t.message, 14f).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
            val status = t.status.ifEmpty { t.lastStatus.let { if (it.isEmpty()) "" else "Last one: $it" } }
            if (status.isNotEmpty()) addView(a.text(status, 13f, 0xFF7DFFD6.toInt()))
            if (waiting) addView(a.text("Tap to cancel", 13f, 0xFFFFD98A.toInt()))
            setOnClickListener {
                AlertDialog.Builder(a).setTitle(if (waiting) "Cancel this text?" else "Remove from the list?")
                    .setMessage("${t.phone}\n${t.message}")
                    .setPositiveButton(if (waiting) "Cancel text" else "Remove") { _, _ -> ScheduledSms.cancel(a, t.id) }
                    .setNegativeButton("Keep", null).show()
            }
        })
    }

    private fun millis(t: LocalDateTime) = t.truncatedTo(ChronoUnit.MINUTES).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun full(ms: Long): String = DateUtils.formatDateTime(a, ms, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL or DateUtils.FORMAT_SHOW_DATE) +
        ", " + DateFormat.getTimeFormat(a).format(Date(ms))
}
