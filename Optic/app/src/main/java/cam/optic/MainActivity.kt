package cam.optic

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.hardware.camera2.CameraCharacteristics as C
import android.os.*
import android.view.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.*
import kotlinx.coroutines.*

val blue = Color(0xff45caff)
val glass = Color(0xc2090f17)
val e = Engine

class MainActivity : ComponentActivity() {
    var allowed by mutableStateOf(false)
    var previewVisible by mutableStateOf(true)
    val request =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            allowed = it
            if (it) e.init(applicationContext)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        window.insetsController?.apply {
            hide(android.view.WindowInsets.Type.systemBars())
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val cfg = Config(applicationContext)
        allowed =
            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (allowed) e.init(applicationContext) else request.launch(Manifest.permission.CAMERA)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = blue)) {
                Box(
                    Modifier.fillMaxSize().background(Color.Black).displayCutoutPadding(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!allowed)
                        Button({ request.launch(Manifest.permission.CAMERA) }) {
                            Text("Allow camera access")
                        }
                    else if (e.lenses.isEmpty()) Text(e.error, color = Color.White)
                    else Dashboard(cfg, previewVisible)
                }
            }
        }
    }

    override fun onStop() {
        previewVisible = false
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        previewVisible = true
    }
}

@Composable
fun Tool(
    icon: ImageVector,
    label: String,
    on: Boolean = false,
    enabled: Boolean = true,
    click: () -> Unit,
) {
    IconButton(click, enabled = enabled, modifier = Modifier.size(42.dp)) {
        Icon(icon, label, tint = if (!enabled) Color.Gray else if (on) blue else Color.White)
    }
}

@Composable
fun Metric(label: String, value: String, small: Boolean = false, click: () -> Unit) {
    Column(Modifier.clickable(onClick = click).padding(3.dp)) {
        Text(
            label.uppercase(),
            fontSize = if (small) 9.sp else 10.sp,
            color = Color.LightGray,
            fontWeight = FontWeight.Bold,
        )
        Text(
            value,
            fontSize = if (small) 13.sp else 16.sp,
            color = Color.White,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
fun Dashboard(cfg: Config, previewVisible: Boolean) {
    val ctx = LocalContext.current
    var panel by remember { mutableStateOf("") }
    var grid by remember { mutableStateOf(true) }
    var guides by remember { mutableStateOf(true) }
    var clean by remember { mutableStateOf(false) }
    val toggle = {
        if (e.running) ctx.stopService(Intent(ctx, CameraService::class.java))
        else if (!cfg.ready) panel = "Settings"
        else ctx.startForegroundService(Intent(ctx, CameraService::class.java))
        Unit
    }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val start = {
        if (
            cfg.ready &&
                !e.running &&
                Build.VERSION.SDK_INT >= 33 &&
                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
        )
            notify.launch(Manifest.permission.POST_NOTIFICATIONS)
        toggle()
    }
    BackHandler(panel.isNotEmpty() || clean) {
        panel = ""
        clean = false
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val portrait = maxHeight > maxWidth
        val pad = if (clean) 0.dp else 144.dp
        Box(
            Modifier.fillMaxSize()
                .padding(end = if (portrait) 0.dp else pad, bottom = if (portrait) pad else 0.dp)
                .clickable { if (clean) clean = false else panel = "Focus" }
        ) {
            if (previewVisible) Preview()
            if (!clean) {
                Canvas(Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    val white = Color.White.copy(.38f)
                    if (grid)
                        for (i in 1..2) {
                            drawLine(white, Offset(w * i / 3, 0f), Offset(w * i / 3, h), 1.5f)
                            drawLine(white, Offset(0f, h * i / 3), Offset(w, h * i / 3), 1.5f)
                        }
                    if (guides)
                        for (x in listOf(-1, 1)) for (y in listOf(-1, 1)) for (n in 0..1) {
                            val a =
                                Offset(
                                    w * (.5f + x * if (n == 0) .43f else .05f),
                                    h * (.5f + y * if (n == 0) .28f else .05f),
                                )
                            val color = if (n == 0) Color.White else blue
                            val length = if (n == 0) 13.dp.toPx() else 7.dp.toPx()
                            drawLine(color, a, a - Offset(x * length, 0f), 3f)
                            drawLine(color, a, a - Offset(0f, y * length), 3f)
                        }
                }
                val l = e.lens
                Column(
                    Modifier.fillMaxWidth()
                        .background(Color.Black.copy(.5f))
                        .padding(horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    var now by remember { mutableLongStateOf(0) }
                    LaunchedEffect(e.started) {
                        while (true) {
                            now =
                                if (e.started > 0) SystemClock.elapsedRealtime() - e.started else 0
                            delay(50)
                        }
                    }
                    val clock =
                        "%02d:%02d:%02d:%02d"
                            .format(
                                now / 3600000,
                                now / 60000 % 60,
                                now / 1000 % 60,
                                now % 1000 * e.fps / 1000,
                            )
                    if (portrait)
                        Text(
                            clock,
                            color = if (e.started > 0) Color.Red else Color.White,
                            fontSize = 21.sp,
                        )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Metric("Lens", l.focal?.let { "%.1f".format(it) } ?: l.id, portrait) {
                            panel = "Camera"
                        }
                        Metric("FPS", e.fps.toString(), portrait) { panel = "Video" }
                        Metric(
                            "Shutter",
                            if (e.readSpeed > 0) "1/${1000000000/e.readSpeed}" else "Auto",
                            portrait,
                        ) {
                            panel = "Exposure"
                        }
                        if (!portrait) {
                            Metric("Iris", l.iris?.let { "ƒ$it" } ?: "—") { panel = "Camera" }
                            Text(
                                clock,
                                color = if (e.started > 0) Color.Red else Color.White,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Metric("ISO", e.readIso.toString(), portrait) { panel = "Exposure" }
                        Metric(
                            "WB",
                            when (e.wb) {
                                0 -> "${e.kelvin}K"
                                1 -> "Auto"
                                else -> "P${e.wb}"
                            },
                            portrait,
                        ) {
                            panel = "Color"
                        }
                        Metric("16:9", "${e.size.height}p", portrait) { panel = "Video" }
                    }
                }
                Column(
                    Modifier.align(Alignment.CenterStart)
                        .padding(8.dp)
                        .background(glass, RoundedCornerShape(14.dp))
                ) {
                    Tool(Icons.Outlined.GridOn, "Thirds", grid) { grid = !grid }
                    Tool(Icons.Outlined.CropFree, "Guides", guides) { guides = !guides }
                    Tool(Icons.Outlined.Exposure, "Exposure") { panel = "Exposure" }
                    Tool(Icons.Outlined.FilterCenterFocus, "Focus") { panel = "Focus" }
                }
                Row(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    if (!portrait) Metric("Encoder", "%.1f Mb/s".format(e.rate)) { panel = "Video" }
                    Column(
                        Modifier.weight(1f)
                            .padding(horizontal = 10.dp)
                            .background(glass, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp)
                    ) {
                        Text(
                            "FOCUS    ${focusName()}",
                            color = blue,
                            fontSize = 12.sp,
                            modifier = Modifier.clickable { panel = "Focus" }.padding(top = 5.dp),
                        )
                        FocusBar()
                    }
                    Row(
                        Modifier.background(glass, RoundedCornerShape(10.dp))
                            .clickable { panel = "Stream" }
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.Wifi,
                            "Stream",
                            tint = if (e.running) blue else Color.White,
                        )
                        Column {
                            Text(e.status, color = Color.White, fontSize = 12.sp)
                            Text(
                                e.ip.ifEmpty { "No Wi-Fi" },
                                fontSize = 10.sp,
                                color = Color.LightGray,
                            )
                        }
                    }
                }
            }
        }
        if (!clean) {
            @Composable
            fun rail(menu: Boolean, content: @Composable () -> Unit) {
                val m =
                    Modifier.align(if (portrait) Alignment.BottomCenter else Alignment.CenterEnd)
                        .padding(
                            end = if (!portrait && !menu) 68.dp else 0.dp,
                            bottom = if (portrait && !menu) 68.dp else 0.dp,
                        )
                        .background(if (menu) Color(0xff06080b) else Color(0xff11151a))
                val width = if (menu) 68.dp else 76.dp
                if (portrait)
                    Row(
                        m.fillMaxWidth().height(width),
                        Arrangement.SpaceEvenly,
                        Alignment.CenterVertically,
                    ) {
                        content()
                    }
                else
                    Column(
                        m.fillMaxHeight().width(width),
                        Arrangement.SpaceEvenly,
                        Alignment.CenterHorizontally,
                    ) {
                        content()
                    }
            }
            rail(false) {
                Tool(Icons.Outlined.Fullscreen, "Clean preview") { clean = true }
                Tool(
                    Icons.Outlined.Cameraswitch,
                    "Switch lens",
                    enabled = !e.running && e.lenses.size > 1,
                ) {
                    e.select((e.index + 1) % e.lenses.size)
                }
                Box(
                    Modifier.size(60.dp).border(2.dp, Color.White, CircleShape).clickable {
                        start()
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(if (e.running) 25.dp else 46.dp)
                            .background(
                                Color(0xffff3948),
                                if (e.running) RoundedCornerShape(6.dp) else CircleShape,
                            )
                    )
                }
                Tool(Icons.Outlined.RestartAlt, "Restart camera") { e.restart() }
                Tool(Icons.Outlined.CenterFocusStrong, "Focus controls") { panel = "Focus" }
            }
            rail(true) {
                listOf(
                        "Camera" to Icons.Outlined.Videocam,
                        "Stream" to Icons.Outlined.Wifi,
                        "Controls" to Icons.Outlined.Tune,
                        "Settings" to Icons.Outlined.Settings,
                    )
                    .forEach { (label, icon) ->
                        val tint = if (label == (panel.ifEmpty { "Camera" })) blue else Color.White
                        Column(
                            Modifier.clickable { panel = label }.padding(5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Icon(icon, label, tint = tint)
                            Text(label, color = tint, fontSize = 11.sp)
                        }
                    }
            }
        }
        if (panel.isNotEmpty()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(.35f)).clickable { panel = "" })
            Column(
                Modifier.align(Alignment.CenterEnd)
                    .widthIn(max = 390.dp)
                    .fillMaxHeight()
                    .background(Color(0xff0b1016))
                    .clickable(enabled = false) {}
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp)
            ) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text(panel, color = Color.White, fontSize = 23.sp)
                    Tool(Icons.Outlined.Close, "Close") { panel = "" }
                }
                when (panel) {
                    "Settings" -> SettingsPanel(cfg) { panel = "Stream" }
                    "Stream" -> StreamPanel(cfg, { panel = "Settings" }, start)
                    "Camera" -> {
                        e.lenses.forEachIndexed { i, l ->
                            Option(
                                "${l.name}   ${l.focal} mm   ƒ${l.iris}",
                                i == e.index,
                                !e.running,
                            ) {
                                e.select(i)
                            }
                        }
                        Option("Video settings") { panel = "Video" }
                        Option("Restart camera") { e.restart() }
                    }
                    "Controls" ->
                        listOf("Focus", "Exposure", "Color", "Video").forEach { p ->
                            Option(p) { panel = p }
                        }
                    else -> Manual(panel)
                }
            }
        }
        if (e.error.isNotEmpty())
            AlertDialog(
                { e.error = "" },
                confirmButton = { TextButton({ e.error = "" }) { Text("OK") } },
                text = { Text(e.error) },
            )
    }
    LaunchedEffect(Unit) {
        while (true) {
            if (!e.running) e.ip = withContext(Dispatchers.IO) { ctx.wifiIP() }
            delay(3000)
        }
    }
}

@Composable
fun Preview() {
    val lens = e.lens
    val s = e.size
    val config = LocalConfiguration.current
    AndroidView(
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener =
                    object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) {
                            e.preview = t
                            e.restart()
                            transformView(this@apply, lens, s)
                        }

                        override fun onSurfaceTextureSizeChanged(
                            t: SurfaceTexture,
                            w: Int,
                            h: Int,
                        ) {
                            transformView(this@apply, e.lens, e.size)
                        }

                        override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean {
                            if (e.preview === t) {
                                e.preview = null
                                e.restart()
                            }
                            e.handler.post { t.release() }
                            return false
                        }

                        override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
                    }
            }
        },
        modifier = Modifier.fillMaxSize(),
        update = { v -> if (config.orientation != 0) v.post { transformView(v, lens, s) } },
    )
}

fun transformView(v: TextureView, l: Lens, s: android.util.Size) {
    val w = v.width.toFloat()
    val h = v.height.toFloat()
    if (w * h == 0f) return
    val rot = (v.display?.rotation ?: 0) * 90
    val swapped = ((l.c[C.SENSOR_ORIENTATION] ?: 90) - rot) % 180 != 0
    val bw = if (swapped) s.height else s.width
    val bh = if (swapped) s.width else s.height
    val scale = max(w / bw, h / bh)
    v.setTransform(
        Matrix().apply {
            postRotate(-rot.toFloat(), w / 2, h / 2)
            postScale(
                bw * scale / (if (rot % 180 == 0) w else h),
                bh * scale / (if (rot % 180 == 0) h else w),
                w / 2,
                h / 2,
            )
        }
    )
}
