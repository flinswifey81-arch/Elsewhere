package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneTextPresentationTest {
    @Test fun stripsTypingAndWaitingPreamblesWithoutRewritingTheActualText() {
        val reply = "yeah, we're good. you coming? 🏁"
        for (cue in listOf("*A moment passes before the reply arrives*", "*typing...*",
            "[is typing…]", "(He pauses before replying.)", "typing…\n", "*They put down the phone.*")) {
            assertEquals(cue, reply, PhoneTextPresentation.outgoingFromModel("$cue\n\n$reply"))
        }
        assertEquals(reply, PhoneTextPresentation.outgoingFromModel("*typing...* $reply"))
        assertEquals("", PhoneTextPresentation.outgoingFromModel("*typing...*"))
    }

    @Test fun stripsExactMarkdownSenderHeadingAndKeepsOrdinaryHashtags() {
        val text = "yeah. you're good. #garage"
        for (prefix in listOf("# Message from Alex\n\n", "Message from Alex: ", "## **Message from Alex**\r\n",
            "*typing…*\n# Message from Alex\n")) {
            assertEquals(text, PhoneTextPresentation.outgoingFromModel(prefix + text, "Alex"))
        }
        assertEquals("# Garage notes", PhoneTextPresentation.outgoingFromModel("# Garage notes", "Alex"))
        assertEquals("# Message from Morgan\nhello", PhoneTextPresentation.outgoingFromModel("# Message from Morgan\nhello", "Alex"))
    }
    @Test fun doesNotStripTextsAboutActionsOrOrdinaryEmphasis() {
        for (text in listOf("*Fine.* I'll be there.", "I'm typing this on the bus.", "Wait a moment. I'm outside.",
            "After a moment I went around back.", "My phone says [typing…] but I haven't heard back.")) {
            assertEquals(text, PhoneTextPresentation.outgoingFromModel(text))
        }
    }
}
