package com.example.phone

/** Model-facing choices are short request-local indexes, not paths, links, or stable asset IDs. */
internal object PhonePhotoContract {
    const val PHOTO_ONLY = "Photo"
    const val MAX_OFFERED = 20
    const val SECTION = "Optional photos this contact can send"
    private val terminal = Regex("""(?m)^\[\[PHOTO:([1-9][0-9]?)\]\][ \t]*\s*$""")
    private val reserved = Regex("""(?i)\[\[PHOTO:[^\]\n]*\]\]""")

    private val breakLine = Regex("""(?m)^[ \t]*\[\[NEXT_TEXT\]\][ \t]*$""")
    private val anyBreak = Regex("""(?i)\[\[NEXT_TEXT\]\]""")
    data class Reply(val text: String, val selection: Int?, val secondText: String? = null)

    fun parse(output: String, offered: Set<Int>, contactName: String? = null, doubleText: Boolean = false): Reply {
        val marker = terminal.find(output)
        val unique = reserved.findAll(output).count() == 1
        val number = marker?.groupValues?.get(1)?.toIntOrNull()?.takeIf { unique && it in offered }
        val prose = reserved.replace(output, "").trim()
        if (doubleText && breakLine.findAll(prose).count() == 1 && anyBreak.findAll(prose).count() == 1) {
            val parts = breakLine.split(prose).map { PhoneTextPresentation.outgoingFromModel(it, contactName) }
            if (parts.size == 2 && parts.all { it.isNotBlank() }) return Reply(parts[0], number, parts[1])
        }
        return Reply(PhoneTextPresentation.outgoingFromModel(anyBreak.replace(prose, ""), contactName), number)
    }

    fun describe(index: Int, label: String): String {
        val singleLine = label.replace(Regex("""[\p{C}\s]+"""), " ").trim().take(100)
        val quoted = singleLine.replace("\\", "\\\\").replace("\"", "\\\"")
        return "$index. \"$quoted\""
    }
}
