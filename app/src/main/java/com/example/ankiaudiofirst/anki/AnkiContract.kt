package com.example.ankiaudiofirst.anki

/**
 * Constants for AnkiDroid's FlashCardsContract ContentProvider.
 *
 * These values are taken from the live AnkiDroid source
 * (api/src/main/java/com/ichi2/anki/FlashCardsContract.kt) and confirmed
 * against your installed AnkiDroid via logcat (the old `/review_info` path
 * returns "uri ... is not supported"; the real path is `/schedule`).
 */
object AnkiContract {

    /** Content provider authority. Matches com.ichi2.anki.flashcards for the default build. */
    const val AUTHORITY = "com.ichi2.anki.flashcards"

    val AUTHORITY_URI = android.net.Uri.parse("content://$AUTHORITY")

    /** ReviewInfo table URI — query for next due card. Path: /schedule */
    val REVIEW_INFO_URI = AUTHORITY_URI.buildUpon().appendPath("schedule").build()

    /** Card table URI — pull question/answer text. Path: /cards */
    val CARDS_URI = AUTHORITY_URI.buildUpon().appendPath("cards").build()

    /** ReviewInfo / schedule write URI for writing EASE back. Same as REVIEW_INFO_URI. */
    val REVIEW_WRITE_URI = REVIEW_INFO_URI

    // --- ReviewInfo query columns (exact names from FlashCardsContract.ReviewInfo) ---
    // Query uses selection "limit=?, deckID=?" with selection args.

    const val COLUMN_NOTE_ID = "note_id"
    const val COLUMN_CARD_ORD = "ord"
    const val COLUMN_BUTTON_COUNT = "button_count"
    const val COLUMN_NEXT_REVIEW_TIMES = "next_review_times"
    const val COLUMN_MEDIA_FILES = "media_files"
    const val COLUMN_EASE = "answer_ease" // write-only
    const val COLUMN_TIME_TAKEN = "time_taken" // write-only
    const val COLUMN_BURY = "buried" // write-only
    const val COLUMN_SUSPEND = "suspended" // write-only

    // --- Card table columns (exact names from FlashCardsContract.Card) ---
    const val COLUMN_CARD_ID = "_id"
    const val COLUMN_QUESTION = "question"
    const val COLUMN_ANSWER = "answer"
    const val COLUMN_QUESTION_SIMPLE = "question_simple"
    const val COLUMN_ANSWER_SIMPLE = "answer_simple"
    const val COLUMN_ANSWER_PURE = "answer_pure"

    // --- Ease values (com.ichi2.anki.api.Ease.value) ---
    const val EASE_1 = 1 // Again
    const val EASE_2 = 2 // Hard / Good (depends on card state)
    const val EASE_3 = 3 // Good / Easy
    const val EASE_4 = 4 // Easy

    // --- Query selection for ReviewInfo ---
    const val SELECTION_LIMIT_DECK = "limit=?, deckID=?"
}
