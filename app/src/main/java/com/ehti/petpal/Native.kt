package com.ehti.petpal

/** The language model, in native code. Call everything except [stop] from one thread. */
object Native {
    init { System.loadLibrary("petpal") }
    /** [kind] is 0 for spoken text, 1 for thoughts, 2 for progress only. */
    fun interface OnText { fun onText(kind: Int, b: ByteArray) }
    /** Returns what went wrong, or nothing. */
    external fun load(libDir: ByteArray, path: ByteArray, threads: Int, ctx: Int): ByteArray
    external fun prime(messages: ByteArray, tools: ByteArray, think: Boolean): ByteArray
    external fun chat(messages: ByteArray, tools: ByteArray, think: Boolean, max: Int, maxThoughts: Int, temp: Float, cb: OnText): ByteArray
    external fun unload()
    external fun stop()
    external fun arm()
    external fun used(): Int
    external fun limit(): Int
    external fun canThink(): Boolean
    external fun canUseTools(): Boolean
    external fun speed(): Float
}
