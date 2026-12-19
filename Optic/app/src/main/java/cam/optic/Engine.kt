package cam.optic

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CaptureRequest as R
import android.hardware.camera2.params.RggbChannelVector
import android.media.*
import android.os.*
import android.util.Size
import android.view.Surface
import androidx.compose.runtime.*
import java.nio.ByteBuffer
import kotlin.math.*

class Lens(val id: String, val c: C) {
    val name = (if (c[C.LENS_FACING] == 0) "Front" else "Rear") + " $id"
    val focal = c[C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.firstOrNull()
    val iris = c[C.LENS_INFO_AVAILABLE_APERTURES]?.firstOrNull()
    val af = c[C.CONTROL_AF_AVAILABLE_MODES].orEmptyInts()
    val keys = c.availableCaptureRequestKeys
    val near =
        if (0 in af && R.LENS_FOCUS_DISTANCE in keys) c[C.LENS_INFO_MINIMUM_FOCUS_DISTANCE] ?: 0f
        else 0f
    val calibrated = c[C.LENS_INFO_FOCUS_DISTANCE_CALIBRATION] != 0
    val manual =
        c[C.REQUEST_AVAILABLE_CAPABILITIES].orEmptyInts().contains(1) &&
            c[C.SENSOR_INFO_SENSITIVITY_RANGE] != null &&
            c[C.SENSOR_INFO_EXPOSURE_TIME_RANGE] != null
    val ev = c[C.CONTROL_AE_COMPENSATION_RANGE]
    val wb = c[C.CONTROL_AWB_AVAILABLE_MODES].orEmptyInts()
    val gains =
        0 in wb &&
            R.COLOR_CORRECTION_GAINS in keys &&
            c[C.REQUEST_AVAILABLE_CAPABILITIES].orEmptyInts().contains(2)
    val zoom = c[C.CONTROL_ZOOM_RATIO_RANGE]
    val ois = c[C.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION].orEmptyInts().contains(1)
    val eis = c[C.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES].orEmptyInts().contains(1)
    val ranges = c[C.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES].orEmpty()
    val map = c[C.SCALER_STREAM_CONFIGURATION_MAP]!!
    val sizes =
        map.getOutputSizes(MediaCodec::class.java)
            .filter {
                it in map.getOutputSizes(SurfaceTexture::class.java) &&
                    it.width * 9 == it.height * 16 &&
                    it.height in 720..2160
            }
            .distinct()
            .sortedBy { it.width }

    fun rates(s: Size) =
        ranges
            .map { it.upper }
            .distinct()
            .filter {
                it in 15..60 &&
                    map.getOutputMinFrameDuration(MediaCodec::class.java, s) * it <= 1010000000L
            }
            .sorted()

    private fun IntArray?.orEmptyInts() = this ?: intArrayOf()
}

class Encoder(
    val size: Size,
    val fps: Int,
    val mb: Int,
    val server: Rtsp,
    val report: (Float) -> Unit,
) {
    val format =
        MediaFormat.createVideoFormat("video/avc", size.width, size.height).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
            )
            setInteger(MediaFormat.KEY_BIT_RATE, mb * 1000000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
        }
    val info =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
            it.isEncoder &&
                it.isHardwareAccelerated &&
                "video/avc" in it.supportedTypes &&
                it.getCapabilitiesForType("video/avc").isFormatSupported(format)
        } ?: error("No hardware AVC encoder for this preset")
    val codec = MediaCodec.createByCodecName(info.name)
    val surface: Surface
    @Volatile var active = true
    val drain: Thread

    init {
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = codec.createInputSurface()
            codec.start()
        } catch (e: Exception) {
            codec.release()
            throw e
        }
        drain =
            kotlin.concurrent.thread(name = "AVC") {
                val meta = MediaCodec.BufferInfo()
                var start = SystemClock.elapsedRealtime()
                var bytes = 0
                try {
                    while (active) {
                        val i = codec.dequeueOutputBuffer(meta, 20000)
                        if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val f = codec.outputFormat
                            server.config =
                                listOfNotNull(f.getByteBuffer("csd-0"), f.getByteBuffer("csd-1"))
                                    .flatMap { splitNal(it.bytes()) }
                        }
                        if (i >= 0) {
                            try {
                                bytes += meta.size
                                if (
                                    server.subs.isNotEmpty() &&
                                        meta.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                                ) {
                                    val data = codec.getOutputBuffer(i)!!.bytes()
                                    val units = splitNal(data)
                                    val frame =
                                        Frame(
                                            if (meta.flags and 1 == 1) server.config + units
                                            else units,
                                            (meta.presentationTimeUs * 9 / 100).toInt(),
                                        )
                                    server.subs.forEach {
                                        if (!it.offer(frame)) {
                                            it.poll()
                                            it.offer(frame)
                                        }
                                    }
                                }
                            } finally {
                                codec.releaseOutputBuffer(i, false)
                            }
                        }
                        val t = SystemClock.elapsedRealtime()
                        if (t - start >= 1000) {
                            report(bytes * .008f / (t - start))
                            start = t
                            bytes = 0
                        }
                    }
                } catch (e: Exception) {
                    if (active) Engine.fail(e.message ?: "Encoder failed")
                }
            }
    }

    fun ByteBuffer.bytes() = ByteArray(remaining()).also { get(it) }

    fun close() {
        active = false
        drain.join(500)
        surface.release()
        codec.release()
    }
}

object Engine {
    val thread = HandlerThread("Camera2").apply { start() }
    val handler = Handler(thread.looper)
    lateinit var manager: CameraManager
    var lenses by mutableStateOf(listOf<Lens>())
    var index by mutableIntStateOf(0)
    val lens
        get() = lenses[index]

    var size by mutableStateOf(Size(1920, 1080))
    var fps by mutableIntStateOf(30)
    var mb by mutableIntStateOf(8)
    var focus by mutableFloatStateOf(-1f)
    var single by mutableStateOf(false)
    var iso by mutableIntStateOf(0)
    var exposure by mutableLongStateOf(10000000L)
    var ev by mutableIntStateOf(0)
    var aeLock by mutableStateOf(false)
    var zoom by mutableFloatStateOf(1f)
    var wb by mutableIntStateOf(1)
    var kelvin by mutableIntStateOf(5500)
    var tint by mutableFloatStateOf(1f)
    var stab by mutableIntStateOf(0)
    var readIso by mutableIntStateOf(0)
    var readSpeed by mutableLongStateOf(0L)
    var readFocus by mutableFloatStateOf(0f)
    var afStatus by mutableIntStateOf(0)
    var error by mutableStateOf("")
    var status by mutableStateOf("Idle")
    var ip by mutableStateOf("")
    var rate by mutableFloatStateOf(0f)
    var clients by mutableIntStateOf(0)
    var started by mutableLongStateOf(0L)
    var running by mutableStateOf(false)
    var found by mutableStateOf(false)
    var preview: SurfaceTexture? = null
    private var output: Surface? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    var encoder: Encoder? = null
    private var generation = 0
    var stopService: (() -> Unit)? = null

    fun init(ctx: Context) {
        if (lenses.isNotEmpty()) return
        manager = ctx.getSystemService(CameraManager::class.java)
        lenses =
            manager.cameraIdList
                .mapNotNull {
                    runCatching { Lens(it, manager.getCameraCharacteristics(it)) }.getOrNull()
                }
                .filter { l -> l.sizes.any { l.rates(it).isNotEmpty() } }
        if (lenses.isEmpty()) {
            error = "No compatible 16:9 camera found"
            return
        }
        select(0)
    }

    fun select(i: Int) {
        if (running) return
        index = i
        val options = lens.sizes.filter { lens.rates(it).isNotEmpty() }
        size = options.minBy { abs(it.height - 1080) }
        fps = lens.rates(size).minBy { abs(it - 30) }
        focus = -1f
        single = false
        iso = 0
        ev = 0
        aeLock = false
        zoom = 1f
        wb = 1
        stab = 0
        restart()
    }

    fun fail(s: String) {
        error = s
        status = "Error"
        stopService?.invoke()
    }

    fun restart() {
        handler.post { open() }
    }

    fun closeCamera() {
        generation++
        session?.close()
        session = null
        device?.close()
        device = null
        output?.release()
        output = null
    }

    @SuppressLint("MissingPermission")
    private fun open() {
        closeCamera()
        val gen = generation
        if (lenses.isEmpty() || preview == null && encoder == null) return
        try {
            preview?.let {
                it.setDefaultBufferSize(size.width, size.height)
                output = Surface(it)
            }
            val targets = listOfNotNull(output, encoder?.surface)
            manager.openCamera(
                lens.id,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(d: CameraDevice) {
                        if (gen != generation) {
                            d.close()
                            return
                        }
                        device = d
                        try {
                            d.createCaptureSession(
                                targets,
                                object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(s: CameraCaptureSession) {
                                        if (gen != generation) {
                                            s.close()
                                            return
                                        }
                                        session = s
                                        applyNow(false)
                                    }

                                    override fun onConfigureFailed(s: CameraCaptureSession) {
                                        if (gen == generation)
                                            fail(
                                                "Capture configuration rejected. Try 720p at 30 fps."
                                            )
                                    }
                                },
                                handler,
                            )
                        } catch (e: Exception) {
                            fail(e.toString())
                        }
                    }

                    override fun onDisconnected(d: CameraDevice) {
                        d.close()
                        if (gen == generation) fail("Camera disconnected")
                    }

                    override fun onError(d: CameraDevice, e: Int) {
                        d.close()
                        if (gen == generation) fail("Camera error $e")
                    }
                },
                handler,
            )
        } catch (e: Exception) {
            fail(e.toString())
        }
    }

    val callback =
        object : CameraCaptureSession.CaptureCallback() {
            var last = 0L

            override fun onCaptureCompleted(s: CameraCaptureSession, r: R, v: TotalCaptureResult) {
                if (SystemClock.elapsedRealtime() - last < 180) return
                last = SystemClock.elapsedRealtime()
                readIso = v[CaptureResult.SENSOR_SENSITIVITY] ?: 0
                readSpeed = v[CaptureResult.SENSOR_EXPOSURE_TIME] ?: 0
                readFocus = v[CaptureResult.LENS_FOCUS_DISTANCE] ?: 0f
                afStatus = v[CaptureResult.CONTROL_AF_STATE] ?: 0
            }
        }

    fun update(trigger: Boolean = false) {
        handler.post { applyNow(trigger) }
    }

    private fun applyNow(trigger: Boolean) {
        val s = session ?: return
        val d = device ?: return
        val l = lens
        try {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            with(b) {
                output?.let { addTarget(it) }
                encoder?.surface?.let { addTarget(it) }
                l.ranges
                    .filter { it.upper == fps }
                    .maxByOrNull { it.lower }
                    ?.let { set(R.CONTROL_AE_TARGET_FPS_RANGE, it) }
                if (iso > 0 && l.manual) {
                    set(R.CONTROL_AE_MODE, 0)
                    set(R.SENSOR_SENSITIVITY, l.c[C.SENSOR_INFO_SENSITIVITY_RANGE]!!.clamp(iso))
                    set(
                        R.SENSOR_EXPOSURE_TIME,
                        l.c[C.SENSOR_INFO_EXPOSURE_TIME_RANGE]!!.clamp(
                            min(exposure, 1000000000L / fps)
                        ),
                    )
                    set(R.SENSOR_FRAME_DURATION, 1000000000L / fps)
                } else {
                    l.ev?.let { set(R.CONTROL_AE_EXPOSURE_COMPENSATION, it.clamp(ev)) }
                    if (l.c[C.CONTROL_AE_LOCK_AVAILABLE] == true) set(R.CONTROL_AE_LOCK, aeLock)
                }
                val mode =
                    when {
                        focus >= 0 && l.near > 0 -> 0
                        single && 1 in l.af -> 1
                        3 in l.af -> 3
                        4 in l.af -> 4
                        else -> l.af.firstOrNull() ?: 0
                    }
                set(R.CONTROL_AF_MODE, mode)
                if (mode == 0 && focus >= 0 && l.near > 0)
                    set(R.LENS_FOCUS_DISTANCE, focus.coerceIn(0f, l.near))
                l.zoom?.let { set(R.CONTROL_ZOOM_RATIO, it.clamp(zoom)) }
                if (wb in l.wb) set(R.CONTROL_AWB_MODE, wb)
                if (wb == 0 && l.gains) {
                    val x = kelvin / 5500f
                    set(R.COLOR_CORRECTION_MODE, 0)
                    set(
                        R.COLOR_CORRECTION_GAINS,
                        RggbChannelVector(max(1f, 2 * x), tint, tint, max(1f, 1.8f / x)),
                    )
                    val unit = android.util.Rational(1, 1)
                    val zero = android.util.Rational(0, 1)
                    set(
                        R.COLOR_CORRECTION_TRANSFORM,
                        android.hardware.camera2.params.ColorSpaceTransform(
                            Array(9) { if (it % 4 == 0) unit else zero }
                        ),
                    )
                }
                if (l.ois) set(R.LENS_OPTICAL_STABILIZATION_MODE, if (stab == 1) 1 else 0)
                if (l.eis) set(R.CONTROL_VIDEO_STABILIZATION_MODE, if (stab == 2) 1 else 0)
                if (trigger && mode == 1) {
                    set(R.CONTROL_AF_TRIGGER, 2)
                    s.capture(build(), null, handler)
                    set(R.CONTROL_AF_TRIGGER, 1)
                    s.capture(build(), null, handler)
                    set(R.CONTROL_AF_TRIGGER, 0)
                }
            }
            s.setRepeatingRequest(b.build(), callback, handler)
        } catch (e: Exception) {
            fail(e.toString())
        }
    }
}
