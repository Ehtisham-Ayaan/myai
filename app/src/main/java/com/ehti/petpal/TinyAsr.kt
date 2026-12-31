package com.ehti.petpal

import android.content.Context
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** The TinyASR engine, in native code. There is one for the whole app, so the model is in memory once. Use it only from [run]. */
object TinyAsr {
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "tinyasr") }
    private val library by lazy { System.loadLibrary("orbears") }
    private var loaded: File? = null
    private var turn = 0
    private var rest: ScheduledFuture<*>? = null

    fun run(f: () -> Unit) = worker.execute(f)

    /** Loads [model] unless it is there already, and starts a turn, which ends any other. Returns its number, or 0 when this phone can't. */
    fun start(ctx: Context, model: File, language: String): Int {
        rest?.cancel(false)
        try {
            library
            if (loaded != model) { loaded = null; if (!load(model.path, voices(ctx).path)) return 0; loaded = model }
            if (begin(language)) return ++turn
        } catch (_: LinkageError) { } catch (_: java.io.IOException) { }
        return 0
    }

    /** What changed, as JSON, or nothing. No [sound] ends the turn. */
    fun push(turn: Int, sound: FloatArray?): String? = if (loaded == null || turn != this.turn) null else hear(sound)?.toString(Charsets.UTF_8)

    /** The model stays a while for the next turn, and then gives back about 140 MB. */
    fun restSoon() {
        rest?.cancel(false)
        rest = worker.schedule({ if (loaded != null) { loaded = null; unload() } }, 120, TimeUnit.SECONDS)
    }

    /** The small model that tells voices from other sounds. It comes with the app, but the engine needs it as a file. */
    private fun voices(ctx: Context): File {
        val f = File(ctx.noBackupFilesDir, "silero_vad.onnx")
        val bytes = ctx.assets.open("speech/silero_vad.onnx").use { it.readBytes() }
        if (f.length() == bytes.size.toLong()) return f
        val part = File(f.path + ".part")
        part.writeBytes(bytes)
        if (!part.renameTo(f)) throw java.io.IOException("Could not save ${f.name}")
        return f
    }

    private external fun load(model: String, voices: String): Boolean
    private external fun begin(language: String): Boolean
    private external fun hear(sound: FloatArray?): ByteArray?
    private external fun unload()
}
