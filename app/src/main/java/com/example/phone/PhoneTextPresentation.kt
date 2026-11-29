package com.example.phone

/** Removes model-written preambles that describe the texting UI, not the contact's words. */
internal object PhoneTextPresentation {
    private val wrappedHead = Regex("""^\s*(?:\*\*([^*\n]{1,260})\*\*|\*([^*\n]{1,260})\*|_([^_\n]{1,260})_|\[([^\]\n]{1,260})\]|\(([^)\n]{1,260})\))\s*""")
    private val typing = Regex(
        """(?i)^(?:(?:[^.!?]{1,35}\s+)?(?:is\s+)?typing(?:\s+(?:a\s+)?(?:message|reply|response))?|typing indicator(?:\s+appears|\s+disappears)?|message (?:sent|delivered|read))\s*[.!…]*$"""
    )
    private val waiting = Regex(
        """(?i)^(?:a\s+(?:brief\s+|long\s+)?(?:moment|beat|pause|few seconds)\s+(?:passes?|goes by)|(?:after\s+)?a\s+(?:brief\s+|long\s+)?(?:delay|pause))\b"""
    )
    private val stage = Regex(
        """(?i)^(?:he|she|they|the contact)\s+(?:types|starts typing|pauses|looks at|checks|sets? down|picks? up|glances? at|puts? down|sends|replies|stares at|leans|chuckles|sighs|smiles|laughs|takes a breath)\b"""
    )
    private val decoratedStatus = Regex("""(?i)^[ \t]*(?:typing|is typing)[.!… \t]*\r?\n""")

    fun outgoingFromModel(raw: String, contactName: String? = null): String {
        val name = contactName?.trim()?.takeIf { it.isNotEmpty() }?.let(Regex::escape)
        val authorLine = name?.let {
            Regex("""(?i)^(?:#{1,6}[ \t]+)?(?:[*_]{1,2})?(?:message|text|reply) from $it(?:[*_]{1,2})?(?::(?:[*_]{1,2})?\s*|[ \t]*\r?\n+|$)""")
        }
        var text = raw.trim()
        repeat(8) {
            val cue = wrappedHead.find(text)
            val words = cue?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.trim().orEmpty()
            val label = authorLine?.find(text)
            text = when {
                label != null -> text.substring(label.range.last + 1).trimStart()
                cue != null && (typing.matches(words) || waiting.containsMatchIn(words) || stage.containsMatchIn(words)) ->
                    text.substring(cue.range.last + 1).trimStart()
                decoratedStatus.containsMatchIn(text) -> text.replaceFirst(decoratedStatus, "").trimStart()
                else -> return text
            }
        }
        return text
    }
}
