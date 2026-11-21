package com.example.ankiaudiofirst.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.ankiaudiofirst.R
import com.example.ankiaudiofirst.anki.AnkiContract
import com.example.ankiaudiofirst.anki.AnkiProvider
import com.example.ankiaudiofirst.service.ReviewService

/**
 * M0 — Provider round-trip verification activity (no UI polish, no voice).
 *
 * Flow:
 *   1. Check AnkiDroid installed
 *   2. Request com.ichi2.anki.permission.READ_WRITE_DATABASE at runtime
 *   3. Query next due card (prints note ID, button count, etc.)
 *   4. Write EASE_2 ("Good") back for that card
 *   5. Report success/failure in the UI
 *
 * Runs provider calls on a background thread; results posted to main thread.
 * All provider errors are caught and shown in the UI instead of crashing.
 */
class MainActivity : AppCompatActivity() {

    private val PERMISSION_READ_WRITE_DATABASE =
        "com.ichi2.anki.permission.READ_WRITE_DATABASE"
    private val PERMISSION_REQUEST_CODE = 1001

    private lateinit var statusView: TextView
    private lateinit var outputView: TextView
    private lateinit var btnCheck: Button
    private lateinit var btnQuery: Button
    private lateinit var btnWrite: Button
    private lateinit var btnStartReview: Button
    private lateinit var btnStartAudio: Button

    private lateinit var ankiProvider: AnkiProvider
    private var lastDueCard: AnkiProvider.DueCard? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusView = findViewById(R.id.status)
        outputView = findViewById(R.id.output)
        btnCheck = findViewById(R.id.btn_check_ankidroid)
        btnQuery = findViewById(R.id.btn_query_card)
        btnWrite = findViewById(R.id.btn_write_ease)
        btnStartReview = findViewById(R.id.btn_start_review)
        btnStartAudio = findViewById(R.id.btn_start_audio)

        ankiProvider = AnkiProvider(this)

        setStatus("Idle")

        btnCheck.setOnClickListener { checkAnkiDroid() }
        btnQuery.setOnClickListener { queryCard() }
        btnWrite.setOnClickListener { writeEase() }
        btnStartReview.setOnClickListener {
            startActivity(Intent(this@MainActivity, ReviewActivity::class.java))
        }
        btnStartAudio.setOnClickListener { startAudioReview() }

        btnQuery.isEnabled = false
        btnWrite.isEnabled = false
        btnStartReview.isEnabled = false
        btnStartAudio.isEnabled = false
    }

    private fun startAudioReview() {
        // Build the list of runtime permissions still needed for the
        // audio-first flow: notifications (33+) + mic for STT (M4).
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(android.Manifest.permission.RECORD_AUDIO)
        }

        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), PERMISSION_REQUEST_CODE + 1)
            return
        }

        appendOutput("Starting audio review service...")
        val intent = Intent(this, ReviewService::class.java).setAction(ReviewService.ACTION_START)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun checkAnkiDroid() {
        setStatus("Checking AnkiDroid...")
        appendOutput("Checking if AnkiDroid is installed...")

        Thread {
            val installed = ankiProvider.isAnkiDroidInstalled()
            mainHandler.post {
                if (installed) {
                    setStatus("AnkiDroid installed")
                    appendOutput("AnkiDroid is installed on this device.")
                    requestPermissionIfNeeded()
                } else {
                    setStatus("AnkiDroid NOT installed")
                    appendOutput("AnkiDroid is not installed. Install it first.")
                    Toast.makeText(this@MainActivity, R.string.msg_no_ankidroid, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun requestPermissionIfNeeded() {
        if (ContextCompat.checkSelfPermission(this, PERMISSION_READ_WRITE_DATABASE) == PackageManager.PERMISSION_GRANTED) {
            setStatus("Permission granted")
            appendOutput("AnkiDroid permission already granted.")
            btnQuery.isEnabled = true
            btnStartReview.isEnabled = true
            btnStartAudio.isEnabled = true
            return
        }

        setStatus("Requesting permission...")
        appendOutput("Requesting AnkiDroid read/write permission (AnkiDroid will show its own dialog)...")
        ActivityCompat.requestPermissions(this, arrayOf(PERMISSION_READ_WRITE_DATABASE), PERMISSION_REQUEST_CODE)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            PERMISSION_REQUEST_CODE -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    setStatus("Permission granted")
                    appendOutput("AnkiDroid permission granted.")
                    btnQuery.isEnabled = true
                    btnStartReview.isEnabled = true
                    btnStartAudio.isEnabled = true
                } else {
                    setStatus("Permission denied")
                    appendOutput("AnkiDroid permission denied. Grant it in Settings.")
                    Toast.makeText(this@MainActivity, R.string.msg_permission_denied, Toast.LENGTH_LONG).show()
                }
            }
            PERMISSION_REQUEST_CODE + 1 -> {
                // Mic / notification permission flow for audio review.
                appendOutput("Audio permissions result: ${grantResults.joinToString { if (it == PackageManager.PERMISSION_GRANTED) "granted" else "denied" }}")
                startAudioReview()
            }
        }
    }

    private fun queryCard() {
        setStatus("Querying due card...")
        appendOutput("Querying ReviewInfo for next due card...")

        Thread {
            try {
                val card = ankiProvider.queryNextDueCard()
                if (card == null) {
                    mainHandler.post {
                        setStatus("No due cards")
                        appendOutput("No due cards found.")
                        Toast.makeText(this@MainActivity, R.string.msg_no_due_cards, Toast.LENGTH_SHORT).show()
                    }
                    return@Thread
                }

                lastDueCard = card
                mainHandler.post {
                    setStatus("Due card found")
                    appendOutput("=== Due Card ===")
                    appendOutput("noteId=${card.noteId}")
                    appendOutput("cardOrd=${card.cardOrd}")
                    appendOutput("buttonCount=${card.buttonCount}")
                    appendOutput("nextReviewTimes=${card.nextReviewTimes}")
                    appendOutput("mediaFiles=${card.mediaFiles}")
                    appendOutput("=================")
                    btnWrite.isEnabled = true
                }

                val text = ankiProvider.queryCardText(card.noteId, card.cardOrd)
                if (text != null) {
                    mainHandler.post {
                        appendOutput("=== Card Text ===")
                        appendOutput("question=${text.question}")
                        appendOutput("answer=${text.answer}")
                        appendOutput("answerPure=${text.answerPure}")
                        appendOutput("================")
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    setStatus("Query failed")
                    appendOutput("ERROR: ${e.javaClass.simpleName}: ${e.message}")
                    Toast.makeText(this@MainActivity, "Query failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun writeEase() {
        val card = lastDueCard ?: return

        setStatus("Writing EASE_2 (Good)...")
        appendOutput("Writing EASE_2 for noteId=${card.noteId} ord=${card.cardOrd}")

        Thread {
            try {
                val ok = ankiProvider.writeEase(card.noteId, card.cardOrd, AnkiContract.EASE_2)
                mainHandler.post {
                    if (ok) {
                        setStatus("Round-trip OK")
                        appendOutput("EASE write succeeded.")
                        Toast.makeText(this@MainActivity, R.string.msg_roundtrip_ok, Toast.LENGTH_LONG).show()
                    } else {
                        setStatus("Round-trip failed")
                        appendOutput("EASE write returned 0 rows. Check logcat.")
                        Toast.makeText(this@MainActivity, R.string.msg_roundtrip_fail, Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    setStatus("Write failed")
                    appendOutput("ERROR: ${e.javaClass.simpleName}: ${e.message}")
                    Toast.makeText(this@MainActivity, "Write failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun setStatus(status: String) {
        statusView.text = status
    }

    private fun appendOutput(line: String) {
        outputView.append("$line\n")
    }
}
