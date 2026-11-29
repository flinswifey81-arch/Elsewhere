package com.example.phone

import org.junit.Assert.*
import org.junit.Test

class PhonePhotoContractTest {
    @Test fun aSingleTerminalIndexMustBeOfferedAndNeverLeaksIntoText() {
        val reply = PhonePhotoContract.parse("# Message from Ari\n\nlook at this\n[[PHOTO:2]]", setOf(2), "Ari")
        assertEquals("look at this", reply.text)
        assertEquals(2, reply.selection)
        assertNull(PhonePhotoContract.parse("look\n[[PHOTO:1]]", setOf(2)).selection)
        assertNull(PhonePhotoContract.parse("look\n[[PHOTO:2]]\n[[PHOTO:2]]", setOf(2)).selection)
        assertNull(PhonePhotoContract.parse("embedded [[PHOTO:2]] in the reply", setOf(2)).selection)
        assertFalse(PhonePhotoContract.parse("look\n[[PHOTO:9999]]", emptySet()).text.contains("PHOTO"))
    }

    @Test fun bankLabelsAreQuotedOneLineAndDoNotProduceSelectionMarkers() {
        val line = PhonePhotoContract.describe(1, "car\n\"caption\"")
        assertEquals("1. \"car \\\"caption\\\"\"", line)
    }
}
