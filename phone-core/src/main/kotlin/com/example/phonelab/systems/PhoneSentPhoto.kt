package com.example.phonelab.systems

/** Private normalized JPEG bytes. No arbitrary model paths, URIs, or decoder allocations. */
internal object PhoneSentPhoto {
    const val MAX_BYTES = 256 * 1024
    private const val MAX_EDGE = 2048
    private val frameMarkers = setOf(0xc0, 0xc1, 0xc2)

    fun copyValidated(input: ByteArray): ByteArray {
        require(input.size in 16..MAX_BYTES) { "Phone photos must be JPEGs no larger than 256 KiB." }
        val bytes = input.copyOf()
        fun octet(index: Int) = bytes[index].toInt() and 0xff
        fun u16(index: Int) = (octet(index) shl 8) or octet(index + 1)
        fun invalid(): Nothing = throw IllegalArgumentException("This is not a supported Phone JPEG.")
        if (u16(0) != 0xffd8 || u16(bytes.size - 2) != 0xffd9) invalid()
        var index = 2
        var frame = false
        while (index < bytes.size - 2) {
            if (octet(index++) != 0xff) invalid()
            while (index < bytes.size - 2 && octet(index) == 0xff) index++
            if (index >= bytes.size - 2) invalid()
            val marker = octet(index++)
            if (marker == 0 || marker in 0xd0..0xd9 || marker == 1 || index + 2 > bytes.size - 2) invalid()
            val len = u16(index)
            if (len < 2 || index + len > bytes.size - 2) invalid()
            if (marker in frameMarkers) {
                if (frame || len < 11) invalid()
                val height = u16(index + 3)
                val width = u16(index + 5)
                val components = octet(index + 7)
                if (octet(index + 2) != 8 || width !in 1..MAX_EDGE || height !in 1..MAX_EDGE ||
                    components !in 1..3 || len != 8 + components * 3) invalid()
                frame = true
            }
            if (marker == 0xda) {
                if (!frame || len < 8 || index + len >= bytes.size - 2) invalid()
                return bytes
            }
            index += len
        }
        invalid()
    }
}
