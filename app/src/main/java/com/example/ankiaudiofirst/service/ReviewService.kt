package com.example.ankiaudiofirst.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.media.VolumeProvider
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.widget.Toast
import com.example.ankiaudiofirst.R
import com.example.ankiaudiofirst.anki.AnkiContract
import com.example.ankiaudiofirst.anki.AnkiProvider
import com.example.ankiaudiofirst.ui.MainActivity
import com.example.ankiaudiofirst.voice.HtmlSanitizer
import com.example.ankiaudiofirst.voice.TtsController
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * M3+M4 — Foreground review service with screen-off volume-rocker control
 * and voice command grading.
 *
 * Per card:
 *   1. Query next due card, speak the question via TTS
 *   2. Listen via mic for the user's spoken answer (logged for now)
 *   3. Speak the card's real answer text
 *   4. Listen via mic for a rating command: again/hard/good/easy
 *   5. Grade and advance; repeat until no due cards
 *
 * Volume keys work as fallback at every step:
 *   QUESTION/LISTEN_ANSWER: Vol+ = show answer     Vol− = skip (bury)
 *   ANSWER/LISTEN_RATING:   Vol+ = grade Good      Vol− = grade Again
 *   DONE:                   Vol+ = start over      Vol− = stop service
 *
 * Mic capture works with the screen off thanks to the partial wake lock +
 * foreground service. Recognition restarts a few times on silence/no-match,
 * then leaves grading to the volume keys.
 */
class ReviewService : Service() {

    companion object {
        const val TAG = "ReviewService"
        const val ACTION_START = "com.example.ankiaudiofirst.action.START_REVIEW"
        const val ACTION_STOP = "com.example.ankiaudiofirst.action.STOP_REVIEW"
        private const val CHANNEL_ID = "anki_audio_review"
        private const val NOTIFICATION_ID = 42

        private const val LISTEN_ANSWER = 0
        private const val LISTEN_RATING = 1
        private const val MAX_SPEECH_RETRIES = 6

        private const val CMD_NONE = 0
        private const val CMD_STOP = 1
        private const val CMD_SKIP = 2
        private const val CMD_REPEAT = 3
    }

    private enum class State { IDLE, QUESTION, LISTEN_ANSWER, ANSWER, LISTEN_RATING, DONE }

    private lateinit var provider: AnkiProvider
    private lateinit var tts: TtsController
    private lateinit var wakeLock: android.os.PowerManager.WakeLock
    private lateinit var session: MediaSession
    private lateinit var mainHandler: Handler
    private lateinit var executor: ExecutorService

    private var state = State.IDLE
    private var currentCard: AnkiProvider.DueCard? = null
    private var lastAnsweredKey: String? = null
    private var silentPlayer: MediaPlayer? = null

    private var speech: SpeechRecognizer? = null
    private var listeningFor = LISTEN_ANSWER
    private var speechRetries = 0
    private var keysOnlyAnnounced = false
    private var lastSpokenQuestion: String? = null
    private var lastSpokenAnswer: String? = null

    private val volumeProvider = object : VolumeProvider(VolumeProvider.VOLUME_CONTROL_RELATIVE, 100, 50) {
        override fun onAdjustVolume(direction: Int) {
            Log.d(TAG, "onAdjustVolume dir=$direction state=$state")
            when (direction) {
                1 -> onVolumeUp()
                -1 -> onVolumeDown()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "onCreate")
        provider = AnkiProvider(this)
        tts = TtsController(this)
        mainHandler = Handler(Looper.getMainLooper())
        executor = Executors.newSingleThreadExecutor()

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AnkiAudioFirst:review")
        wakeLock.setReferenceCounted(false)

        setupMediaSession()
        setupSpeech()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Log.d(TAG, "stop requested")
                stopReview()
                return START_NOT_STICKY
            }
            else -> startReview()
        }
        return START_STICKY
    }

    private fun setupMediaSession() {
        session = MediaSession(this, "AnkiAudioFirst")
        session.setPlaybackToRemote(volumeProvider)
        session.setFlags(
            MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
        )
        session.setCallback(object : MediaSession.Callback() {})
        session.setSessionActivity(
            PendingIntent.getActivity(
                this, 1, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                .setActions(
                    PlaybackState.ACTION_PLAY or
                        PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_STOP or
                        PlaybackState.ACTION_PLAY_PAUSE
                )
                .build()
        )
        session.setActive(true)
        Log.d(TAG, "MediaSession active (volume rocker routed here)")
    }

    /** SpeechRecognizer must be created/used on the main (looper) thread. */
    private fun setupSpeech() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Log.w(TAG, "speech recognition not available on this device")
            return
        }
        speech = SpeechRecognizer.createSpeechRecognizer(this)
        speech?.setRecognitionListener(recognitionListener)
        Log.d(TAG, "SpeechRecognizer ready")
    }

    private fun startListening() {
        val sr = speech ?: return
        if (speechRetries >= MAX_SPEECH_RETRIES) {
            Log.d(TAG, "speech retries exhausted — volume keys only from here")
            return
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            // Give the user a comfortable window to answer.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 8000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)
        }
        try {
            sr.startListening(intent)
            updateNotification(
                if (listeningFor == LISTEN_ANSWER) "Listening for your answer…"
                else "Listening: say good, again, easy, hard, or stop"
            )
            Log.d(TAG, "listening (mic) for=$listeningFor retries=$speechRetries")
        } catch (e: Exception) {
            Log.e(TAG, "startListening failed", e)
        }
    }

    private fun cancelListening() {
        try {
            speech?.cancel()
        } catch (e: Exception) {
            Log.w(TAG, "cancel listening failed", e)
        }
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            Log.d(TAG, "mic ready")
        }

        override fun onBeginningOfSpeech() {
            Log.d(TAG, "speech started")
        }

        override fun onRmsChanged(rmsdB: Float) {}

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            Log.d(TAG, "speech ended")
        }

        override fun onError(error: Int) {
            val name = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH -> "NO_MATCH"
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "SPEECH_TIMEOUT"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "PERMISSIONS"
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "BUSY"
                SpeechRecognizer.ERROR_CLIENT -> "CLIENT"
                SpeechRecognizer.ERROR_NETWORK -> "NETWORK"
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "NETWORK_TIMEOUT"
                SpeechRecognizer.ERROR_AUDIO -> "AUDIO"
                else -> error.toString()
            }
            Log.d(TAG, "speech error: $name for=$listeningFor")

            when {
                // Mic permission missing → stop retrying, volume keys still work.
                error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    mainHandler.post {
                        keysOnlyAnnounced = true
                        updateNotification("Mic permission missing — volume keys only")
                        tts.speak("Microphone permission is missing. Use volume keys.")
                    }
                }
                // Silence/no-match → listen again (bounded), then volume keys take over.
                error == SpeechRecognizer.ERROR_NO_MATCH ||
                    error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    speechRetries++
                    mainHandler.post {
                        if (speechRetries >= MAX_SPEECH_RETRIES && !keysOnlyAnnounced) {
                            keysOnlyAnnounced = true
                            updateNotification("Voice not heard — volume keys only")
                            tts.speak("I can't hear you. Use volume keys: up for good, down for again.")
                        }
                        startListening()
                    }
                }
                error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    mainHandler.post { startListening() }
                }
            }
        }

        override fun onResults(results: Bundle?) {
            val best = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
            Log.d(TAG, "heard: \"$best\" for=$listeningFor")

            mainHandler.post {
                when (listeningFor) {
                    LISTEN_ANSWER -> onAnswerHeard(best)
                    LISTEN_RATING -> onRatingHeard(best)
                }
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {}

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    /** User spoke after the question was read. */
    private fun onAnswerHeard(text: String?) {
        when (parseCommand(text)) {
            CMD_STOP -> {
                speakGoodbyeAndStop()
                return
            }
            CMD_SKIP -> {
                skipCard()
                return
            }
            CMD_REPEAT -> {
                repeatQuestion()
                return
            }
        }

        if (text.isNullOrBlank()) {
            // Nothing useful captured — just reveal the answer anyway.
            revealAnswer()
            return
        }

        Log.d(TAG, "spoken answer: \"$text\"")
        lastSpokenAnswer = text
        updateNotification("You said: $text")
        Toast.makeText(applicationContext, "You said: $text", Toast.LENGTH_SHORT).show()
        revealAnswer()
    }

    /** User spoke after the real answer was read. */
    private fun onRatingHeard(text: String?) {
        when (parseCommand(text)) {
            CMD_STOP -> {
                speakGoodbyeAndStop()
                return
            }
            CMD_SKIP -> {
                skipCard()
                return
            }
        }

        val ease = parseRating(text)
        if (ease != null) {
            grade(ease)
        } else {
            // Nonsense or nothing — tell the user the options instead of
            // silently looping, then listen again.
            Log.d(TAG, "no rating understood — prompting")
            updateNotification("Didn't understand — say good, again, easy, hard, or stop")
            tts.speak("Sorry, I didn't catch that. Say good, again, easy, hard, or stop.", onDone = {
                mainHandler.post { startListening() }
            })
        }
    }

    private fun repeatQuestion() {
        state = State.IDLE
        cancelListening()
        val spoken = lastSpokenQuestion ?: run {
            loadNextCard()
            return
        }
        Log.d(TAG, "repeating question")
        updateNotification("Repeating question")
        tts.speak(spoken, onDone = {
            mainHandler.post {
                state = State.LISTEN_ANSWER
                listeningFor = LISTEN_ANSWER
                speechRetries = 0
                keysOnlyAnnounced = false
                startListening()
            }
        })
    }

    private fun speakGoodbyeAndStop() {
        Log.d(TAG, "stop voice command heard")
        updateNotification("Stopping review")
        tts.speak("Okay, stopping the review.", onDone = {
            mainHandler.post { stopReview() }
        })
        // Safety net in case the onDone callback never fires.
        mainHandler.postDelayed({ if (state != State.IDLE) stopReview() }, 4000)
    }

    /** Detect control commands that work at any listen stage. */
    private fun parseCommand(text: String?): Int {
        if (text.isNullOrBlank()) return CMD_NONE
        val t = text.lowercase().trim()
        return when {
            t.contains("stop") || t.contains("exit") || t.contains("quit") ||
                t.contains("cancel") || t.contains("finish") -> CMD_STOP
            t.contains("skip") || t.contains("next") -> CMD_SKIP
            t.contains("repeat") || t.contains("question again") ||
                t.contains("repeat question") || t.contains("say it again") -> CMD_REPEAT
            else -> CMD_NONE
        }
    }

    /** Token-overlap similarity between spoken answer and the real answer. */
    private fun computeSimilarity(spoken: String?, real: String?): Float {
        if (spoken.isNullOrBlank() || real.isNullOrBlank()) return 0f
        fun tokens(s: String) =
            s.lowercase()
                .replace(Regex("[^a-z0-9 ]"), " ")
                .split(Regex("\\s+"))
                .filter { it.length > 1 }
                .toSet()
        val s = tokens(spoken)
        val r = tokens(real)
        if (r.isEmpty()) return 0f
        val overlap = s.intersect(r).size.toFloat()
        val score = overlap / r.size
        Log.d(TAG, "similarity spoken=$spoken real=$real overlap=$overlap total=${r.size}")
        return if (score > 0.9f) 1.0f else score
    }

    /** Map a spoken rating command to an ease value. */
    private fun parseRating(text: String?): Int? {
        val t = text?.lowercase()?.trim() ?: return null
        return when {
            t.contains("again") || t.contains("wrong") ||
                t.contains("don't know") || t.contains("dont know") -> AnkiContract.EASE_1
            t.contains("hard") -> AnkiContract.EASE_2
            t.contains("good") || t.contains("correct") ||
                t.contains("right") || t.contains("yes") -> AnkiContract.EASE_3
            t.contains("easy") -> AnkiContract.EASE_4
            else -> null
        }
    }

    private fun startForegroundNow() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Audio review",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }

        val stopIntent = Intent(this, ReviewService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val openIntent = Intent(this, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notif: Notification =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("Anki audio review running")
                    .setContentText("Say 'good'/'again' or Vol+ / Vol−")
                    .setContentIntent(openPi)
                    .addAction(0, "Stop", stopPi)
                    .setOngoing(true)
                    .build()
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("Anki audio review running")
                    .setContentText("Say 'good'/'again' or Vol+ / Vol−")
                    .setContentIntent(openPi)
                    .build()
            }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID, notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
        wakeLock.acquire()
        startSilentPlayback()
        Log.d(TAG, "foreground started, wake lock held")
    }

    /** Update the notification text so the user can see the live state. */
    private fun updateNotification(text: String) {
        try {
            val builder =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Notification.Builder(this, CHANNEL_ID)
                } else {
                    @Suppress("DEPRECATION")
                    Notification.Builder(this)
                }
            val notif = builder
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Anki audio review")
                .setContentText(text)
                .setOngoing(true)
                .build()
            // Re-post via startForeground so the FGS association is kept intact.
            startForeground(NOTIFICATION_ID, notif)
        } catch (e: Exception) {
            Log.w(TAG, "notification update failed", e)
        }
    }

    /**
     * Keep a silent looping track on STREAM_MUSIC so the system treats this
     * session as "music actively playing". Many OEM ROMs only route volume
     * keys to a MediaSession while the music stream is active; without this
     * the keys fall through to the system volume dialog after TTS stops.
     */
    private fun startSilentPlayback() {
        try {
            if (silentPlayer == null) {
                silentPlayer = MediaPlayer.create(this, R.raw.silent_loop).apply {
                    isLooping = true
                    setVolume(0f, 0f)
                }
            }
            silentPlayer?.start()
            Log.d(TAG, "silent playback started")
        } catch (e: Exception) {
            Log.w(TAG, "silent playback failed to start", e)
        }
    }

    private fun stopSilentPlayback() {
        try {
            silentPlayer?.stop()
            silentPlayer?.release()
            silentPlayer = null
            Log.d(TAG, "silent playback stopped")
        } catch (e: Exception) {
            Log.w(TAG, "silent playback stop failed", e)
        }
    }

    private fun startReview() {
        startForegroundNow()
        loadNextCard()
    }

    private fun cardKey(card: AnkiProvider.DueCard) = "${card.noteId}:${card.cardOrd}"

    private fun loadNextCard() {
        state = State.IDLE
        cancelListening()
        executor.execute {
            try {
                val card = provider.queryNextDueCard()
                mainHandler.post {
                    if (card == null) {
                        state = State.DONE
                        currentCard = null
                        lastAnsweredKey = null
                        updateNotification("No due cards — vol+ restart, vol− stop")
                        tts.speak("No due cards. Volume up to restart, volume down to stop.")
                        Log.d(TAG, "no due cards — DONE state")
                    } else {
                        val isRepeat = cardKey(card) == lastAnsweredKey
                        currentCard = card
                        executor.execute {
                            try {
                                val text = provider.queryCardText(card.noteId, card.cardOrd)
                                val spoken = HtmlSanitizer.sanitizeForTts(
                                    if (isRepeat) text?.answer else text?.question
                                ) ?: "No text on this card."
                                mainHandler.post {
                                    state = State.QUESTION
                                    if (!isRepeat) lastSpokenQuestion = spoken
                                    updateNotification("Question — say your answer, or vol+ to see it")
                                    Log.d(TAG, "showing question noteId=${card.noteId} ord=${card.cardOrd} repeat=$isRepeat")
                                    tts.speak(spoken, onDone = {
                                        mainHandler.post {
                                            // Question fully spoken → listen for the answer.
                                            state = State.LISTEN_ANSWER
                                            listeningFor = LISTEN_ANSWER
                                            speechRetries = 0
                                            startListening()
                                        }
                                    })
                                }
                            } catch (e: Exception) {
                                Log.e(TAG, "queryCardText failed", e)
                                mainHandler.post {
                                    state = State.LISTEN_ANSWER
                                    listeningFor = LISTEN_ANSWER
                                    speechRetries = 0
                                    tts.speak("Error loading card text.", onDone = {
                                        mainHandler.post { startListening() }
                                    })
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "queryNextDueCard failed", e)
                mainHandler.post {
                    state = State.DONE
                    tts.speak("Error querying AnkiDroid. Volume down to stop.")
                }
            }
        }
    }

    private fun revealAnswer() {
        val card = currentCard ?: return
        state = State.IDLE
        executor.execute {
            try {
                val text = provider.queryCardText(card.noteId, card.cardOrd)
                val spoken = HtmlSanitizer.sanitizeForTts(text?.answer) ?: "No answer text."
            mainHandler.post {
                state = State.ANSWER
                updateNotification("Answer — say good, again, easy, hard, or stop")
                Log.d(TAG, "revealing answer noteId=${card.noteId}")
                val spokenNow = lastSpokenAnswer
                val similarity = if (spokenNow != null && text?.answer != null) {
                    computeSimilarity(spokenNow, text.answer)
                } else {
                    0f
                }
                updateNotification("Answer — you said \"$spokenNow\" (match: ${(similarity * 100).toInt()}%)")
                Log.d(TAG, "answer similarity spoken=\"$spokenNow\" real=\"${text?.answer}\" sim=$similarity")
                Toast.makeText(applicationContext, "You said: $spokenNow", Toast.LENGTH_SHORT).show()
                    tts.speak(spoken, onDone = {
                        mainHandler.post {
                            // Answer spoken → listen for the rating command.
                            state = State.LISTEN_RATING
                            listeningFor = LISTEN_RATING
                            speechRetries = 0
                            startListening()
                        }
                    })
                }
            } catch (e: Exception) {
                Log.e(TAG, "reveal failed", e)
                mainHandler.post {
                    state = State.LISTEN_RATING
                    listeningFor = LISTEN_RATING
                    speechRetries = 0
                    tts.speak("Error loading answer.", onDone = {
                        mainHandler.post { startListening() }
                    })
                }
            }
        }
    }

    private fun skipCard() {
        val card = currentCard ?: return
        state = State.IDLE
        cancelListening()
        executor.execute {
            try {
                provider.buryCard(card.noteId, card.cardOrd)
                Log.d(TAG, "buried noteId=${card.noteId}")
                mainHandler.post {
                    Toast.makeText(applicationContext, "Skipped card", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Log.e(TAG, "bury failed", e)
            }
            mainHandler.post { loadNextCard() }
        }
    }

    private fun grade(ease: Int) {
        val card = currentCard ?: return
        state = State.IDLE
        cancelListening()
        executor.execute {
            try {
                val ok = provider.writeEase(card.noteId, card.cardOrd, ease)
                if (ok) lastAnsweredKey = cardKey(card)
                Log.d(TAG, "graded ease=$ease rows=$ok noteId=${card.noteId}")
                mainHandler.post {
                    val label = when (ease) {
                        AnkiContract.EASE_1 -> "Again"
                        AnkiContract.EASE_2 -> "Hard"
                        AnkiContract.EASE_3 -> "Good"
                        AnkiContract.EASE_4 -> "Easy"
                        else -> ease.toString()
                    }
                    Toast.makeText(applicationContext, "Graded: $label", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Log.e(TAG, "grade failed", e)
            }
            mainHandler.post { loadNextCard() }
        }
    }

    private fun onVolumeUp() {
        when (state) {
            State.LISTEN_ANSWER -> revealAnswer()
            State.QUESTION -> revealAnswer()
            State.ANSWER, State.LISTEN_RATING -> grade(AnkiContract.EASE_3) // Good
            State.DONE -> loadNextCard()
            State.IDLE -> {}
        }
    }

    private fun onVolumeDown() {
        when (state) {
            State.LISTEN_ANSWER, State.QUESTION -> skipCard()
            State.ANSWER, State.LISTEN_RATING -> grade(AnkiContract.EASE_1) // Again
            State.DONE -> {
                tts.speak("Stopping review.")
                mainHandler.postDelayed({ stopReview() }, 1200)
            }
            State.IDLE -> {}
        }
    }

    private fun stopReview() {
        Log.d(TAG, "stopReview")
        tts.shutdown()
        stopSilentPlayback()
        cancelListening()
        try {
            speech?.destroy()
            speech = null
        } catch (e: Exception) {
            Log.w(TAG, "speech destroy failed", e)
        }
        try {
            if (wakeLock.isHeld) wakeLock.release()
        } catch (e: Exception) {
            Log.w(TAG, "wakelock release failed", e)
        }
        try {
            session.isActive = false
            session.release()
        } catch (e: Exception) {
            Log.w(TAG, "session release failed", e)
        }
        executor.shutdown()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        Log.d(TAG, "onDestroy")
        if (::executor.isInitialized && !executor.isShutdown) executor.shutdown()
        if (::tts.isInitialized) tts.shutdown()
        if (silentPlayer != null) stopSilentPlayback()
        try {
            speech?.destroy()
            speech = null
        } catch (_: Exception) {}
        try {
            if (wakeLock.isHeld) wakeLock.release()
        } catch (_: Exception) {}
        try {
            if (::session.isInitialized) {
                session.isActive = false
                session.release()
            }
        } catch (_: Exception) {}
        super.onDestroy()
    }
}
