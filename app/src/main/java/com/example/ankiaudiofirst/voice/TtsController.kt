package com.example.ankiaudiofirst.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Thin wrapper around Android's TextToSpeech engine (M2).
 *
 * - Init is async; speak() calls before readiness are dropped (callback still
 *   fires so the caller's flow keeps moving).
 * - Uses the device default locale/language voice.
 * - interrupt=true flushes the queue (e.g. new question arrives while the
 *   previous answer is still being spoken); interrupt=false appends.
 * - speak(..., onDone) fires the callback when the utterance finishes (or
 *   errors/stops) — used to sequence mic listening after speech (M4).
 */
class TtsController(context: Context) {

    private var tts: TextToSpeech? = null
    private var ready = false
    private var utteranceCounter = 0
    private val pendingDone = ConcurrentHashMap<String, () -> Unit>()

    /** When true, speak() is a no-op. UI exposes this as a mute toggle. */
    @Volatile
    var muted = false

    private val initListener = TextToSpeech.OnInitListener { status ->
        ready = (status == TextToSpeech.SUCCESS)
        if (ready) {
            tts?.language = Locale.getDefault()
        }
    }

    init {
        tts = TextToSpeech(context.applicationContext, initListener)
    }

    fun speak(text: String?, interrupt: Boolean = true, onDone: (() -> Unit)? = null) {
        if (!ready || muted) {
            onDone?.invoke()
            return
        }
        val clean = text?.trim()
        if (clean.isNullOrEmpty()) {
            onDone?.invoke()
            return
        }

        val utteranceId = "u${utteranceCounter++}"
        if (onDone != null) {
            pendingDone[utteranceId] = onDone
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}

                override fun onDone(id: String?) {
                    fire(id)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    fire(id)
                }

                override fun onError(id: String?, errorCode: Int) {
                    fire(id)
                }

                override fun onStop(id: String?, interrupted: Boolean) {
                    fire(id)
                }
            })
        }

        val queueMode = if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        tts?.speak(clean, queueMode, null, utteranceId)
    }

    /** Fire the pending completion callback for an utterance (any TTS thread). */
    private fun fire(id: String?) {
        val cb = id?.let { pendingDone.remove(it) }
        cb?.invoke()
    }

    fun stop() {
        tts?.stop()
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = false
        pendingDone.clear()
    }
}
