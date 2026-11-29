package com.example.phone

/** Model-facing choices are short request-local indexes, not paths, links, or stable asset IDs. */
internal object PhonePhotoContract {
    const val PHOTO_ONLY = "Photo"
    const val MAX_OFFERED = 20
    const val SECTION = "Optional photos this contact can send"
    private val terminal = Regex("""(?m)^\[\[PHOTO:([1-9][0-9]?)\]\][ \t]*\s*$""")
    private val reserved = Regex("""(?i)\[\[PHOTO:[^\]\n]*\]\]""")

    data class Reply(val text: String, val selection: Int?)

    fun parse(output: String, offered: Set<Int>, contactName: String? = null): Reply {
        val marker = terminal.find(output)
        val unique = reserved.findAll(output).count() == 1
        val number = marker?.groupValues?.get(1)?.toIntOrNull()?.takeIf { unique && it in offered }
        val prose = reserved.replace(output, "").trim()
        return Reply(PhoneTextPresentation.outgoingFromModel(prose, contactName), number)
    }

    fun describe(index: Int, label: String): String {
        val singleLine = label.replace(Regex("""[\p{C}\s]+"""), " ").trim().take(100)
        val quoted = singleLine.replace("\\", "\\\\").replace("\"", "\\\"")
        return "$index. \"$quoted\""
    }
}
