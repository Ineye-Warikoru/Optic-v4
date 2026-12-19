package cam.optic

import android.app.*
import android.content.*
import android.net.*
import android.net.wifi.WifiManager
import android.os.*
import android.security.keystore.*
import androidx.compose.runtime.*
import java.net.Inet4Address
import java.security.KeyStore
import java.util.*
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec

class Config(ctx: Context) {
    val store = ctx.getSharedPreferences("camera", 0)
    val id =
        store.getString("id", null)
            ?: UUID.randomUUID().toString().also { store.edit().putString("id", it).apply() }
    var user by mutableStateOf(store.getString("user", "optic")!!)
    var rtsp by mutableIntStateOf(store.getInt("rtsp", 8554))
    var http by mutableIntStateOf(store.getInt("http", 8080))
    var allowed by mutableStateOf(store.getString("allowed", "")!!)
    var ready by mutableStateOf(store.contains("secret"))

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return ks.getKey("optic", null) as? SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore")
                .apply {
                    init(
                        KeyGenParameterSpec.Builder(
                                "optic",
                                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                            )
                            .setBlockModes("GCM")
                            .setEncryptionPaddings("NoPadding")
                            .build()
                    )
                }
                .generateKey()
    }

    fun save(name: String, password: String, r: Int, h: Int, ip: String) {
        require(name.matches(Regex("[a-zA-Z0-9_-]{1,32}"))) { "Use a simple alphanumeric username" }
        require(r in 1024..65535 && h in 1024..65535 && r != h) { "Use distinct ports 1024–65535" }
        require(
            ip.isEmpty() ||
                android.util.Patterns.IP_ADDRESS.matcher(ip).matches() && !ip.contains(':')
        ) {
            "Enter one IPv4 address or leave blank"
        }
        val editor = store.edit()
        if (!ready || password.isNotEmpty() || name != user) {
            require(password.length >= 12 && password.all { it.code in 33..126 }) {
                "Use 12+ printable ASCII characters without spaces"
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val data = cipher.iv + cipher.doFinal(md5("$name:Optic:$password").toByteArray())
            editor.putString("secret", Base64.getEncoder().encodeToString(data))
        }
        editor
            .putString("user", name)
            .putString("allowed", ip)
            .putInt("rtsp", r)
            .putInt("http", h)
            .apply()
        user = name
        allowed = ip
        rtsp = r
        http = h
        ready = true
    }

    fun auth(): Auth {
        val data = Base64.getDecoder().decode(store.getString("secret", "")!!)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        return Auth(user, String(cipher.doFinal(data, 12, data.size - 12)))
    }
}

fun Context.wifiIP(): String {
    val cm = getSystemService(ConnectivityManager::class.java)
    return cm.allNetworks
        .filter {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
        .flatMap { cm.getLinkProperties(it)?.linkAddresses.orEmpty() }
        .map { it.address }
        .filterIsInstance<Inet4Address>()
        .firstOrNull()
        ?.hostAddress
        .orEmpty()
}

class CameraService : Service() {
    val e = Engine
    lateinit var config: Config
    var server: Rtsp? = null
    var soap: Onvif? = null
    lateinit var wake: PowerManager.WakeLock
    lateinit var multicast: WifiManager.MulticastLock
    @Volatile var active = false

    override fun onBind(intent: Intent) = null

    override fun onCreate() {
        super.onCreate()
        config = Config(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("camera", "Camera streaming", NotificationManager.IMPORTANCE_LOW)
        )
        val open =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val stop =
            PendingIntent.getService(
                this,
                1,
                Intent(this, CameraService::class.java).setAction("stop"),
                PendingIntent.FLAG_IMMUTABLE,
            )
        startForeground(
            100,
            Notification.Builder(this, "camera")
                .setContentTitle("Optic • Network camera")
                .setContentText("Camera streaming enabled")
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, "Stop", stop).build())
                .build(),
        )
        wake =
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Optic:stream")
        wake.acquire()
        multicast =
            applicationContext
                .getSystemService(WifiManager::class.java)
                .createMulticastLock("Optic")
        multicast.acquire()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop" || e.lenses.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!active) {
            active = true
            e.running = true
            e.status = "Starting"
            e.stopService = { stopSelf() }
            e.handler.post(check)
        }
        return START_NOT_STICKY
    }

    val check =
        object : Runnable {
            override fun run() {
                if (!active) return
                try {
                    val ip = wifiIP()
                    if (ip != server?.ip.orEmpty() || server == null) {
                        if (server != null) releaseStream()
                        e.ip = ip
                        if (ip.isEmpty()) e.status = "Waiting for Wi-Fi"
                        else {
                            val r = Rtsp(ip, config.rtsp, config.auth(), config.allowed)
                            server = r
                            e.encoder =
                                Encoder(e.size, e.fps, e.mb, r) {
                                    e.rate = it
                                    e.clients = r.subs.size
                                }
                            soap =
                                Onvif(
                                    r,
                                    config.http,
                                    config.id,
                                    e.size.width,
                                    e.size.height,
                                    e.fps,
                                    e.mb * 1000,
                                    config.allowed,
                                )
                            e.found = soap?.discovery != null
                            e.started = SystemClock.elapsedRealtime()
                            e.status = "Streaming"
                            e.restart()
                        }
                    }
                    e.handler.postDelayed(this, 2000)
                } catch (ex: Exception) {
                    e.fail(ex.message ?: ex.toString())
                }
            }
        }

    fun releaseStream() {
        e.closeCamera()
        soap?.close()
        soap = null
        server?.close()
        server = null
        e.encoder?.close()
        e.encoder = null
        e.found = false
        e.rate = 0f
        e.clients = 0
        e.started = 0L
    }

    override fun onDestroy() {
        active = false
        e.handler.removeCallbacks(check)
        e.stopService = null
        e.handler.post {
            releaseStream()
            e.running = false
            e.status = "Offline"
            e.restart()
        }
        if (wake.isHeld) wake.release()
        if (multicast.isHeld) multicast.release()
        super.onDestroy()
    }
}
