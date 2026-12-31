package com.ehti.petpal

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** A text message as asked for in the chat. The person always checks it on screen before anything is sent. */
data class SmsDraft(
    val phone: String = "", val name: String = "", val message: String = "", val location: Boolean = false,
    val timed: Boolean = false, val at: LocalDateTime? = null, val recurrence: String = "once",
    val everyMinutes: Int = 0, val forMinutes: Int = 0,
)

/** Spots requests such as "text 0202 5550100 tomorrow at 9 saying good morning". */
object SmsWords {
    private fun re(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private val POLITE = re("^(?:(?:hey|ok|okay|please|can you|could you|would you|will you|go ahead and)[\\s,]+)*")
    private const val PLACE = "my\\s+(?:(?:current|live)\\s+)?(?:location|city)(?:\\s+as\\s+a\\s+(?:map\\s+)?link)?|where\\s+i\\s+am(?:\\s+right\\s+now)?"
    private val HAS_PLACE = re("\\b(?:$PLACE)\\b")
    private val SEND_PLACE = re("^(?:send|share|text|sms)\\s+(?:$PLACE)\\s+(?:to|with)\\s+")
    private val KIND = re("^(?:(schedule)|send|write|draft|compose)\\s+(?:(?:an?|the)\\s+)?(?:new\\s+)?(?:(sms|text(?:\\s+message)?)|message)\\b[\\s,:]*")
    private val TEXT = re("^(?:text|sms|message)\\s+")
    private val SAYING = re("\\s*(?::\\s+|,?\\s+(?:saying|to\\s+say|that\\s+says|telling\\s+(?:him|her|them)(?:\\s+that)?|that)[,:]?\\s+)")
    private val PHONE = re("(?<![\\d:])(\\+?\\(?\\d(?:[ ().-]*\\d){2,19})(?![\\d:])")
    private val SERIES = re("(?:\\bafter\\s+)?\\bevery\\s+(?:(\\d+)\\s+)?(minutes?|hours?)\\s+for\\s+(?:the\\s+next\\s+)?(an?|\\d+)\\s+(minutes?|hours?)\\b")
    private val CADENCE = re("\\b(?:(daily|every\\s+(?:day|morning|evening|night))|weekly|every\\s+week|every\\s+(monday|tuesday|wednesday|thursday|friday|saturday|sunday))\\b")
    private val DATE = re("\\b(?:on\\s+)?(\\d{4})-(\\d{2})-(\\d{2})(?:\\s+at|T)?\\s*(\\d{1,2}):(\\d{2})\\b")
    private val LATER = re("\\b(?:in|after)\\s+(half\\s+an|an?|\\d+)\\s+(minutes?|hours?|days?)\\b")
    private val CLOCK = re("\\bat\\s+(\\d{1,2})(?:[:.](\\d{2}))?(?:\\s*([ap])\\.?m\\b\\.?|\\s+o'?clock)?(?!\\d)")
    private val DAY = re("\\b(today|tonight|tomorrow)\\b|\\b(?:on\\s+|next\\s+|this\\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b")
    private val NOT_A_PERSON = setOf("me", "us", "you", "yourself", "myself", "messages", "message", "back")

    fun read(words: String, now: LocalDateTime = LocalDateTime.now()): SmsDraft? {
        val said = words.trim().replace('’', '\'').let { it.substring(POLITE.find(it)!!.value.length) }
        if (re("\\bwhats\\s?app\\b").containsMatchIn(said)) return null
        val kind = KIND.find(said)
        val place = SEND_PLACE.find(said)
        val direct = TEXT.find(said)
        val start = place ?: kind ?: direct ?: return null
        val rest = said.substring(start.value.length)
        val cut = SAYING.find(" $rest")
        var head = if (cut == null) rest else " $rest".substring(0, cut.range.first)
        var message = if (cut == null) "" else " $rest".substring(cut.range.last + 1).trim()
        if (message.length > 2 && message.first() in "“\"" && message.last() in "”\"") message = message.drop(1).dropLast(1).trim()

        // Times belong to the words before "saying". A schedule may also name its time at the very end.
        var time = Timing.of(head, now)
        if (time.found) head = time.rest
        else if (message.isNotEmpty()) {
            val tail = Timing.of(message, now, atEnd = true)
            if (tail.found && (tail.every > 0 || kind?.groupValues?.get(1)?.isNotEmpty() == true)) { time = tail; message = tail.rest }
        }

        val number = PHONE.find(head)
        val phone = number?.value?.let(::plain).orEmpty()
        val withPlace = place != null || HAS_PLACE.containsMatchIn(head) || HAS_PLACE.matches(message.trimEnd('.', '!'))
        if (HAS_PLACE.matches(message.trimEnd('.', '!'))) message = ""
        val name = HAS_PLACE.replace(number?.let { head.removeRange(it.range) } ?: head, " ")
            .replace(re("^\\s*(?:to|for)\\s+|\\s+(?:with|and|now|please|over\\s+sms|by\\s+(?:sms|text)|via\\s+sms|to)\\s*$|[.!?,]"), " ")
            .replace(re("^\\s*(?:to|for)\\b|\\b(?:with|now|please|for)\\s*$"), " ").replace(Regex("\\s+"), " ").trim()
        if (name.lowercase().split(' ').any { it in NOT_A_PERSON }) return null

        // "Message received" and "text messages are boring" are talk, not requests.
        val long = name.split(' ').size > 4
        val clear = when {
            place != null -> !long && (phone.isNotEmpty() || name.isNotEmpty())
            kind != null -> !long && (rest.isBlank() || cut != null || phone.isNotEmpty() || time.found || withPlace ||
                kind.groupValues[1].isNotEmpty() || re("^(?:to|for)\\s").containsMatchIn(rest))
            else -> phone.isNotEmpty() || (!long && name.isNotEmpty() && (cut != null || withPlace))
        }
        if (!clear) return null
        return SmsDraft(phone, if (phone.isEmpty()) name else "", message, withPlace,
            time.found || kind?.groupValues?.get(1)?.isNotEmpty() == true, time.at, time.recurrence, time.every, time.length)
    }

    fun plain(phone: String) = phone.trim().replace(Regex("[\\s().-]"), "")
    fun valid(phone: String) = Regex("\\+?[0-9]{3,20}").matches(phone)

    private class Timing(val found: Boolean, val rest: String, val at: LocalDateTime? = null, val recurrence: String = "once",
        val every: Int = 0, val length: Int = 0) {
        companion object {
            fun of(text: String, now: LocalDateTime, atEnd: Boolean = false): Timing {
                var s = text
                var found = false
                fun take(r: Regex): MatchResult? {
                    val m = (if (atEnd) r.findAll(s).lastOrNull { s.substring(it.range.last + 1).all { c -> c in " .!" } } else r.find(s)) ?: return null
                    s = s.removeRange(m.range).replace(Regex("\\s{2,}"), " ").trim(); found = true
                    return m
                }
                take(SERIES)?.let { m ->
                    val g = m.groupValues
                    return Timing(true, s, every = minutes(g[1].ifEmpty { "1" }, g[2]), length = minutes(g[3], g[4]))
                }
                var recurrence = "once"
                var weekday: String? = null
                fun cadence() = take(CADENCE)?.let { m ->
                    recurrence = if (m.groupValues[1].isNotEmpty()) "daily" else "weekly"
                    weekday = m.groupValues[2].ifEmpty { null }
                }
                cadence()
                take(DATE)?.let { m ->
                    val n = m.groupValues.drop(1).map(String::toInt)
                    return Timing(true, s, runCatching { LocalDateTime.of(n[0], n[1], n[2], n[3], n[4]) }.getOrNull(), recurrence)
                }
                take(LATER)?.let { m ->
                    val (n, unit) = m.destructured
                    val mins = if (n.startsWith("half", true)) minutes("1", unit) / 2L else minutes(n, unit).toLong()
                    // Rounded up to a whole minute, because that is what the screen can show.
                    val at = now.plusMinutes(mins)
                    return Timing(true, s, if (at.second > 0 || at.nano > 0) at.plusMinutes(1).truncatedTo(ChronoUnit.MINUTES) else at, recurrence)
                }
                var day: String? = weekday
                fun day() { if (day == null) take(DAY)?.let { m -> day = m.value.lowercase().substringAfterLast(' ') } }
                day()
                val clock = take(CLOCK)
                if (atEnd) { day(); if (recurrence == "once") cadence(); if (day == null) day = weekday }
                if (clock == null) return Timing(found, s, null, recurrence)
                val (hh, mm, half) = clock.destructured
                var hour = hh.toInt()
                if (hour > 23 || mm.ifEmpty { "0" }.toInt() > 59) return Timing(true, s, null, recurrence)
                if (half.isNotEmpty()) hour = hour % 12 + if (half.equals("p", true)) 12 else 0
                else if (day == "tonight" && hour in 5..11) hour += 12
                val today = now.truncatedTo(ChronoUnit.DAYS).plusHours(hour.toLong()).plusMinutes(mm.ifEmpty { "0" }.toLong())
                val at = when (day) {
                    "tomorrow" -> today.plusDays(1)
                    // "At 5" said in the afternoon means five in the afternoon.
                    null, "today", "tonight" -> when {
                        today > now -> today
                        half.isEmpty() && hour in 1..11 && today.plusHours(12) > now -> today.plusHours(12)
                        else -> today.plusDays(1)
                    }
                    else -> today.with(TemporalAdjusters.nextOrSame(DayOfWeek.valueOf(day!!.uppercase()))).let { if (it > now) it else it.plusWeeks(1) }
                }
                return Timing(true, s, at, recurrence)
            }
            private fun minutes(n: String, unit: String): Int {
                val count = (n.toIntOrNull() ?: 1).coerceAtMost(100_000)
                return count * when (unit[0].lowercaseChar()) { 'm' -> 1; 'h' -> 60; else -> 1440 }
            }
        }
    }
}
