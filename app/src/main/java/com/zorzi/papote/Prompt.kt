package com.zorzi.papote

/** The transcription prompt: the instruction, the vocabulary and the text already typed. */
object Prompt {
    // Neutral about the language: a prompt that names one makes the model translate into it.
    private const val INSTRUCTION =
        "Transcribe verbatim, in the language actually spoken: French, English, or both mixed in one sentence. Never translate."

    /** Of the text before the cursor, sent so the wording carries on. */
    private const val PRECEDING_CHARS = 200

    fun build(vocabulary: String, precedingText: String): String {
        var prompt = INSTRUCTION
        val terms = terms(vocabulary)
        if (terms.isNotEmpty()) prompt += " Vocabulary: ${terms.joinToString(", ")}"
        val preceding = precedingText.takeLast(PRECEDING_CHARS).trim()
        if (preceding.isNotEmpty()) prompt += " Preceding text: \"$preceding\""
        return prompt
    }

    /** `#` at the start of a line or after a space starts a comment, so `C#` stays a term. */
    fun terms(vocabulary: String): List<String> =
        vocabulary.lines()
            .map { it.replace(Regex("""(^|\s)#.*$"""), "").trim() }
            .filter { it.isNotEmpty() }
            .distinct()
}
