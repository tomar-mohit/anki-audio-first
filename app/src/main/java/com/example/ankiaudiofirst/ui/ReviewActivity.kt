package com.example.ankiaudiofirst.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.ankiaudiofirst.anki.AnkiContract
import com.example.ankiaudiofirst.anki.AnkiProvider
import com.example.ankiaudiofirst.voice.HtmlSanitizer
import com.example.ankiaudiofirst.voice.TtsController

/**
 * M1+M2 — Manual review loop with TTS.
 *
 * Flow per card:
 *   1. Query next due card from AnkiDroid (/schedule)
 *   2. Show sanitized question text, SPEAK it via TTS
 *   3. User taps "Show Answer" → answer text revealed, SPEAK it, ease buttons appear
 *   4. User taps an ease button (Again/Hard/Good/Easy — only BUTTON_COUNT shown)
 *   5. Write ease back to AnkiDroid, advance to next card
 *   6. Repeat until no due cards
 *
 * "Skip / Next Card" BURIES the card via the provider's BURY write column —
 * otherwise AnkiDroid just keeps returning the same still-due card.
 *
 * Runs provider calls on a background thread; results posted to main thread.
 */
class ReviewActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var cardTextView: TextView
    private lateinit var hintView: TextView
    private lateinit var btnShowAnswer: Button
    private lateinit var btnSkipCard: Button
    private lateinit var btnMute: Button
    private lateinit var easeButtonsContainer: LinearLayout

    private lateinit var ankiProvider: AnkiProvider
    private lateinit var tts: TtsController
    private lateinit var mainHandler: Handler

    private var currentCard: AnkiProvider.DueCard? = null
    private var lastAnsweredKey: String? = null
    private var answerShown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        ankiProvider = AnkiProvider(this)
        tts = TtsController(this)
        mainHandler = Handler(Looper.getMainLooper())

        buildUI()

        loadNextCard()
    }

    private fun buildUI() {
        val root = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
            orientation = LinearLayout.VERTICAL
            setPadding(16, 16, 16, 16)
        }

        statusView = TextView(this).apply {
            text = "Loading..."
            textSize = 16f
        }
        root.addView(statusView)

        cardTextView = TextView(this).apply {
            text = ""
            textSize = 24f
            setPadding(0, 24, 0, 24)
        }
        root.addView(cardTextView)

        hintView = TextView(this).apply {
            text = "Tap to show answer"
            textSize = 14f
            alpha = 0.7f
        }
        root.addView(hintView)

        btnShowAnswer = Button(this).apply {
            text = "Show Answer"
            setOnClickListener { showAnswer() }
            visibility = View.VISIBLE
        }
        root.addView(btnShowAnswer)

        easeButtonsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        root.addView(easeButtonsContainer)

        btnMute = Button(this).apply {
            text = "Mute"
            setOnClickListener {
                tts.muted = !tts.muted
                text = if (tts.muted) "Unmute" else "Mute"
                if (tts.muted) tts.stop()
            }
        }
        root.addView(btnMute)

        btnSkipCard = Button(this).apply {
            text = "Skip / Next Card"
            setOnClickListener { skipCard() }
        }
        root.addView(btnSkipCard)

        setContentView(root)
    }

    override fun onDestroy() {
        tts.shutdown()
        super.onDestroy()
    }

    private fun cardKey(card: AnkiProvider.DueCard) = "${card.noteId}:${card.cardOrd}"

    private fun loadNextCard() {
        statusView.text = "Loading next card..."
        cardTextView.text = ""
        hintView.text = "Loading..."
        btnShowAnswer.visibility = View.GONE
        easeButtonsContainer.visibility = View.GONE
        answerShown = false
        currentCard = null

        Thread {
            try {
                val card = ankiProvider.queryNextDueCard()

                if (card == null) {
                    mainHandler.post {
                        statusView.text = "No due cards"
                        cardTextView.text = "Your AnkiDroid deck is up to date — nothing due right now."
                        hintView.text = ""
                        btnShowAnswer.visibility = View.GONE
                        easeButtonsContainer.visibility = View.GONE
                        btnSkipCard.text = "Restart Review"
                        lastAnsweredKey = null
                        tts.speak("No due cards. Deck is up to date.")
                    }
                    return@Thread
                }

                // If we just answered this exact card and it came straight back,
                // AnkiDroid still has it at the top of its queue (e.g. learning
                // step scheduled within minutes). Surface it clearly.
                val isRepeat = cardKey(card) == lastAnsweredKey
                currentCard = card

                val text = ankiProvider.queryCardText(card.noteId, card.cardOrd)

                mainHandler.post {
                    if (isRepeat) {
                        statusView.text = "Same card still due (learning step)"
                        hintView.text = "Tap Skip to bury it, or answer again."
                    } else {
                        statusView.text = "Question (${card.buttonCount} buttons)"
                        hintView.text = "Tap to show answer"
                    }
                    val displayText = HtmlSanitizer.sanitizeForTts(
                        if (isRepeat) text?.answer else text?.question
                    ) ?: "(no text)"
                    cardTextView.text = displayText
                    tts.speak(displayText)
                    btnShowAnswer.visibility = View.VISIBLE
                    btnShowAnswer.text = if (isRepeat) "Show Answer (again)" else "Show Answer"
                    easeButtonsContainer.visibility = View.GONE
                    btnSkipCard.text = "Skip / Next Card"
                    answerShown = false
                }
            } catch (e: Exception) {
                mainHandler.post {
                    statusView.text = "Error"
                    cardTextView.text = "Failed to load card: ${e.message}"
                    btnShowAnswer.visibility = View.GONE
                    easeButtonsContainer.visibility = View.GONE
                    btnSkipCard.text = "Retry"
                    Toast.makeText(this@ReviewActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** Skip = bury the current card, then load the next one. */
    private fun skipCard() {
        val card = currentCard
        if (card == null) {
            // No card loaded ("No due cards" state) — just re-query.
            loadNextCard()
            return
        }

        statusView.text = "Burying card..."

        Thread {
            try {
                val ok = ankiProvider.buryCard(card.noteId, card.cardOrd)
                mainHandler.post {
                    if (!ok) {
                        Toast.makeText(this@ReviewActivity, "Bury failed — re-querying anyway.", Toast.LENGTH_SHORT).show()
                    }
                    loadNextCard()
                }
            } catch (e: Exception) {
                mainHandler.post {
                    Toast.makeText(this@ReviewActivity, "Bury failed: ${e.message}", Toast.LENGTH_LONG).show()
                    loadNextCard()
                }
            }
        }.start()
    }

    private fun showAnswer() {
        val card = currentCard ?: return
        if (answerShown) return

        answerShown = true
        hintView.text = ""

        val text = ankiProvider.queryCardText(card.noteId, card.cardOrd)
        val spoken = HtmlSanitizer.sanitizeForTts(text?.answer)
        mainHandler.post {
            cardTextView.text = spoken ?: "(no answer text)"
            tts.speak(spoken)
            btnShowAnswer.visibility = View.GONE
            showEaseButtons(card.buttonCount)
        }
    }

    private fun showEaseButtons(buttonCount: Int) {
        easeButtonsContainer.removeAllViews()

        val easeLabels = listOf("Again", "Hard", "Good", "Easy")
        val easeValues = listOf(AnkiContract.EASE_1, AnkiContract.EASE_2, AnkiContract.EASE_3, AnkiContract.EASE_4)

        val count = buttonCount.coerceAtLeast(1).coerceAtMost(4)
        for (i in 0 until count) {
            val btn = Button(this).apply {
                text = easeLabels[i]
                setOnClickListener { onEaseSelected(easeValues[i]) }
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                )
                setPadding(8, 8, 8, 8)
                textSize = 16f
            }
            easeButtonsContainer.addView(btn)
        }

        easeButtonsContainer.visibility = View.VISIBLE
        statusView.text = "Answer — choose ease"
    }

    private fun onEaseSelected(ease: Int) {
        val card = currentCard ?: return
        tts.stop()
        statusView.text = "Writing ease..."

        Thread {
            try {
                val ok = ankiProvider.writeEase(card.noteId, card.cardOrd, ease)
                mainHandler.post {
                    if (ok) {
                        lastAnsweredKey = cardKey(card)
                        loadNextCard()
                    } else {
                        statusView.text = "Write failed"
                        Toast.makeText(this@ReviewActivity, "Ease write returned 0 rows.", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    statusView.text = "Error"
                    Toast.makeText(this@ReviewActivity, "Write failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }
}
