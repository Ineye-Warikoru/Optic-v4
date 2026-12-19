import cam.optic.*
import java.io.DataInputStream
import java.net.*
import org.junit.Assert.*
import org.junit.Test

class StreamTest {
    @Test fun authenticatedVideo() = playback(null, null)

    @Test
    fun udpPlayback() {
        DatagramSocket(41232).use { video ->
            DatagramSocket(41233).use { control -> playback(video, control) }
        }
    }

    private fun playback(video: DatagramSocket?, control: DatagramSocket?) {
        val auth = Auth("u", md5("u:Optic:pass"))
        Rtsp("127.0.0.1", 0, auth, "").use { server ->
            server.config = listOf(byteArrayOf(103, 66, 0, 31), byteArrayOf(104, 1, 2))
            Socket("127.0.0.1", server.listener.server.localPort).use { s ->
                s.soTimeout = 3000
                val input = DataInputStream(s.getInputStream())
                var n = 0
                fun request(method: String, headers: String = "", login: Boolean = true): String {
                    n++
                    val nc = "%08x".format(n)
                    val r = md5("${auth.ha1}:${auth.nonce}:$nc:k:auth:${md5("$method:/live")}")
                    val authorization =
                        if (login)
                            "Authorization: Digest username=\"u\", nonce=\"${auth.nonce}\", uri=\"/live\", response=\"$r\", nc=$nc, cnonce=\"k\", qop=auth\r\n"
                        else ""
                    s.getOutputStream()
                        .write(
                            "$method /live RTSP/1.0\r\nCSeq: $n\r\n$authorization$headers\r\n"
                                .toByteArray()
                        )
                    val status = input.line()
                    var length = 0
                    while (true) {
                        val h = input.line()
                        if (h.isEmpty()) break
                        if (h.startsWith("Content-Length:")) length = h.substringAfter(": ").toInt()
                    }
                    val data = ByteArray(length)
                    input.readFully(data)
                    return status + String(data)
                }
                assertTrue(request("DESCRIBE", login = false).contains("401"))
                assertTrue(request("DESCRIBE").contains("H264/90000"))
                assertTrue(
                    request(
                            "SETUP",
                            if (video != null)
                                "Transport: RTP/AVP;unicast;client_port=41232-41233\r\n"
                            else "Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n",
                        )
                        .contains("200")
                )
                assertTrue(request("PLAY").contains("200"))
                for (i in 1..100) {
                    if (server.subs.isNotEmpty()) break
                    Thread.sleep(5)
                }
                server.subs.first().put(Frame(listOf(byteArrayOf(101, 3, 4)), 9000))
                if (video != null && control != null) {
                    video.soTimeout = 3000
                    control.soTimeout = 3000
                    val data = DatagramPacket(ByteArray(1200), 1200)
                    video.receive(data)
                    assertEquals(15, data.length)
                    assertEquals(101, data.data[12].toInt())
                    val report = DatagramPacket(ByteArray(1200), 1200)
                    control.receive(report)
                    assertEquals(28, report.length)
                    assertEquals(200, report.data[1].toInt() and 255)
                    return
                }
                assertEquals(36, input.read())
                assertEquals(0, input.read())
                assertEquals(15, input.readUnsignedShort())
                val pkt = ByteArray(15)
                input.readFully(pkt)
                assertEquals(101, pkt[12].toInt())
            }
        }
    }
}
