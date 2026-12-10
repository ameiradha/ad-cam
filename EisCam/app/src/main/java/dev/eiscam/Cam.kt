package dev.eiscam

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.*
import android.hardware.camera2.CameraCharacteristics as CC
import android.hardware.camera2.CaptureRequest as CR
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.location.LocationManager
import android.media.ExifInterface
import android.media.Image
import android.media.ImageReader
import android.media.MediaActionSound
import android.media.MediaRecorder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.Surface
import android.view.TextureView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.math.abs

class S {
    var camId = ""; var zoom = 1f
    var stab = 1                 // 0 none, 1 EIS only, 2 OIS+EIS
    var nr = -1                  // -1 = leave default
    var manualAe = false; var iso = 100; var expNs = 10_000_000L; var ev = 0
    var manualAf = false; var focus = 0f
    var awb = CR.CONTROL_AWB_MODE_AUTO
    var video = false; var vw = 1920; var vh = 1080; var fps = 30; var hevc = false; var mbps = 20
    var raw = false
    var tag = ""; var tagType = "int"; var hex = true; var eisId: String? = null
    var previewEis = false
    var sound = false; var geo = false
    var physId: String? = null; var lockPhys = true; var steadyPhys = "3"
}

data class Lens(val ratio: Float, val id: String, val zoom: Float)

class Cam(private val act: Activity, private val tv: TextureView, private val log: (String) -> Unit) {
    val s = S()
    val mgr = act.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val th = HandlerThread("cam").also { it.start() }
    val h = Handler(th.looper)
    private val ui = Handler(Looper.getMainLooper())
    private val exec = Executor { h.post(it) }
    private val prefs = act.getSharedPreferences("eiscam", 0)

    private var dev: CameraDevice? = null
    private var ss: CameraCaptureSession? = null
    private var ch: CC? = null
    private var prev: Surface? = null
    private var jpg: ImageReader? = null
    private var rawR: ImageReader? = null
    private var rec: MediaRecorder? = null
    private var recFile: File? = null
    private val rawImgs = ArrayDeque<Image>()
    private val rawRes = ArrayDeque<TotalCaptureResult>()
    private var counter = 0
    private val dir get() = act.getExternalFilesDir(null)!!
    private val stillCb = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(sess: CameraCaptureSession, r: CR, t: TotalCaptureResult) {
            if (rawR != null) { rawRes.add(t); pairDng() }
        }
    }

    private var lastDiag = 0L
    private val diagRe = Regex("eis|ois|stabil|crop", RegexOption.IGNORE_CASE)
    private fun fmt(v: Any?): String = when (v) {
        is IntArray -> v.toList().toString(); is ByteArray -> v.toList().toString()
        is FloatArray -> v.toList().toString(); is Array<*> -> v.toList().toString(); else -> v.toString()
    }
    private val diagCb = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(sess: CameraCaptureSession, r: CR, t: TotalCaptureResult) {
            val now = SystemClock.uptimeMillis()
            if (now - lastDiag < 4000) return
            lastDiag = now
            val sb = StringBuilder("RESULT OIS=${t.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)} VS=${t.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE)}")
            for (k in t.keys) {
                if (diagRe.containsMatchIn(k.name) && !k.name.startsWith("android.")) {
                    @Suppress("UNCHECKED_CAST")
                    sb.append(" ${k.name.substringAfterLast('.')}=${fmt(t.get(k as CaptureResult.Key<Any>))}")
                }
            }
            log(sb.toString().take(260))
        }
    }

    @Volatile var recording = false
    var lenses: List<Lens> = emptyList(); private set
    var onSize: ((Int, Int) -> Unit)? = null
    var onLenses: (() -> Unit)? = null

    private fun cc(id: String) = mgr.getCameraCharacteristics(id)
    private fun now() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + "_" + (counter++)
    private fun tagSuffix() = s.eisId?.let { "_eis$it" } ?: ""

    // ---------- lens discovery ----------
    fun backIds() = mgr.cameraIdList.filter { cc(it).get(CC.LENS_FACING) == CC.LENS_FACING_BACK }

    fun equiv(id: String): Float {
        val c = cc(id)
        val f = c.get(CC.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return 0f
        val sz = c.get(CC.SENSOR_INFO_PHYSICAL_SIZE) ?: return 0f
        return f * 43.27f / Math.hypot(sz.width.toDouble(), sz.height.toDouble()).toFloat()
    }

    private fun zoomRange(id: String): Range<Float>? = cc(id).get(CC.CONTROL_ZOOM_RATIO_RANGE)
    private fun isLogical(id: String) =
        cc(id).get(CC.REQUEST_AVAILABLE_CAPABILITIES)?.contains(CC.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true

    fun computeLenses(): List<Lens> {
        val ids = backIds()
        val targets = listOf(0.6f, 1f, 2f, 4f)
        val main = ids.maxByOrNull { id -> targets.count { zoomRange(id)?.contains(it) == true } } ?: return emptyList()
        val me = equiv(main)
        return targets.mapNotNull { r ->
            when {
                r == 1f -> Lens(r, main, 1f)
                isLogical(main) && zoomRange(main)?.contains(r) == true -> Lens(r, main, r)
                else -> {
                    val other = ids.firstOrNull { it != main && me > 0 && abs(equiv(it) / me - r) / r < 0.2f }
                    when {
                        other != null -> Lens(r, other, 1f)
                        zoomRange(main)?.contains(r) == true || r > 1f -> Lens(r, main, r)
                        else -> null
                    }
                }
            }
        }
    }

    fun videoSizes(id: String): List<Size> =
        cc(id).get(CC.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(MediaRecorder::class.java)
            ?.filter { it.width in 640..3840 }?.sortedByDescending { it.width * it.height } ?: emptyList()

    fun nrModes(id: String): List<Int> =
        cc(id).get(CC.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)?.toList() ?: emptyList()

    fun info(): String = buildString {
        for (id in mgr.cameraIdList) {
            val c = cc(id)
            val face = if (c.get(CC.LENS_FACING) == CC.LENS_FACING_BACK) "back" else "front/ext"
            appendLine("== ID $id ($face) physical=${c.physicalCameraIds} sensorOri=${c.get(CC.SENSOR_ORIENTATION)}")
            appendLine("focal=${c.get(CC.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList()} eq35=${"%.1f".format(equiv(id))} zoom=${zoomRange(id)}")
            appendLine("OIS=${c.get(CC.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.toList()} EIS=${c.get(CC.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toList()} NR=${c.get(CC.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)?.toList()}")
            appendLine("sessionKeys=${c.availableSessionKeys?.map { it.name }}")
            appendLine("vendorKeys=${c.availableCaptureRequestKeys.map { it.name }.filter { !it.startsWith("android.") }}")
            appendLine()
        }
    }

    // ---------- lifecycle ----------
    fun start() = h.post {
        lenses = computeLenses()
        val l = lenses.firstOrNull { it.ratio == 1f } ?: lenses.firstOrNull()
        if (l == null) { log("no back camera found"); return@post }
        s.zoom = l.zoom
        ui.post { onLenses?.invoke() }
        open(l.id)
    }

    @SuppressLint("MissingPermission")
    fun open(id: String, cb: ((Boolean) -> Unit)? = null) {
        closeAll()
        s.camId = id; ch = cc(id)
        // give the camera service a moment to release the previous device (avoids "max cameras in use")
        h.postDelayed({ doOpen(id, cb) }, 350)
    }

    @SuppressLint("MissingPermission")
    private fun doOpen(id: String, cb: ((Boolean) -> Unit)?) {
        try {
            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) { dev = d; startSession(cb) }
                override fun onDisconnected(d: CameraDevice) { d.close(); dev = null }
                override fun onError(d: CameraDevice, e: Int) {
                    d.close(); dev = null
                    val nm = when (e) { 1 -> "in use"; 2 -> "max cameras in use"; 3 -> "disabled"; 4 -> "device"; 5 -> "service"; else -> "?" }
                    log("camera error $e ($nm)"); cb?.invoke(false)
                }
            }, h)
        } catch (e: Exception) { log("open: ${e.message}"); cb?.invoke(false) }
    }

    private fun closeAll() {
        try { ss?.close() } catch (_: Exception) {}
        try { dev?.close() } catch (_: Exception) {}
        try { rec?.release() } catch (_: Exception) {}
        jpg?.close(); rawR?.close()
        ss = null; dev = null; rec = null; jpg = null; rawR = null; recording = false
    }

    fun close() = h.post {
        if (recording) toggleRecord()
        closeAll()
    }

    fun restart() = h.post { startSession() }
    fun update() = h.post { refresh() }

    // ---------- session ----------
    private fun previewSize(c: CC): Size {
        val map = c.get(CC.SCALER_STREAM_CONFIGURATION_MAP)!!
        val ar = if (s.video) s.vw / s.vh.toFloat() else 4f / 3f
        val all = map.getOutputSizes(android.graphics.SurfaceTexture::class.java)
        return all.filter { abs(it.width / it.height.toFloat() - ar) < 0.02f && it.width <= 1920 }
            .maxByOrNull { it.width } ?: all.first()
    }

    fun startSession(cb: ((Boolean) -> Unit)? = null) {
        val d = dev ?: return
        val c = ch ?: return
        try { ss?.close() } catch (_: Exception) {}
        ss = null
        val st = tv.surfaceTexture ?: return
        val ps = previewSize(c)
        st.setDefaultBufferSize(ps.width, ps.height)
        ui.post { onSize?.invoke(ps.width, ps.height) }
        prev = Surface(st)
        val outs = arrayListOf(oc(prev!!))
        try {
            if (s.video) {
                prepareRecorder()
                outs.add(oc(rec!!.surface))
            } else {
                val map = c.get(CC.SCALER_STREAM_CONFIGURATION_MAP)!!
                val js = map.getOutputSizes(ImageFormat.JPEG).maxByOrNull { it.width * it.height }!!
                jpg?.close()
                jpg = ImageReader.newInstance(js.width, js.height, ImageFormat.JPEG, 3).apply {
                    setOnImageAvailableListener({ saveJpeg(it) }, h)
                }
                outs.add(OutputConfiguration(jpg!!.surface))
                rawR?.close(); rawR = null
                val hasRaw = c.get(CC.REQUEST_AVAILABLE_CAPABILITIES)?.contains(CC.REQUEST_AVAILABLE_CAPABILITIES_RAW) == true
                val rs = map.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width * it.height }
                if (s.raw && hasRaw && rs != null) {
                    rawR = ImageReader.newInstance(rs.width, rs.height, ImageFormat.RAW_SENSOR, 3).apply {
                        setOnImageAvailableListener({ r -> r.acquireNextImage()?.let { rawImgs.add(it); pairDng() } }, h)
                    }
                    outs.add(OutputConfiguration(rawR!!.surface))
                } else if (s.raw) log("RAW not supported on this camera")
            }
            val sc = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outs, exec,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(x: CameraCaptureSession) { ss = x; refresh(); cb?.invoke(true) }
                    override fun onConfigureFailed(x: CameraCaptureSession) {
                        if (s.physId != null) { log("physical lens ${s.physId} rejected, falling back to logical zoom"); s.physId = null; startSession(cb) }
                        else { log("session configure FAILED"); cb?.invoke(false) }
                    }
                })
            sc.sessionParameters = req(d).build()
            d.createCaptureSession(sc)
        } catch (e: Exception) {
            if (s.physId != null) { log("physical lens ${s.physId} error: ${e.message}; falling back"); s.physId = null; startSession(cb) }
            else { log("session: ${e.message}"); cb?.invoke(false) }
        }
    }

    private fun oc(sf: Surface) = OutputConfiguration(sf).also { o -> s.physId?.let { o.setPhysicalCameraId(it) } }

    private fun safeEquiv(id: String) = try { equiv(id) } catch (e: Exception) { 0f }

    private fun req(d: CameraDevice, still: Boolean = false): CR.Builder {
        val b = d.createCaptureRequest(when {
            still -> CameraDevice.TEMPLATE_STILL_CAPTURE
            s.video -> CameraDevice.TEMPLATE_RECORD
            else -> CameraDevice.TEMPLATE_PREVIEW
        })
        fill(b); return b
    }

    private fun refresh() {
        val d = dev ?: return
        val x = ss ?: return
        try {
            val b = req(d)
            prev?.let { b.addTarget(it) }
            if (s.video) rec?.surface?.let { b.addTarget(it) }
            x.setRepeatingRequest(b.build(), diagCb, h)
        } catch (e: Exception) { log("refresh: ${e.message}") }
    }

    private fun fill(b: CR.Builder) {
        val c = ch ?: return
        val vs = c.get(CC.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
        val os = c.get(CC.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        // EIS: always ON (when the camera lists it). OIS: always OFF.
        if (vs?.contains(CR.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true) b.set(CR.CONTROL_VIDEO_STABILIZATION_MODE, CR.CONTROL_VIDEO_STABILIZATION_MODE_ON)
        if (os?.contains(CR.LENS_OPTICAL_STABILIZATION_MODE_OFF) == true) b.set(CR.LENS_OPTICAL_STABILIZATION_MODE, CR.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        if (s.nr >= 0) b.set(CR.NOISE_REDUCTION_MODE, s.nr)

        if (s.manualAe) {
            b.set(CR.CONTROL_AE_MODE, CR.CONTROL_AE_MODE_OFF)
            val ir = c.get(CC.SENSOR_INFO_SENSITIVITY_RANGE)
            val er = c.get(CC.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            b.set(CR.SENSOR_SENSITIVITY, ir?.let { s.iso.coerceIn(it.lower, it.upper) } ?: s.iso)
            b.set(CR.SENSOR_EXPOSURE_TIME, er?.let { s.expNs.coerceIn(it.lower, it.upper) } ?: s.expNs)
        } else {
            b.set(CR.CONTROL_AE_MODE, CR.CONTROL_AE_MODE_ON)
            b.set(CR.CONTROL_AE_EXPOSURE_COMPENSATION, c.get(CC.CONTROL_AE_COMPENSATION_RANGE)?.let { s.ev.coerceIn(it.lower, it.upper) } ?: 0)
            if (s.video) {
                val ranges: Array<Range<Int>>? = c.get(CC.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                if (ranges != null && ranges.any { it.lower == s.fps && it.upper == s.fps }) {
                    b.set(CR.CONTROL_AE_TARGET_FPS_RANGE, Range<Int>(s.fps, s.fps))
                }
            }
        }
        if (s.manualAf) {
            b.set(CR.CONTROL_AF_MODE, CR.CONTROL_AF_MODE_OFF)
            b.set(CR.LENS_FOCUS_DISTANCE, s.focus * (c.get(CC.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f))
        } else {
            b.set(CR.CONTROL_AF_MODE, if (s.video) CR.CONTROL_AF_MODE_CONTINUOUS_VIDEO else CR.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }
        b.set(CR.CONTROL_AWB_MODE, s.awb)
        zoom(b, c, s.zoom)
        applyExtra(b)
        vendor(b)
    }

    private fun zoom(b: CR.Builder, c: CC, z: Float) {
        val zr = c.get(CC.CONTROL_ZOOM_RATIO_RANGE)
        if (zr != null) b.set(CR.CONTROL_ZOOM_RATIO, z.coerceIn(zr.lower, zr.upper))
        else {
            val a = c.get(CC.SENSOR_INFO_ACTIVE_ARRAY_SIZE)!!
            val w = (a.width() / z).toInt(); val hh = (a.height() / z).toInt()
            b.set(CR.SCALER_CROP_REGION, Rect(a.centerX() - w / 2, a.centerY() - hh / 2, a.centerX() + w / 2, a.centerY() + hh / 2))
        }
    }

    // ---------- always-on vendor keys (name=value), type auto-detected ----------
    @Volatile var extraKeys: List<Pair<String, String>> = emptyList()
    private val keyIdx = HashMap<String, Int>()
    private val warned = HashSet<String>()

    private fun warnOnce(k: String, m: String) { if (warned.add(k)) log(m) }

    private fun applyExtra(b: CR.Builder) {
        val c = ch ?: return
        val avail = c.availableCaptureRequestKeys.map { it.name }.toSet()
        for ((name, v) in extraKeys) {
            if (name == "com.mediatek.eisfeature.previeweis" && (!s.video || !s.previewEis)) continue
            val wk = "${s.camId}/$name"
            if (name !in avail) { warnOnce(wk, "key $name is not a request key on cam ${s.camId} (skipped)"); continue }
            if (!setAuto(b, name, v)) warnOnce(wk, "key $name: could not set '$v' (type mismatch?)")
        }
    }

    private fun setAuto(b: CR.Builder, name: String, v: String): Boolean {
        val t = v.trim()
        val d = t.toDoubleOrNull() ?: t.removePrefix("0x").toLongOrNull(16)?.toDouble() ?: return false
        val tries = listOf<() -> Unit>(
            { b.set(CR.Key(name, Int::class.javaObjectType), d.toInt()) },
            { b.set(CR.Key(name, Byte::class.javaObjectType), d.toInt().toByte()) },
            { b.set(CR.Key(name, Float::class.javaObjectType), d.toFloat()) },
            { b.set(CR.Key(name, IntArray::class.java), intArrayOf(d.toInt())) },
            { b.set(CR.Key(name, ByteArray::class.java), byteArrayOf(d.toInt().toByte())) },
            { b.set(CR.Key(name, FloatArray::class.java), floatArrayOf(d.toFloat())) }
        )
        val ck = "${s.camId}/$name"
        keyIdx[ck]?.let { i -> try { tries[i](); return true } catch (_: Exception) {} }
        for ((i, tr) in tries.withIndex()) {
            try {
                tr(); keyIdx[ck] = i
                warnOnce("t/$ck", "key ${name.substringAfterLast('.')} accepted as ${listOf("int", "byte", "float", "int[]", "byte[]", "float[]")[i]} = $v")
                if ((i == 0 || i == 1 || i == 3 || i == 4) && d != d.toInt().toDouble())
                    warnOnce("tr/$ck", "key ${name.substringAfterLast('.')} is integer-typed: '$v' truncated to ${d.toInt()}")
                return true
            } catch (_: Exception) {}
        }
        return false
    }

    // ---------- EIS session ID via vendor tag ----------
    private fun parseId(x: String): Long {
        val t = x.trim()
        return if (t.startsWith("0x", true)) t.substring(2).toLong(16) else if (s.hex) t.toLong(16) else t.toLong()
    }

    private fun vendor(b: CR.Builder) {
        val id = s.eisId ?: return
        if (s.tag.isBlank()) return
        try {
            val v = parseId(id)
            when (s.tagType) {
                "int" -> b.set(CR.Key(s.tag, Int::class.javaObjectType), v.toInt())
                "byte" -> b.set(CR.Key(s.tag, Byte::class.javaObjectType), v.toByte())
                "int[]" -> b.set(CR.Key(s.tag, IntArray::class.java), intArrayOf(v.toInt()))
            }
        } catch (e: Exception) { log("vendor tag '${s.tag}' / $id: ${e.message}") }
    }

    fun note(id: String, txt: String) {
        log("EIS $id: $txt")
        val line = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date()) +
            " cam=${s.camId} tag=${s.tag} type=${s.tagType} id=$id $txt"
        val old = prefs.getString("eislog", "")!!.lines().filter { it.isNotBlank() }.takeLast(150)
        prefs.edit().putString("eislog", (old + line).joinToString("\n")).apply()
    }

    fun probe(ids: List<String?>, clips: Boolean, done: () -> Unit) = h.post {
        val q = ArrayDeque(ids.indices.toList())
        fun next() {
            val idx = q.removeFirstOrNull() ?: run { ui.post { done() }; return }
            val id = ids[idx]
            val label = id ?: "auto"
            s.eisId = id
            startSession { ok ->
                if (!ok) { note(label, "session FAILED"); next() }
                else {
                    note(label, "session ok" + if (clips && s.video) " (clip ${recFile?.name})" else "")
                    if (clips && s.video) {
                        toggleRecord()
                        h.postDelayed({ toggleRecord(); h.postDelayed({ next() }, 2500) }, 4000)
                    } else h.postDelayed({ next() }, 1500)
                }
            }
        }
        next()
    }

    // ---------- Steady Pro: ultrawide + 2K 60fps ----------
    var onSteady: ((Int, Boolean) -> Unit)? = null
    var onSaved: ((android.net.Uri, String) -> Unit)? = null

    fun applySteady() = h.post {
        val l = lenses.firstOrNull { it.ratio == 0.6f }
        if (l == null) { log("Steady Pro: no ultrawide (0.6x) lens found"); return@post }
        if (recording) { log("Steady Pro: stop recording first"); return@post }
        // 1) choose the physical lens: manual ID first, else the widest physical lens of the logical camera
        s.physId = null
        if (s.lockPhys) {
            val phys = try { cc(l.id).physicalCameraIds.toList() } catch (e: Exception) { emptyList() }
            val manual = s.steadyPhys.trim()
            if (manual.isNotEmpty() && manual !in phys) log("Steady Pro: '$manual' is not a physical lens of cam ${l.id} $phys, auto-detecting")
            val chosen = if (manual.isNotEmpty() && manual in phys) manual
                else phys.filter { safeEquiv(it) > 0f }.minByOrNull { safeEquiv(it) }
            if (chosen != null) { s.physId = chosen; log("Steady Pro: locking physical lens $chosen (physical IDs $phys)") }
            else log("Steady Pro: could not read physical lenses, using logical zoom")
        }
        // 2) size/fps limits come from the physical lens when we use one
        val chars = s.physId?.let { try { cc(it) } catch (e: Exception) { null } } ?: cc(l.id)
        val map = chars.get(CC.SCALER_STREAM_CONFIGURATION_MAP)!!
        val avail = map.getOutputSizes(MediaRecorder::class.java)
        if (avail?.any { it.width == 1920 && it.height == 1080 } != true) { log("Steady Pro: 1080p not offered on this lens"); return@post }
        s.video = true; s.vw = 1920; s.vh = 1080; s.fps = 30; s.mbps = 50
        log("Steady Pro: 1920x1080 @30fps on ${if (s.physId != null) "physical " + s.physId else "cam " + l.id}")
        ui.post { onSteady?.invoke(30, false) }
        if (l.id == s.camId) { zoomTo(l.zoom); startSession() } else selectLens(l, true)
    }

    // ---------- zoom / lens ----------
    fun zoomTo(z: Float, ms: Long = 350) = h.post {
        val from = s.zoom; val t0 = SystemClock.uptimeMillis()
        h.post(object : Runnable {
            override fun run() {
                val f = ((SystemClock.uptimeMillis() - t0) / ms.toFloat()).coerceIn(0f, 1f)
                s.zoom = from + (z - from) * (f * f * (3 - 2 * f))
                refresh()
                if (f < 1f) h.postDelayed(this, 33)
            }
        })
    }

    fun selectLens(l: Lens, keepPhys: Boolean = false) {
        if (l.id == s.camId) {
            if (!keepPhys && s.physId != null) h.post { s.physId = null; startSession() }
            zoomTo(l.zoom); return
        }
        if (recording) { log("stop recording before switching physical camera"); return }
        if (!keepPhys) s.physId = null
        ui.post {
            tv.animate().alpha(0f).setDuration(150).withEndAction {
                h.post {
                    s.zoom = l.zoom
                    open(l.id) { ui.post { tv.animate().alpha(1f).setDuration(200).start() } }
                }
            }.start()
        }
    }

    // ---------- photo ----------
    @Suppress("DEPRECATION")
    private fun rot(): Int {
        val so = ch!!.get(CC.SENSOR_ORIENTATION)!!
        val deg = when (act.windowManager.defaultDisplay.rotation) {
            Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0
        }
        return (so - deg + 360) % 360
    }

    @SuppressLint("MissingPermission")
    private fun lastLoc() = try {
        val lm = act.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
    } catch (e: Exception) { null }

    fun shoot(n: Int) = h.post {
        val d = dev ?: return@post
        val x = ss ?: return@post
        try {
            val b = req(d, true)
            b.addTarget(jpg!!.surface); rawR?.let { b.addTarget(it.surface) }
            b.set(CR.JPEG_ORIENTATION, rot())
            if (s.sound) MediaActionSound().play(MediaActionSound.SHUTTER_CLICK)
            x.captureBurst(List(n) { b.build() }, stillCb, h)
        } catch (e: Exception) { log("shoot: ${e.message} (photo mode only)") }
    }

    private fun publish(f: File, mime: String) {
        if (Build.VERSION.SDK_INT < 29) { log("saved ${f.name} (app folder only on Android 9)"); return }
        try {
            val video = mime.startsWith("video")
            val col = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, (if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/EisCam")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val r = act.contentResolver
            val uri = r.insert(col, v) ?: throw Exception("insert failed")
            r.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
            v.clear(); v.put(MediaStore.MediaColumns.IS_PENDING, 0); r.update(uri, v, null, null)
            f.delete()
            log("gallery: ${f.name}")
            ui.post { onSaved?.invoke(uri, mime) }
        } catch (e: Exception) { log("gallery save failed (${f.name}): ${e.message}") }
    }

    private fun dms(v: Double): String {
        val a = abs(v); val d = a.toInt(); val mf = (a - d) * 60; val m = mf.toInt(); val sec = (mf - m) * 60
        return "$d/1,$m/1,${(sec * 1000).toInt()}/1000"
    }

    private fun saveJpeg(r: ImageReader) {
        val img = r.acquireNextImage() ?: return
        val buf = img.planes[0].buffer
        val bytes = ByteArray(buf.remaining()); buf.get(bytes); img.close()
        val f = File(dir, "IMG_${now()}${tagSuffix()}.jpg"); f.writeBytes(bytes)
        if (s.geo) lastLoc()?.let {
            try {
                val ex = ExifInterface(f.path)
                ex.setAttribute(ExifInterface.TAG_GPS_LATITUDE, dms(it.latitude))
                ex.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, if (it.latitude >= 0) "N" else "S")
                ex.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, dms(it.longitude))
                ex.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, if (it.longitude >= 0) "E" else "W")
                ex.saveAttributes()
            } catch (_: Exception) {}
        }
        publish(f, "image/jpeg")
    }

    private fun pairDng() {
        while (rawImgs.isNotEmpty() && rawRes.isNotEmpty()) {
            val img = rawImgs.removeFirst(); val res = rawRes.removeFirst()
            try {
                val f = File(dir, "RAW_${now()}.dng")
                val dc = DngCreator(ch!!, res)
                f.outputStream().use { dc.writeImage(it, img) }
                dc.close(); publish(f, "image/x-adobe-dng")
            } catch (e: Exception) { log("dng: ${e.message}") } finally { img.close() }
        }
    }

    // ---------- video ----------
    private fun prepareRecorder() {
        try { rec?.release() } catch (_: Exception) {}
        val f = File(dir, "VID_${now()}${tagSuffix()}${if (s.previewEis) "_previewEis" else ""}.mp4"); recFile = f
        rec = MediaRecorder().apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setVideoSource(MediaRecorder.VideoSource.SURFACE)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setOutputFile(f.path)
            setVideoEncodingBitRate(s.mbps * 1_000_000)
            setVideoFrameRate(s.fps)
            setVideoSize(s.vw, s.vh)
            setVideoEncoder(if (s.hevc) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setOrientationHint(rot())
            if (s.geo) lastLoc()?.let { setLocation(it.latitude.toFloat(), it.longitude.toFloat()) }
            prepare()
        }
    }

    fun toggleRecord() {
        val r = rec ?: return
        if (!recording) {
            try { r.start(); recording = true; log("REC ${recFile?.name}") } catch (e: Exception) { log("rec start: ${e.message}") }
        } else {
            recording = false
            val f = recFile
            var ok = false
            try { ss?.stopRepeating(); ss?.abortCaptures(); r.stop(); ok = true } catch (e: Exception) { log("rec stop: ${e.message}") }
            if (ok && f != null) publish(f, "video/mp4")
            startSession()
        }
    }

    fun toggleRecordAsync() = h.post { toggleRecord() }
}
