import cam.optic.*
import org.junit.Assert.*
import org.junit.Test

class TransportTest {
    @Test
    fun fragments() {
        val bytes = ByteArray(3000) { it.toByte() }
        bytes[0] = 101
        val parts = mutableListOf<ByteArray>()
        Rtp().send(listOf(bytes), 90000) { parts.add(it) }
        assertEquals(3, parts.size)
        assertEquals(133, parts.first()[13].toInt() and 255)
        assertEquals(69, parts.last()[13].toInt())
        assertTrue(parts.last()[1] < 0)
        assertArrayEquals(bytes.drop(1).toByteArray(), parts.flatMap { it.drop(14) }.toByteArray())
    }

    @Test
    fun units() {
        assertEquals(2, splitNal(byteArrayOf(0, 0, 0, 1, 103, 5, 0, 0, 1, 104, 7)).size)
    }

    @Test
    fun digest() {
        val a = Auth("u", md5("u:Optic:pass"))
        val r = md5("${a.ha1}:${a.nonce}:00000001:k:auth:${md5("PLAY:/live")}")
        val h =
            "Digest username=\"u\", nonce=\"${a.nonce}\", uri=\"/live\", response=\"$r\", nc=00000001, cnonce=\"k\", qop=auth"
        assertTrue(a.accept("PLAY", "/live", h))
        assertFalse(a.accept("PLAY", "/live", h))
    }
}
