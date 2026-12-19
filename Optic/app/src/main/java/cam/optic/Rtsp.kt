package cam.optic

import java.io.*
import java.net.*
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.*
import java.util.concurrent.*
import kotlin.random.Random

fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).hex()

class Auth(val user: String, val ha1: String) {
    val nonce = UUID.randomUUID().toString()
    val challenge = "Digest realm=\"Optic\", nonce=\"$nonce\", algorithm=MD5, qop=\"auth\""
    private val counts = ConcurrentHashMap<String, Long>()

    @Synchronized
    fun accept(method: String, url: String, header: String): Boolean {
        val p =
            Regex("(\\w+)=(?:\"([^\"]*)\"|([^, ]+))").findAll(header).associate {
                it.groupValues[1] to it.groupValues[2].ifEmpty { it.groupValues[3] }
            }
        if (p["username"] != user || p["nonce"] != nonce || p["uri"] != url || p["qop"] != "auth")
            return false
        val key = p["cnonce"] ?: return false
        val n = p["nc"]?.toLongOrNull(16) ?: return false
        val expected = md5("$ha1:$nonce:${p["nc"]}:$key:auth:${md5("$method:$url")}")
        if (expected != p["response"] || n <= (counts[key] ?: 0)) return false
        counts[key] = n
        return true
    }
}

fun splitNal(data: ByteArray): List<ByteArray> {
    val units = mutableListOf<ByteArray>()
    var start = 0
    var i = 0
    while (i + 2 < data.size) {
        if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
            val end = if (i > 0 && data[i - 1].toInt() == 0) i - 1 else i
            if (end > start) units += data.copyOfRange(start, end)
            i += 3
            start = i
        } else i++
    }
    if (start < data.size) units += data.copyOfRange(start, data.size)
    return units
}

class Rtp(val id: Int = Random.nextInt()) {
    var seq = Random.nextInt(65536)
    var packets = 0
    var bytes = 0

    fun send(nals: List<ByteArray>, stamp: Int, write: (ByteArray) -> Unit) {
        nals.forEachIndexed { index, nal ->
            val fragment = nal.size > 1200
            var pos = if (fragment) 1 else 0
            while (pos < nal.size) {
                val len = minOf(1198, nal.size - pos).let { if (fragment) it else nal.size }
                val last = pos + len == nal.size
                val buf = ByteBuffer.allocate(12 + len + if (fragment) 2 else 0)
                buf.put(128.toByte())
                    .put((if (last && index == nals.lastIndex) 224 else 96).toByte())
                    .putShort(seq++.toShort())
                    .putInt(stamp)
                    .putInt(id)
                if (fragment) {
                    buf.put(((nal[0].toInt() and 224) or 28).toByte())
                    buf.put(
                        ((nal[0].toInt() and 31) +
                                (if (pos == 1) 128 else 0) +
                                (if (last) 64 else 0))
                            .toByte()
                    )
                }
                buf.put(nal, pos, len)
                write(buf.array())
                packets++
                bytes += buf.capacity() - 12
                pos += len
            }
        }
    }

    fun report(stamp: Int): ByteArray {
        val now = System.currentTimeMillis()
        return ByteBuffer.allocate(28)
            .putInt(0x80c80006.toInt())
            .putInt(id)
            .putInt((now / 1000 + 2208988800).toInt())
            .putInt(((now % 1000 shl 32) / 1000).toInt())
            .putInt(stamp)
            .putInt(packets)
            .putInt(bytes)
            .array()
    }
}

fun InputStream.line(): String {
    val s = StringBuilder()
    while (s.length < 8192) {
        val c = read()
        if (c < 0) throw EOFException()
        if (c == 10) return s.toString().trim()
        if (c != 13) s.append(c.toChar())
    }
    throw IOException()
}

class Listener(ip: String, port: Int, allowed: String, handler: (Socket) -> Unit) : Closeable {
    val server = ServerSocket(port, 8, InetAddress.getByName(ip))
    val pool = Executors.newFixedThreadPool(8)
    val clients = ConcurrentHashMap.newKeySet<Socket>()

    init {
        kotlin.concurrent.thread {
            while (!server.isClosed) runCatching {
                val s = server.accept()
                if (
                    clients.size >= 8 ||
                        allowed.isNotEmpty() && allowed != s.inetAddress.hostAddress
                )
                    s.close()
                else {
                    clients.add(s)
                    pool.execute {
                        try {
                            s.use {
                                it.soTimeout = 60000
                                it.tcpNoDelay = true
                                handler(it)
                            }
                        } catch (_: Exception) {} finally {
                            clients.remove(s)
                        }
                    }
                }
            }
        }
    }

    override fun close() {
        server.close()
        clients.forEach { it.close() }
        pool.shutdownNow()
    }
}

data class Frame(val nals: List<ByteArray>, val time: Int)

class Rtsp(val ip: String, val port: Int, val auth: Auth, allowed: String) : Closeable {
    val url = "rtsp://$ip:$port/live"
    @Volatile var config = listOf<ByteArray>()
    val subs = CopyOnWriteArrayList<ArrayBlockingQueue<Frame>>()
    val listener = Listener(ip, port, allowed, ::handle)

    fun handle(socket: Socket) {
        val input = DataInputStream(socket.getInputStream().buffered())
        val out = DataOutputStream(socket.getOutputStream())
        val queue = ArrayBlockingQueue<Frame>(4)
        val session = UUID.randomUUID().toString().take(12)
        val rtp = Rtp()
        var tcp = false
        var channel = 0
        var dest = 0
        var udp: DatagramSocket? = null
        var control: DatagramSocket? = null
        var sender: Thread? = null
        try {
            while (!socket.isClosed) {
                input.mark(1)
                if (input.read() == 36) {
                    input.read()
                    input.readFully(ByteArray(input.readUnsignedShort()))
                    continue
                }
                input.reset()
                val line = input.line()
                if (line.isEmpty()) continue
                val (method, path) = line.split(' ')
                val h = mutableMapOf<String, String>()
                while (true) {
                    val v = input.line()
                    if (v.isEmpty()) break
                    require(h.size < 80)
                    h[v.substringBefore(':').lowercase()] = v.substringAfter(':').trim()
                }
                val size = h["content-length"]?.toInt() ?: 0
                require(size in 0..65536)
                input.readFully(ByteArray(size))
                fun reply(headers: String = "", body: String = "", status: String = "200 OK") {
                    synchronized(out) {
                        out.writeBytes(
                            "RTSP/1.0 $status\r\nCSeq: ${h["cseq"]}\r\n$headers" +
                                "Content-Length: ${body.length}\r\n\r\n$body"
                        )
                    }
                }
                if (
                    method != "OPTIONS" && !auth.accept(method, path, h["authorization"].orEmpty())
                ) {
                    reply("WWW-Authenticate: ${auth.challenge}\r\n", status = "401 Unauthorized")
                    continue
                }
                when (method) {
                    "OPTIONS" ->
                        reply("Public: OPTIONS, DESCRIBE, SETUP, PLAY, GET_PARAMETER, TEARDOWN\r\n")
                    "DESCRIBE" -> {
                        val c = config
                        if (c.size < 2) {
                            reply(status = "503 Service Unavailable")
                            continue
                        }
                        val params = c.joinToString(",") { Base64.getEncoder().encodeToString(it) }
                        reply(
                            "Content-Type: application/sdp\r\nContent-Base: $url/\r\n",
                            "v=0\r\no=- 1 1 IN IP4 $ip\r\ns=Optic\r\nc=IN IP4 0.0.0.0\r\nt=0 0\r\na=control:*\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\na=fmtp:96 packetization-mode=1;profile-level-id=${c.first().copyOfRange(1,4).hex()};sprop-parameter-sets=$params\r\na=control:trackID=0\r\n",
                        )
                    }
                    "SETUP" -> {
                        require(sender == null)
                        val tr = h.getValue("transport")
                        tcp = tr.contains("TCP", true)
                        val transport =
                            if (tcp) {
                                channel =
                                    tr.substringAfter("interleaved=", "0")
                                        .substringBefore('-')
                                        .toInt()
                                "RTP/AVP/TCP;unicast;interleaved=$channel-${channel+1}"
                            } else {
                                dest =
                                    tr.substringAfter("client_port=").substringBefore('-').toInt()
                                require(dest in 1024..65534)
                                for (p in 42000..42100 step 2) {
                                    try {
                                        udp = DatagramSocket(p)
                                        control = DatagramSocket(p + 1)
                                        break
                                    } catch (_: Exception) {
                                        udp?.close()
                                    }
                                }
                                "RTP/AVP;unicast;client_port=$dest-${dest+1};server_port=${udp!!.localPort}-${control!!.localPort}"
                            }
                        reply("Transport: $transport\r\nSession: $session;timeout=60\r\n")
                    }
                    "PLAY" -> {
                        require(sender == null && (tcp || udp != null))
                        reply("Session: $session\r\nRange: npt=0.000-\r\n")
                        subs += queue
                        sender =
                            kotlin.concurrent.thread {
                                try {
                                    var last = 0L
                                    var ready = false
                                    fun write(data: ByteArray, offset: Int) {
                                        if (tcp)
                                            synchronized(out) {
                                                out.writeByte(36)
                                                out.writeByte(channel + offset)
                                                out.writeShort(data.size)
                                                out.write(data)
                                            }
                                        else
                                            (if (offset == 0) udp else control)!!.send(
                                                DatagramPacket(
                                                    data,
                                                    data.size,
                                                    socket.inetAddress,
                                                    dest + offset,
                                                )
                                            )
                                    }
                                    while (!socket.isClosed) {
                                        val f = queue.take()
                                        if (!ready) {
                                            ready = f.nals.any { it[0].toInt() and 31 == 5 }
                                            if (!ready) continue
                                        }
                                        rtp.send(f.nals, f.time) { write(it, 0) }
                                        if (System.currentTimeMillis() - last > 2000) {
                                            write(rtp.report(f.time), 1)
                                            last = System.currentTimeMillis()
                                        }
                                    }
                                } catch (_: Exception) {
                                    socket.close()
                                }
                            }
                    }
                    "GET_PARAMETER" -> reply("Session: $session\r\n")
                    "TEARDOWN" -> {
                        reply("Session: $session\r\n")
                        return
                    }
                    else -> reply(status = "405 Method Not Allowed")
                }
            }
        } finally {
            subs.remove(queue)
            sender?.interrupt()
            udp?.close()
            control?.close()
        }
    }

    override fun close() = listener.close()
}
