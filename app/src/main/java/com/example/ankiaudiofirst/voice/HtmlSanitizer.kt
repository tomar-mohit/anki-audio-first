package com.example.ankiaudiofirst.voice

/**
 * Minimal HTML / cloze sanitizer for Anki card text.
 *
 * Strips tags and resolves cloze deletions sensibly so text is safe to
 * display and, later, safe to feed to TTS. This is intentionally small and
 * dependency-free (no Jsoup) — good enough for v1.
 */
object HtmlSanitizer {

    /** Strip HTML tags and unescape common entities. */
    fun stripHtml(text: String?): String? {
        if (text == null) return null
        var s = text

        // Remove HTML comments
        s = s.replace(Regex("<!--.*?-->"), "")

        // Remove <script> and <style> blocks first
        s = s.replace(Regex("(?i)<script.*?</script>"), "")
        s = s.replace(Regex("(?i)<style.*?</style>"), "")

        // Strip all remaining HTML tags
        s = s.replace(Regex("<[^>]*>"), "")

        // Unescape common HTML entities
        s = s.replace("&amp;", "&")
        s = s.replace("&lt;", "<")
        s = s.replace("&gt;", ">")
        s = s.replace("&quot;", "\"")
        s = s.replace("&#39;", "'")
        s = s.replace("&nbsp;", " ")
        s = s.replace("&copy;", "©")
        s = s.replace("&reg;", "®")
        s = s.replace("&trade;", "™")

        // Collapse whitespace but keep line breaks readable
        s = s.replace(Regex("[ \t]+"), " ")
        s = s.replace(Regex("\n{3,}"), "\n\n")

        return s.trim()
    }

    /**
     * Resolve cloze deletions for speaking.
     *
     * On the question side, cloze deletions are typically the answer — we
     * replace {{cN::text}} with just "text" so the question reads naturally.
     * On the answer side, we keep the full text.
     *
     * Also strips image/audio refs like [sound:...] and [img:...].
     */
    fun sanitizeForTts(text: String?): String? {
        if (text == null) return null
        var s = stripHtml(text) ?: ""

        // Remove Anki media refs
        s = s.replace(Regex("""\[sound:[^\]]*\]"""), "[audio]")
        s = s.replace(Regex("""\[img:[^\]]*\]"""), "[image]")

        // Resolve cloze: {{c1::answer}} -> answer ; {{c1::}} -> (blank)
        s = s.replace(Regex("\\{\\{c\\d+::([^}]*)\\}\\}")) { "$1" }

        // Remove any leftover unmatched braces
        s = s.replace(Regex("[{}]"), "")

        // Collapse whitespace
        s = s.replace(Regex("\\s+"), " ").trim()

        return if (s.isEmpty()) null else s
    }
}
