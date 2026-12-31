package com.ehti.petpal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class SmsWordsTest {
    private val now = LocalDateTime.of(2026, 12, 31, 14, 0) // a Thursday
    private fun read(s: String) = SmsWords.read(s, now)
    private fun at(d: Int, h: Int, m: Int = 0) = if (d > 31) LocalDateTime.of(2027, 1, d - 31, h, m) else LocalDateTime.of(2026, 12, d, h, m)

    @Test fun sendsNow() {
        assertEquals(SmsDraft(phone = "+12025550100", message = "I'm on my way"), read("Text +1 202 555 0100 saying I'm on my way"))
        assertEquals(SmsDraft(name = "Ali", message = "I am late"), read("please text Ali that I am late"))
        assertEquals(SmsDraft(name = "my brother", message = "call me"), read("Send a message to my brother: call me"))
        assertEquals(SmsDraft(phone = "02025550100"), read("send an sms to 0202-5550100"))
        assertEquals(SmsDraft(), read("Send a text"))
    }

    /** TinyASR writes commas and full stops. */
    @Test fun spokenRequestsHavePunctuation() {
        assertEquals(SmsDraft(name = "Sarah", message = "I will be late."), read("Send a message to Sarah saying, I will be late."))
        assertEquals(SmsDraft(name = "Ali", message = "good morning.", timed = true, at = at(32, 9)), read("Text Ali tomorrow at 9, saying good morning."))
        assertEquals(SmsDraft(phone = "02025550100", message = "hello."), read("Text 02025550100, saying hello."))
        assertEquals("Good night.", read("Text Ali, saying, “Good night.”")?.message)
        assertEquals("don't forget the cake.", read("Schedule a text to Ahmed on Friday at 6:30 PM, saying don't forget the cake.")?.message)
    }

    @Test fun timesInTheMessageStayInTheMessage() {
        assertEquals(SmsDraft(name = "Ali", message = "meet me at 5 pm tomorrow"), read("Text Ali saying meet me at 5 pm tomorrow"))
        assertEquals(SmsDraft(phone = "12345", message = "take your pills daily"), read("text 12345 saying take your pills daily"))
    }

    @Test fun schedules() {
        assertEquals(SmsDraft(phone = "+12025550100", message = "good morning", timed = true, at = at(32, 9)),
            read("Text +12025550100 tomorrow at 9 am saying good morning"))
        assertEquals(SmsDraft(phone = "02025550100", message = "hi", timed = true, at = at(32, 9)),
            read("Schedule a text to 0202 5550100 saying hi tomorrow at 9 a.m."))
        assertEquals(SmsDraft(phone = "12345", message = "hi", timed = true, recurrence = "daily"), read("Send an SMS to 12345 daily saying hi"))
        assertEquals(SmsDraft(name = "Sara", message = "wake up", timed = true, at = at(32, 7, 30), recurrence = "daily"),
            read("Send a text to Sara every day at 7:30 am saying wake up"))
        assertEquals(at(35, 18), read("schedule a text to Ali on Monday at 6 pm: gym?")?.at)
        assertEquals(at(31, 14, 30), read("text Ali in 30 minutes saying done")?.at)
        assertEquals(at(31, 14, 30), read("text Ali in half an hour saying done")?.at)
        assertEquals(at(31, 17), read("text Ali at 5 saying done")?.at)
        assertEquals(at(31, 21), read("text Ali tonight at 9 saying good night")?.at)
        assertEquals(LocalDateTime.of(2027, 2, 1, 8, 5), read("schedule sms to 12345 2027-02-01 08:05 saying hi")?.at)
        assertEquals(SmsDraft(timed = true), read("schedule a text message"))
    }

    @Test fun repeats() {
        assertEquals(SmsDraft(phone = "+12025550100", message = "Hello", timed = true, everyMinutes = 2, forMinutes = 10),
            read("Send message to +12025550100 saying Hello after every 2 minutes for 10 minutes"))
        val d = read("Text +12025550100 every 15 minutes for 2 hours: Check in")!!
        assertEquals(listOf(15, 120, "Check in"), listOf(d.everyMinutes, d.forMinutes, d.message))
        assertEquals(SmsDraft(name = "mom", location = true, timed = true, everyMinutes = 30, forMinutes = 180),
            read("Send my live location to mom every 30 minutes for 3 hours"))
    }

    @Test fun location() {
        assertEquals(SmsDraft(phone = "+12025550100", location = true), read("Send my location to +12025550100"))
        assertEquals(SmsDraft(name = "Ali", location = true), read("text Ali my current location"))
        assertEquals(SmsDraft(name = "Ali", location = true), read("share my live location with Ali"))
        assertEquals(SmsDraft(name = "Ali", location = true, message = "come here"), read("text Ali with my location saying come here"))
        assertNotNull(read("text Ali where I am"))
    }

    @Test fun ordinaryTalkIsLeftAlone() {
        listOf("How do I schedule a daily SMS?", "Text messages are boring, that is what I think", "send me a text that is funny", "message received",
            "text me something nice", "Schedule a WhatsApp text tomorrow", "Send email every 2 minutes for 10 minutes", "where am I", "text",
            "write a message about the stars and the moon", "I will text Ali that I am late", "send a hug to Ali", "tell me about text messages")
            .forEach { assertNull(it, read(it)) }
    }
}
