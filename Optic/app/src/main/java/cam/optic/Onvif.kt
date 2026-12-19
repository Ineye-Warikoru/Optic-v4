package cam.optic

import android.util.Xml
import java.io.*
import java.net.*
import java.util.*
import org.xmlpull.v1.XmlPullParser

private const val dev = "http://www.onvif.org/ver10/device/wsdl"
private const val media = "http://www.onvif.org/ver10/media/wsdl"
private const val ws = "http://schemas.xmlsoap.org/ws/2005/04/discovery"
private const val address = "http://schemas.xmlsoap.org/ws/2004/08/addressing"
private const val scopes =
    "onvif://www.onvif.org/type/video_encoder onvif://www.onvif.org/name/Optic onvif://www.onvif.org/hardware/Android"

private fun envelope(body: String, header: String = "") =
    """<?xml version="1.0" encoding="UTF-8"?><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:tds="$dev" xmlns:trt="$media" xmlns:tt="http://www.onvif.org/ver10/schema" xmlns:dn="http://www.onvif.org/ver10/network/wsdl" xmlns:a="$address" xmlns:d="$ws">$header<s:Body>$body</s:Body></s:Envelope>"""

private fun parse(xml: String): Pair<String, String> {
    require(!xml.contains("<!DOCTYPE", true))
    val parser = Xml.newPullParser()
    parser.setInput(xml.reader())
    var id = ""
    var body = false
    while (parser.next() != XmlPullParser.END_DOCUMENT) if (
        parser.eventType == XmlPullParser.START_TAG
    ) {
        if (body) return parser.name to id
        when (parser.name) {
            "MessageID" -> id = parser.nextText().filter { it.isLetterOrDigit() || it in ":-./" }
            "Body" -> body = true
        }
    }
    throw IOException()
}

class Discovery(ip: String, val url: String, val uuid: String, val allowed: String) : Closeable {
    val socket = MulticastSocket(null)
    val group = InetSocketAddress("239.255.255.250", 3702)
    val nic = NetworkInterface.getByInetAddress(InetAddress.getByName(ip))
    val instance = System.currentTimeMillis() / 1000
    var count = 0

    init {
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(3702))
            socket.networkInterface = nic
            socket.joinGroup(group, nic)
            kotlin.concurrent.thread {
                runCatching { send("Hello", group) }
                while (!socket.isClosed) runCatching {
                    val p = DatagramPacket(ByteArray(16384), 16384)
                    socket.receive(p)
                    if (allowed.isNotEmpty() && allowed != p.address.hostAddress) return@runCatching
                    val xml = String(p.data, 0, p.length)
                    val (op, id) = parse(xml)
                    if (id.isNotBlank() && op == "Probe") send("ProbeMatches", p.socketAddress, id)
                    if (op == "Resolve" && xml.contains(uuid))
                        send("ResolveMatches", p.socketAddress, id)
                }
            }
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }

    @Synchronized
    fun send(action: String, to: SocketAddress, id: String = "") {
        val relation = if (id.isEmpty()) "" else "<a:RelatesTo>$id</a:RelatesTo>"
        val dest =
            if (id.isEmpty()) "urn:schemas-xmlsoap-org:ws:2005:04:discovery"
            else "$address/role/anonymous"
        val header =
            """<s:Header><a:Action>$ws/$action</a:Action><a:MessageID>urn:uuid:${UUID.randomUUID()}</a:MessageID>$relation<a:To>$dest</a:To><d:AppSequence InstanceId="$instance" MessageNumber="${++count}"/></s:Header>"""
        val item =
            "<a:EndpointReference><a:Address>urn:uuid:$uuid</a:Address></a:EndpointReference><d:Types>dn:NetworkVideoTransmitter tds:Device</d:Types><d:Scopes>$scopes</d:Scopes><d:XAddrs>$url</d:XAddrs><d:MetadataVersion>1</d:MetadataVersion>"
        val tag = action.removeSuffix("es")
        val content = if (tag == action) item else "<d:$tag>$item</d:$tag>"
        val data = envelope("<d:$action>$content</d:$action>", header).toByteArray()
        socket.send(DatagramPacket(data, data.size, to))
    }

    override fun close() = socket.close()
}

class Onvif(
    val rtsp: Rtsp,
    port: Int,
    val uuid: String,
    val w: Int,
    val h: Int,
    val fps: Int,
    val kbps: Int,
    val allowed: String,
) : Closeable {
    val base = "http://${rtsp.ip}:$port/onvif"
    val url = "$base/device_service"
    val m = "$base/media_service"
    val version = "<tt:Major>2</tt:Major><tt:Minor>40</tt:Minor>"
    val resolution = "<tt:Width>$w</tt:Width><tt:Height>$h</tt:Height>"
    val source =
        """<tt:Name>Camera</tt:Name><tt:UseCount>1</tt:UseCount><tt:SourceToken>sensor</tt:SourceToken><tt:Bounds x="0" y="0" width="$w" height="$h"/>"""
    val encoder =
        """<tt:Name>AVC</tt:Name><tt:UseCount>1</tt:UseCount><tt:Encoding>H264</tt:Encoding><tt:Resolution>$resolution</tt:Resolution><tt:Quality>5</tt:Quality><tt:RateControl><tt:FrameRateLimit>$fps</tt:FrameRateLimit><tt:EncodingInterval>1</tt:EncodingInterval><tt:BitrateLimit>$kbps</tt:BitrateLimit></tt:RateControl><tt:H264><tt:GovLength>$fps</tt:GovLength><tt:H264Profile>Baseline</tt:H264Profile></tt:H264><tt:Multicast><tt:Address><tt:Type>IPv4</tt:Type><tt:IPv4Address>0.0.0.0</tt:IPv4Address></tt:Address><tt:Port>0</tt:Port><tt:TTL>1</tt:TTL><tt:AutoStart>false</tt:AutoStart></tt:Multicast><tt:SessionTimeout>PT60S</tt:SessionTimeout>"""
    val streaming =
        "<tt:RTPMulticast>false</tt:RTPMulticast><tt:RTP_TCP>false</tt:RTP_TCP><tt:RTP_RTSP_TCP>true</tt:RTP_RTSP_TCP>"
    val listener = Listener(rtsp.ip, port, allowed, ::serve)
    val discovery = runCatching { Discovery(rtsp.ip, url, uuid, allowed) }.getOrNull()

    fun serve(socket: Socket) {
        val input = DataInputStream(socket.getInputStream().buffered())
        val (verb, path) = input.line().split(' ')
        require(verb == "POST")
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = input.line()
            if (line.isEmpty()) break
            require(headers.size < 80)
            headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
        }
        val length = headers.getValue("content-length").toInt()
        require(length in 1..65536)
        val raw = ByteArray(length)
        input.readFully(raw)
        val (op, id) = parse(String(raw))
        fun reply(status: String, body: String, extra: String = "") {
            val b = body.toByteArray()
            socket.getOutputStream().apply {
                write(
                    "HTTP/1.1 $status\r\nConnection: close\r\n${extra}Content-Type: application/soap+xml; charset=utf-8\r\nContent-Length: ${b.size}\r\n\r\n"
                        .toByteArray()
                )
                write(b)
            }
        }
        if (
            op !in
                listOf(
                    "GetSystemDateAndTime",
                    "GetServices",
                    "GetCapabilities",
                    "GetServiceCapabilities",
                ) && !rtsp.auth.accept(verb, path, headers["authorization"].orEmpty())
        ) {
            reply("401 Unauthorized", "", "WWW-Authenticate: ${rtsp.auth.challenge}\r\n")
            return
        }
        val isMedia = path.contains("media")
        val tag = if (isMedia) "trt" else "tds"
        val ns = if (isMedia) media else dev
        val body =
            when (op) {
                "GetServices" ->
                    listOf(dev to url, media to m).joinToString("") { (n, u) ->
                        "<tds:Service><tds:Namespace>$n</tds:Namespace><tds:XAddr>$u</tds:XAddr><tds:Version>$version</tds:Version></tds:Service>"
                    }
                "GetCapabilities" ->
                    "<tds:Capabilities><tt:Device><tt:XAddr>$url</tt:XAddr><tt:System><tt:DiscoveryResolve>true</tt:DiscoveryResolve><tt:DiscoveryBye>false</tt:DiscoveryBye><tt:RemoteDiscovery>false</tt:RemoteDiscovery><tt:SystemBackup>false</tt:SystemBackup><tt:SystemLogging>false</tt:SystemLogging><tt:FirmwareUpgrade>false</tt:FirmwareUpgrade><tt:SupportedVersions>$version</tt:SupportedVersions></tt:System></tt:Device><tt:Media><tt:XAddr>$m</tt:XAddr><tt:StreamingCapabilities>$streaming</tt:StreamingCapabilities></tt:Media></tds:Capabilities>"
                "GetServiceCapabilities" ->
                    if (isMedia)
                        """<trt:Capabilities><trt:ProfileCapabilities MaximumNumberOfProfiles="1"/><trt:StreamingCapabilities RTPMulticast="false" RTP_TCP="false" RTP_RTSP_TCP="true"/></trt:Capabilities>"""
                    else
                        """<tds:Capabilities><tds:Network/><tds:Security HttpDigest="true" UsernameToken="false"/><tds:System DiscoveryResolve="true"/></tds:Capabilities>"""
                "GetDeviceInformation" ->
                    "<tds:Manufacturer>Optic</tds:Manufacturer><tds:Model>Android Camera</tds:Model><tds:FirmwareVersion>0.1</tds:FirmwareVersion><tds:SerialNumber>$uuid</tds:SerialNumber><tds:HardwareId>Camera2</tds:HardwareId>"
                "GetScopes" ->
                    scopes.split(' ').joinToString("") {
                        "<tds:Scopes><tt:ScopeDef>Fixed</tt:ScopeDef><tt:ScopeItem>$it</tt:ScopeItem></tds:Scopes>"
                    }
                "GetSystemDateAndTime" -> {
                    val t = java.time.LocalDateTime.now(java.time.ZoneOffset.UTC)
                    "<tds:SystemDateAndTime><tt:DateTimeType>Manual</tt:DateTimeType><tt:DaylightSavings>false</tt:DaylightSavings><tt:UTCDateTime><tt:Time><tt:Hour>${t.hour}</tt:Hour><tt:Minute>${t.minute}</tt:Minute><tt:Second>${t.second}</tt:Second></tt:Time><tt:Date><tt:Year>${t.year}</tt:Year><tt:Month>${t.monthValue}</tt:Month><tt:Day>${t.dayOfMonth}</tt:Day></tt:Date></tt:UTCDateTime></tds:SystemDateAndTime>"
                }
                "GetProfiles",
                "GetProfile" -> {
                    val name = op.drop(3)
                    """<trt:$name token="main" fixed="true"><tt:Name>Optic</tt:Name><tt:VideoSourceConfiguration token="src">$source</tt:VideoSourceConfiguration><tt:VideoEncoderConfiguration token="avc">$encoder</tt:VideoEncoderConfiguration></trt:$name>"""
                }
                "GetVideoSources" ->
                    """<trt:VideoSources token="sensor"><tt:Framerate>$fps</tt:Framerate><tt:Resolution>$resolution</tt:Resolution></trt:VideoSources>"""
                "GetVideoEncoderConfigurations",
                "GetVideoEncoderConfiguration",
                "GetVideoSourceConfigurations",
                "GetVideoSourceConfiguration" -> {
                    val name = if (op.endsWith('s')) "Configurations" else "Configuration"
                    val enc = op.contains("Encoder")
                    """<trt:$name token="${if(enc)"avc" else "src"}">${if(enc)encoder else source}</trt:$name>"""
                }
                "GetStreamUri" ->
                    "<trt:MediaUri><tt:Uri>${rtsp.url}</tt:Uri><tt:InvalidAfterConnect>false</tt:InvalidAfterConnect><tt:InvalidAfterReboot>true</tt:InvalidAfterReboot><tt:Timeout>PT60S</tt:Timeout></trt:MediaUri>"
                else -> {
                    reply(
                        "500 Internal Server Error",
                        envelope(
                            "<s:Fault><s:Code><s:Value>s:Sender</s:Value></s:Code><s:Reason><s:Text xml:lang=\"en\">Action not supported</s:Text></s:Reason></s:Fault>"
                        ),
                    )
                    return
                }
            }
        val head =
            if (id.isEmpty()) ""
            else
                """<s:Header xmlns:a="http://www.w3.org/2005/08/addressing"><a:Action>$ns/${op}Response</a:Action><a:RelatesTo>$id</a:RelatesTo></s:Header>"""
        reply("200 OK", envelope("<$tag:${op}Response>$body</$tag:${op}Response>", head))
    }

    override fun close() {
        discovery?.close()
        listener.close()
    }
}
