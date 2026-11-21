package com.example.ankiaudiofirst.anki

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.util.Log

/**
 * Thin wrapper around AnkiDroid's FlashCardsContract ContentProvider.
 *
 * URIs and column names confirmed against the live AnkiDroid source
 * (FlashCardsContract.kt) and against your installed AnkiDroid via logcat.
 *
 * Responsibilities (M0):
 *   - check if AnkiDroid is installed
 *   - query ReviewInfo (/schedule) for the next due card
 *   - query Card table (/cards) for question/answer text
 *   - write EASE back to reschedule the card
 *
 * All provider access happens on a background thread; callers must ensure
 * they are not on the main thread.
 */
class AnkiProvider(private val context: Context) {

    private val appContext = context.applicationContext

    /** Whether the com.ichi2.anki package is installed on the device. */
    fun isAnkiDroidInstalled(): Boolean {
        return try {
            appContext.packageManager.getPackageInfo("com.ichi2.anki", 0)
            true
        } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
            false
        }
    }

    /**
     * Query ReviewInfo (/schedule) for the next due card.
     *
     * Uses selection "limit=?, deckID=?" with selection args, per the
     * FlashCardsContract documentation.
     *
     * @return a DueCard record, or null if none due.
     */
    fun queryNextDueCard(): DueCard? {
        val uri = AnkiContract.REVIEW_INFO_URI
        val projection = arrayOf(
            AnkiContract.COLUMN_NOTE_ID,
            AnkiContract.COLUMN_CARD_ORD,
            AnkiContract.COLUMN_BUTTON_COUNT,
            AnkiContract.COLUMN_NEXT_REVIEW_TIMES,
            AnkiContract.COLUMN_MEDIA_FILES,
        )

        // Per AnkiDroid docs: selection "limit=?, deckID=?" with args.
        // Passing null uses provider defaults (limit=1, last-selected deck).
        var c: Cursor? = null
        return try {
            c = appContext.contentResolver.query(
                uri,
                projection,
                null, // selection — provider uses defaults when null
                null, // selectionArgs
                null  // sortOrder
            )

            if (c != null && c.moveToFirst()) {
                DueCard(
                    noteId = c.getLong(c.getColumnIndexOrThrow(AnkiContract.COLUMN_NOTE_ID)),
                    cardOrd = c.getInt(c.getColumnIndexOrThrow(AnkiContract.COLUMN_CARD_ORD)),
                    buttonCount = c.getInt(c.getColumnIndexOrThrow(AnkiContract.COLUMN_BUTTON_COUNT)),
                    nextReviewTimes = c.getString(c.getColumnIndexOrThrow(AnkiContract.COLUMN_NEXT_REVIEW_TIMES)),
                    mediaFiles = c.getString(c.getColumnIndexOrThrow(AnkiContract.COLUMN_MEDIA_FILES)),
                ).also { Log.d(TAG, "queryNextDueCard -> noteId=${it.noteId} ord=${it.cardOrd}") }
            } else {
                Log.d(TAG, "queryNextDueCard -> null (no rows)")
                null
            }
        } finally {
            c?.close()
        }
    }

    /**
     * Pull question/answer text for a specific note/card.
     *
     * URI pattern: notes/<note_id>/cards/<ord>
     */
    fun queryCardText(noteId: Long, cardOrd: Int): CardText? {
        // Build the correct URI: notes/<note_id>/cards/<ord>
        val notesUri = AnkiContract.AUTHORITY_URI.buildUpon()
            .appendPath("notes")
            .appendPath(noteId.toString())
            .appendPath("cards")
            .appendPath(cardOrd.toString())
            .build()

        val projection = arrayOf(
            AnkiContract.COLUMN_QUESTION,
            AnkiContract.COLUMN_ANSWER,
            AnkiContract.COLUMN_QUESTION_SIMPLE,
            AnkiContract.COLUMN_ANSWER_SIMPLE,
            AnkiContract.COLUMN_ANSWER_PURE,
        )

        var c: Cursor? = null
        return try {
            c = appContext.contentResolver.query(
                notesUri,
                projection,
                null,
                null,
                null
            )

            if (c != null && c.moveToFirst()) {
                CardText(
                    question = safeString(c, AnkiContract.COLUMN_QUESTION),
                    answer = safeString(c, AnkiContract.COLUMN_ANSWER),
                    questionSimple = safeString(c, AnkiContract.COLUMN_QUESTION_SIMPLE),
                    answerSimple = safeString(c, AnkiContract.COLUMN_ANSWER_SIMPLE),
                    answerPure = safeString(c, AnkiContract.COLUMN_ANSWER_PURE),
                )
            } else {
                null
            }
        } finally {
            c?.close()
        }
    }

    /**
     * Write an EASE value back to AnkiDroid to reschedule the card.
     *
     * Per FlashCardsContract docs, the update uses ReviewInfo.CONTENT_URI
     * with NOTE_ID, CARD_ORD, EASE, and TIME_TAKEN.
     *
     * @return true if the ContentResolver.update reported a non-zero row count.
     */
    fun writeEase(noteId: Long, cardOrd: Int, ease: Int): Boolean {
        val values = ContentValues().apply {
            put(AnkiContract.COLUMN_NOTE_ID, noteId)
            put(AnkiContract.COLUMN_CARD_ORD, cardOrd)
            put(AnkiContract.COLUMN_EASE, ease)
        }

        val uri = AnkiContract.REVIEW_WRITE_URI

        val rows = appContext.contentResolver.update(uri, values, null, null)
        Log.d(TAG, "writeEase noteId=$noteId ord=$cardOrd ease=$ease rows=$rows")
        return rows > 0
    }

    /**
     * Bury a card so the next query returns a different card.
     *
     * Per FlashCardsContract docs, BURY is a write-only column, mutually
     * exclusive with EASE/TIME_TAKEN/SUSPEND. Burying hides the card until
     * the next day (same semantic as AnkiDroid's own "bury card" action).
     *
     * This is what "Skip card" should do — re-querying without burying just
     * returns the same still-due card.
     */
    fun buryCard(noteId: Long, cardOrd: Int): Boolean {
        val values = ContentValues().apply {
            put(AnkiContract.COLUMN_NOTE_ID, noteId)
            put(AnkiContract.COLUMN_CARD_ORD, cardOrd)
            put(AnkiContract.COLUMN_BURY, 1)
        }

        val rows = appContext.contentResolver.update(AnkiContract.REVIEW_WRITE_URI, values, null, null)
        Log.d(TAG, "buryCard noteId=$noteId ord=$cardOrd rows=$rows")
        return rows > 0
    }

    private fun safeString(c: Cursor, column: String): String? {
        val idx = c.getColumnIndexOrThrow(column)
        return if (c.isNull(idx)) null else c.getString(idx)
    }

    companion object {
        private const val TAG = "AnkiProvider"
    }

    /** Result of querying ReviewInfo for the next due card. */
    data class DueCard(
        val noteId: Long,
        val cardOrd: Int,
        val buttonCount: Int,
        val nextReviewTimes: String?,
        val mediaFiles: String?,
    )

    /** Result of querying the Card table for question/answer text. */
    data class CardText(
        val question: String?,
        val answer: String?,
        val questionSimple: String?,
        val answerSimple: String?,
        val answerPure: String?,
    )
}
