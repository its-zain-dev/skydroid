package com.itszain.skydroid.agent

/** Builds the prompt for the typing module (Scribe). Pure Kotlin so it is unit-testable. */
object ScribePrompt {
    fun build(
        goal: String,
        guidance: String?,
        appLabel: String,
        focusedFieldText: String?,
        visibleTexts: List<String>,
        historyLines: List<String>
    ): String = buildString {
        appendLine("You are the typing module (Scribe) of SkyDroid, an Android control agent. The reflex controller chose the action type_text on the current screen.")
        appendLine("Your only job: produce the exact text that should be placed into the chosen input field to advance the user's goal.")
        appendLine()
        appendLine("USER GOAL:")
        appendLine(goal.trim())
        if (!guidance.isNullOrBlank()) {
            appendLine()
            appendLine("LATEST USER GUIDANCE:")
            appendLine(guidance.trim())
        }
        appendLine()
        appendLine("CURRENT APP: $appLabel")
        appendLine("CURRENT TEXT IN THE TARGET FIELD: ${focusedFieldText?.take(300)?.ifBlank { "(empty)" } ?: "(unknown)"}")
        appendLine("VISIBLE TEXTS ON SCREEN (for context, truncated):")
        if (visibleTexts.isEmpty()) appendLine("- (none)")
        else visibleTexts.take(30).forEach { appendLine("- ${it.replace('\n', ' ').take(120)}") }
        appendLine()
        appendLine("RECENT ACTION HISTORY:")
        if (historyLines.isEmpty()) appendLine("- (none)")
        else historyLines.takeLast(8).forEach { appendLine("- $it") }
        appendLine()
        appendLine("RULES:")
        appendLine("1. Output text that directly fulfills the goal for this field: a search query, a message body, a URL, a name, a number, etc. Do not add quotes, labels, prefixes like 'Text:', or explanations inside the text.")
        appendLine("2. Write in the language the user used in the goal unless the goal explicitly asks for another language or the existing field text shows a needed language/format.")
        appendLine("3. If the user's goal already quotes the exact text, use it verbatim (without the quotes unless they are part of the content).")
        appendLine("4. If the goal is to reply to someone or compose a message, write a natural, concise message in the user's language matching their intent. Do not invent personal facts, phone numbers, addresses, prices, or commitments the user did not state.")
        appendLine("5. Never output passwords, PINs, OTPs, card numbers, bank details, or secrets. If the goal requires one of these, return an empty text and say the user must enter it personally.")
        appendLine("6. Do not submit or press Enter; another action handles that. If the current field text already equals the desired text and no change is needed, return the desired text anyway.")
        appendLine("7. explanation: a very short Arabic phrase (3-7 words) describing what is being written, shown to the user in the floating HUD before typing.")
        appendLine()
        appendLine("Respond with ONLY a JSON object of this shape: {\"text\": \"...\", \"explanation\": \"...\"}")
    }

    /** Extracts a literal quoted string from the user's goal, useful as a safe fallback if the text model is unavailable. */
    fun literalFallback(goal: String): String? {
        val patterns = listOf('"', '“', '”', '«', '»', '\'')
        for (open in patterns) {
            val close = when (open) {
                '“' -> '”'
                '«' -> '»'
                else -> open
            }
            val start = goal.indexOf(open)
            if (start >= 0) {
                val end = goal.indexOf(close, start + 1)
                if (end > start + 1) return goal.substring(start + 1, end).trim()
            }
        }
        return null
    }
}
