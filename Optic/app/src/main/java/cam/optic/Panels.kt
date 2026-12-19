package cam.optic

import android.hardware.camera2.CameraCharacteristics as C
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.*
import kotlin.math.*

@Composable
fun Note(s: String) {
    Text(s, color = Color.LightGray, modifier = Modifier.padding(vertical = 7.dp), fontSize = 14.sp)
}

@Composable
fun Option(s: String, selected: Boolean = false, enabled: Boolean = true, action: () -> Unit) {
    OutlinedButton(action, Modifier.fillMaxWidth(), enabled = enabled) {
        Text(s, color = if (!enabled) Color.Gray else if (selected) blue else Color.White)
    }
}

fun focusName() =
    when {
        e.lens.near <= 0 && e.lens.af.none { it > 0 } -> "Fixed"
        e.focus >= 0 ->
            if (e.focus == 0f) "∞"
            else if (e.lens.calibrated) "≈ %.2f m".format(1f / e.focus) else "%.2f".format(e.focus)
        e.single ->
            when (e.afStatus) {
                4 -> "Locked"
                5 -> "Not focused"
                else -> "Single"
            }
        else -> "Auto"
    }

fun setDistance(d: Float) {
    e.focus = d.coerceIn(0f, e.lens.near)
    e.single = false
    e.update()
}

@Composable
fun FocusBar() {
    val limit = e.lens.near
    val d = if (e.focus < 0) e.readFocus else e.focus
    Slider(
        if (limit > 0) sqrt((d / limit).coerceIn(0f, 1f)) else 0f,
        { setDistance(limit * it * it) },
        modifier = Modifier.height(38.dp),
        enabled = limit > 0,
    )
}

@Composable
fun Manual(page: String) {
    val l = e.lens
    when (page) {
        "Focus" -> {
            Note("${focusName()} • infinity on the left, closest focus on the right")
            FocusBar()
            val d = if (e.focus < 0) e.readFocus else e.focus
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
                Button({ setDistance(d - l.near / 1000) }, enabled = l.near > 0) { Text("− Far") }
                Button({ setDistance(d + l.near / 1000) }, enabled = l.near > 0) { Text("Near +") }
            }
            Option("Continuous autofocus", e.focus < 0 && !e.single, 3 in l.af || 4 in l.af) {
                e.single = false
                e.focus = -1f
                e.update()
            }
            Option("Single AF & lock", e.single, 1 in l.af) {
                e.focus = -1f
                e.single = true
                e.update(true)
            }
            Option("Hold current distance", e.focus >= 0, l.near > 0) { setDistance(e.readFocus) }
            Note(
                if (l.near > 0)
                    "At maximum, move farther from the subject or try another lens. The motor cannot travel beyond its physical limit."
                else "Manual focus unavailable on this lens."
            )
            l.zoom?.let {
                if (it.upper > it.lower) {
                    Note("Zoom %.2f×".format(e.zoom))
                    Slider(
                        e.zoom,
                        {
                            e.zoom = it
                            e.update()
                        },
                        valueRange = it.lower..it.upper,
                    )
                }
            }
        }
        "Exposure" -> {
            Option("Automatic exposure", e.iso == 0) {
                e.iso = 0
                e.update()
            }
            Option(
                "Exposure lock",
                e.aeLock,
                l.c[C.CONTROL_AE_LOCK_AVAILABLE] == true && e.iso == 0,
            ) {
                e.aeLock = !e.aeLock
                e.update()
            }
            l.ev?.let {
                if (it.upper > it.lower) {
                    Note("Compensation ${e.ev} steps")
                    Slider(
                        e.ev.toFloat(),
                        {
                            e.ev = it.roundToInt()
                            e.update()
                        },
                        enabled = e.iso == 0,
                        valueRange = it.lower.toFloat()..it.upper.toFloat(),
                    )
                }
            }
            Option("Manual ISO and shutter", e.iso > 0, l.manual) {
                e.iso = l.c[C.SENSOR_INFO_SENSITIVITY_RANGE]!!.clamp(e.readIso.coerceAtLeast(1))
                e.exposure = e.readSpeed.coerceAtLeast(1000)
                e.aeLock = false
                e.update()
            }
            if (l.manual && e.iso > 0) {
                val a = l.c[C.SENSOR_INFO_SENSITIVITY_RANGE]!!
                val t = l.c[C.SENSOR_INFO_EXPOSURE_TIME_RANGE]!!
                Note("ISO ${e.iso}")
                Slider(
                    ln(e.iso.toFloat()),
                    {
                        e.iso = a.clamp(exp(it).roundToInt())
                        e.update()
                    },
                    valueRange = ln(a.lower.toFloat())..ln(a.upper.toFloat()),
                )
                val upper = min(t.upper, 1000000000L / e.fps)
                Note("Shutter 1/${1000000000L/e.exposure}")
                Slider(
                    ln(e.exposure.toFloat()),
                    {
                        e.exposure = exp(it).toLong().coerceIn(t.lower, upper)
                        e.update()
                    },
                    valueRange = ln(t.lower.toFloat())..ln(upper.toFloat()),
                )
            }
        }
        "Color" -> {
            listOf(
                    "Manual gains",
                    "Auto",
                    "Incandescent",
                    "Fluorescent",
                    "Warm fluorescent",
                    "Daylight",
                    "Cloudy",
                    "Twilight",
                    "Shade",
                )
                .forEachIndexed { i, name ->
                    if (i in l.wb)
                        Option(name, e.wb == i, i != 0 || l.gains) {
                            e.wb = i
                            e.update()
                        }
                }
            if (e.wb == 0 && l.gains) {
                Note("Estimated ${e.kelvin} K • uncalibrated RGB gains")
                Slider(
                    e.kelvin.toFloat(),
                    {
                        e.kelvin = it.toInt()
                        e.update()
                    },
                    valueRange = 2200f..9000f,
                )
                Note("Green tint %.2f".format(e.tint))
                Slider(
                    e.tint,
                    {
                        e.tint = it
                        e.update()
                    },
                    valueRange = 1f..2f,
                )
            }
            Note(
                "Brightness, saturation, contrast and sharpness sliders are not provided by this pipeline."
            )
        }
        "Video" -> {
            if (e.running) Note("Stop streaming to change encoding.")
            l.sizes.forEach { s ->
                val rates = l.rates(s)
                Option(s.toString(), s == e.size, !e.running && rates.isNotEmpty()) {
                    e.size = s
                    e.fps = rates.minBy { abs(it - e.fps) }
                    e.restart()
                }
            }
            l.rates(e.size).forEach { n ->
                Option("$n fps", n == e.fps, !e.running) {
                    e.fps = n
                    e.update()
                }
            }
            Note("H.264 • ${e.mb} Mbps")
            Slider(
                e.mb.toFloat(),
                { e.mb = it.roundToInt() },
                enabled = !e.running,
                valueRange = 1f..50f,
            )
            listOf("Stabilization off", "Optical", "Electronic").forEachIndexed { i, name ->
                Option(name, e.stab == i, i == 0 || i == 1 && l.ois || i == 2 && l.eis) {
                    e.stab = i
                    e.update()
                }
            }
        }
    }
}

@Composable
fun SettingsPanel(cfg: Config, done: () -> Unit) {
    var name by remember { mutableStateOf(cfg.user) }
    var pwd by remember { mutableStateOf("") }
    var rtsp by remember { mutableStateOf(cfg.rtsp.toString()) }
    var http by remember { mutableStateOf(cfg.http.toString()) }
    var allowed by remember { mutableStateOf(cfg.allowed) }
    Note(
        "Trusted Wi-Fi only. Digest authentication does not encrypt video. ${if(e.running)"Stop streaming to edit." else ""}"
    )
    OutlinedTextField(
        name,
        { name = it },
        label = { Text("Username") },
        enabled = !e.running,
        singleLine = true,
    )
    OutlinedTextField(
        pwd,
        { pwd = it },
        visualTransformation = PasswordVisualTransformation(),
        label = { Text(if (cfg.ready) "New password (optional)" else "Password (12+ characters)") },
        enabled = !e.running,
        singleLine = true,
    )
    OutlinedTextField(
        rtsp,
        { rtsp = it },
        label = { Text("RTSP port") },
        enabled = !e.running,
        singleLine = true,
    )
    OutlinedTextField(
        http,
        { http = it },
        label = { Text("ONVIF port") },
        enabled = !e.running,
        singleLine = true,
    )
    OutlinedTextField(
        allowed,
        { allowed = it },
        label = { Text("Only allow this IPv4 (optional)") },
        enabled = !e.running,
        singleLine = true,
    )
    Option("Save network settings", true, !e.running) {
        try {
            cfg.save(name, pwd, rtsp.toIntOrNull() ?: 0, http.toIntOrNull() ?: 0, allowed)
            done()
        } catch (ex: Exception) {
            e.error = ex.message ?: "Settings rejected"
        }
    }
    Note(
        "Auto rotate follows the Android system setting. Tap the preview for focus. The red button toggles streaming, not local recording."
    )
}

@Composable
fun StreamPanel(cfg: Config, settings: () -> Unit, start: () -> Unit) {
    val clip = LocalClipboardManager.current
    val online = e.started > 0
    val ip = e.ip
    Note(
        "Wi-Fi: ${ip.ifBlank{"Not connected"}}\nRTSP / ONVIF: ${e.status}\nDiscovery: ${if(e.found)"Listening" else "Inactive"}\n${e.clients} clients  •  %.2f Mbps encoded"
            .format(e.rate)
    )
    Button(start) {
        Text(
            if (!cfg.ready) "Set credentials"
            else if (e.running) "Stop streaming" else "Start streaming"
        )
    }
    Option("Network settings", false, !e.running, settings)
    if (ip.isNotEmpty())
        listOf("rtsp://$ip:${cfg.rtsp}/live", "http://$ip:${cfg.http}/onvif/device_service")
            .forEach { url ->
                Note(url)
                Option(
                    "Copy ${if(url.startsWith("rtsp"))"RTSP URL" else "ONVIF address"}",
                    false,
                    online,
                ) {
                    clip.setText(AnnotatedString(url))
                }
            }
    Note(
        "Windows 11 • Experimental\nOn the same IPv4 subnet, allow multicast and disable Wi-Fi client isolation. Open Settings → Bluetooth & devices → Cameras → Search for cameras. Select Optic if found and enter the saved credentials. Profile S pairing is not verified. Video only."
    )
    Note(
        "OBS Studio\nAdd a Media Source, clear Local File, and enter rtsp://user:password@PHONE_IP:${cfg.rtsp}/live using URL-encoded credentials. Avoid sharing scene collections with passwords. Use OBS Virtual Camera as the camera in Teams, Zoom or Discord. Choose a separate microphone."
    )
}
