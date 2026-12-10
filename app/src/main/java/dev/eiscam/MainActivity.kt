package dev.eiscam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.*
import android.widget.*
import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.pow

class MainActivity : Activity() {
    private lateinit var cam: Cam
    private lateinit var tv: AspectTextureView
    private lateinit var ov: Overlay
    private lateinit var status: TextView
    private lateinit var shutter: Button
    private lateinit var bar: LinearLayout
    private lateinit var cur: LinearLayout
    private lateinit var pages: List<LinearLayout>
    private lateinit var sizeSpin: Spinner
    private lateinit var nrSpin: Spinner
    private lateinit var modeSpin: Spinner
    private lateinit var fpsSpin: Spinner
    private lateinit var mbpsSpin: Spinner
    private lateinit var idSpin: Spinner
    private lateinit var presetSpin: Spinner
    private lateinit var tagE: EditText
    private lateinit var idsE: EditText
    private lateinit var nameE: EditText
    private lateinit var extraE: EditText
    private lateinit var steadyE: EditText
    private lateinit var clipChk: CheckBox
    private val ui = Handler(Looper.getMainLooper())
    private val lines = ArrayDeque<String>()
    private val lensBtns = HashMap<Float, Button>()
    private val prefs by lazy { getSharedPreferences("eiscam", 0) }
    private var permOk = false; private var surfOk = false; private var started = false
    private var timerIdx = 0; private var burstIdx = 0
    private var nrList = listOf<Int>(); private var sizeList = listOf<android.util.Size>()
    private var sizeLabels = listOf<String>()
    private val builtIn = listOf("Std (0x0)" to "0x0", "0x8354 (Tran)" to "0x8354", "0x8004" to "0x8004",
        "0x8021" to "0x8021", "0x8008" to "0x8008", "0x8028" to "0x8028", "0x800B" to "0x800B")
    private var idItems: List<Pair<String, String?>> = listOf("Auto" to null)

    // ---------- small UI helpers ----------
    private fun btn(t: String, f: () -> Unit) = Button(this).apply {
        text = t; textSize = 11f; isAllCaps = false; minHeight = 0; minimumHeight = 0
        setOnClickListener { f() }
    }
    private fun chk(t: String, init: Boolean = false, f: (Boolean) -> Unit) = CheckBox(this).apply {
        text = t; textSize = 12f; isChecked = init; setOnCheckedChangeListener { _, b -> f(b) }
    }
    private fun spin(items: List<String>, sel: Int = 0, f: (Int) -> Unit) = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
        setSelection(sel, false)
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, i: Int, id: Long) { f(i) }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }
    private fun setItems(sp: Spinner, items: List<String>) {
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)
    }
    private fun seek(label: String, max: Int, init: Int, show: (Int) -> String, f: (Int) -> Unit): View {
        val t = TextView(this).apply { textSize = 12f; text = label + " " + show(init) }
        val sb = SeekBar(this).apply {
            this.max = max; progress = init
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { t.text = label + " " + show(p); if (u) f(p) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        return LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(t); addView(sb) }
    }
    private fun row(vararg v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        v.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
    }
    private fun head(t: String) = TextView(this).apply { text = "— $t"; textSize = 11f; setTextColor(Color.CYAN); setPadding(0, 14, 0, 2) }
    private fun add(v: View) { cur.addView(v) }
    private fun log(m: String) = ui.post {
        lines.addLast(m); while (lines.size > 6) lines.removeFirst()
        status.text = lines.joinToString("\n")
    }
    private fun dialog(title: String, body: String) {
        val t = TextView(this).apply { text = body; textSize = 10f; typeface = android.graphics.Typeface.MONOSPACE; setPadding(24, 12, 24, 12); setTextIsSelectable(true) }
        AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply { addView(t) }).setPositiveButton("OK", null).show()
    }

    // ---------- EIS helpers ----------
    private fun ids() = idsE.text.toString().split(",").map { it.trim() }.filter { it.isNotEmpty() }
    private val defaultKeys = """com.mediatek.eisfeature.eismode=1
com.mediatek.eisfeature.previeweis=1
com.xiaomi.capabilities.videoStabilization.previewSupported=1
com.xiaomi.capabilities.videoStabilization.quality=1
com.xiaomi.capabilities.videoStabilization.endOfStreamType=1
com.xiaomi.capabilities.videoStabilization.dynamicFpsSupported=1
com.xiaomi.capabilities.videoStabilization.isZoomEISPipSupported=1
xiaomi.electronic.image.stabilization.crop.factor="""
    private fun syncEis() { cam.s.tag = tagE.text.toString().trim() }
    private fun syncExtra() {
        cam.extraKeys = extraE.text.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains("=") }
            .map { it.substringBefore("=").trim() to it.substringAfter("=").trim() }
            .filter { it.second.isNotEmpty() }
    }
    private fun reloadIds() {
        idItems = listOf<Pair<String, String?>>("Auto" to null) + builtIn.map { Pair(it.first, it.second as String?) } +
            ids().map { Pair("Custom $it", it as String?) }
        setItems(idSpin, idItems.map { it.first })
    }
    private fun presets() = JSONObject(prefs.getString("presets", "{}")!!)
    private fun reloadPresets() = setItems(presetSpin, presets().keys().asSequence().toList())

    // ---------- shutter ----------
    private fun trigger() {
        if (cam.s.video) {
            cam.toggleRecordAsync()
            ui.postDelayed({ shutter.text = if (cam.recording) "■ STOP" else "● REC" }, 400)
        } else {
            val t = intArrayOf(0, 3, 10)[timerIdx]
            fun go(left: Int) {
                if (left > 0) { log("T-$left"); ui.postDelayed({ go(left - 1) }, 1000) }
                else cam.shoot(intArrayOf(1, 5, 10)[burstIdx])
            }
            go(t)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) { trigger(); return true }
        return super.onKeyDown(keyCode, event)
    }

    // ---------- build UI ----------
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        tv = AspectTextureView(this); ov = Overlay(this)
        status = TextView(this).apply { textSize = 10f; setTextColor(Color.WHITE); setShadowLayer(3f, 1f, 1f, Color.BLACK); setPadding(8, 8, 8, 8); typeface = android.graphics.Typeface.MONOSPACE }
        val left = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(tv, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            addView(ov, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        }
        tv.ar = 0.75f; ov.ar = 0.75f
        bar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pages = List(3) { LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(10, 6, 10, 20) } }
        pages.forEachIndexed { i, p -> p.visibility = if (i == 0) View.VISIBLE else View.GONE }
        val tabNames = listOf("Kamera", "EIS", "Manual")
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabNames.forEachIndexed { i, n ->
            tabs.addView(btn(n) { pages.forEachIndexed { j, p -> p.visibility = if (i == j) View.VISIBLE else View.GONE } },
                LinearLayout.LayoutParams(0, -2, 1f))
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; pages.forEach { addView(it) } }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#202020"))
            addView(left, LinearLayout.LayoutParams(-1, 0, 11f))
            addView(bar, LinearLayout.LayoutParams(-1, -2))
            addView(tabs, LinearLayout.LayoutParams(-1, -2))
            addView(ScrollView(this@MainActivity).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 9f))
        })
        cam = Cam(this, tv) { log(it) }
        cam.onSize = { w, h ->
            @Suppress("DEPRECATION")
            val rot = windowManager.defaultDisplay.rotation
            val ar = if (rot == Surface.ROTATION_0 || rot == Surface.ROTATION_180) h / w.toFloat() else w / h.toFloat()
            tv.ar = ar; ov.ar = ar; tv.requestLayout(); ov.requestLayout()
        }
        cam.onLenses = { onLensesReady() }
        cam.onSteady = { fps, is2k ->
            fpsSpin.setSelection(if (fps == 60) 2 else 1, false)
            mbpsSpin.setSelection(2, false)
            val idx = sizeList.indexOfFirst { it.height == (if (is2k) 1440 else 1080) }
            if (idx >= 0) sizeSpin.setSelection(idx, false)
            shutter.text = "● REC"
        }
        buildPanel()
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { surfOk = true; maybeStart() }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { surfOk = false; return true }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        val need = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) permOk = true
        else requestPermissions(need, 1)
        startSensors(); startHist()
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        permOk = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        maybeStart()
    }

    private fun maybeStart() { if (permOk && surfOk && !started) { started = true; syncEis(); syncExtra(); cam.start() } }
    override fun onResume() { super.onResume(); if (tv.isAvailable) { surfOk = true; maybeStart() } }
    override fun onPause() {
        super.onPause(); cam.close(); started = false
        prefs.edit().putString("tag", tagE.text.toString()).putString("ids", idsE.text.toString()).putString("extra", extraE.text.toString()).putString("steadyPhys", steadyE.text.toString()).apply()
    }

    private fun onLensesReady() {
        lensBtns.forEach { (r, bt) -> bt.isEnabled = cam.lenses.any { it.ratio == r } }
        val id = (cam.lenses.firstOrNull { it.ratio == 1f } ?: cam.lenses.firstOrNull())?.id ?: return
        val all = cam.videoSizes(id)
        val tiers = listOf("720p" to (1280 to 720), "1080p" to (1920 to 1080), "2K" to (2560 to 1440), "4K" to (3840 to 2160))
        val picked = tiers.filter { t -> all.any { it.width == t.second.first && it.height == t.second.second } }
        sizeList = picked.map { android.util.Size(it.second.first, it.second.second) }
        sizeLabels = picked.map { it.first }
        if (sizeList.isEmpty()) { sizeList = all.take(4); sizeLabels = sizeList.map { "${it.width}x${it.height}" } }
        setItems(sizeSpin, sizeLabels)
        val i = sizeList.indexOfFirst { it.width == 1920 && it.height == 1080 }.coerceAtLeast(0)
        sizeSpin.setSelection(i, false)
        sizeList.getOrNull(i)?.let { cam.s.vw = it.width; cam.s.vh = it.height }
        nrList = cam.nrModes(id)
        val names = arrayOf("OFF", "FAST", "HQ", "MINIMAL", "ZSL")
        setItems(nrSpin, listOf("default") + nrList.map { names.getOrElse(it) { "mode$it" } })
    }

    private fun buildPanel() {
        val s = cam.s
        // ---- fixed bar: lens + mode + shutter ----
        shutter = btn("● SHOOT") { trigger() }.apply { textSize = 15f }
        val lr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (r in listOf(0.6f, 1f, 2f, 4f)) {
            val bt = btn(if (r < 1f) ".6x" else "${r.toInt()}x") { cam.lenses.firstOrNull { it.ratio == r }?.let { cam.selectLens(it) } }
            bt.isEnabled = false; lensBtns[r] = bt
            lr.addView(bt, LinearLayout.LayoutParams(0, -2, 1f))
        }
        bar.addView(lr)
        modeSpin = spin(listOf("Photo", "Video", "Steady Pro")) { i ->
            if (i == 2) { s.steadyPhys = steadyE.text.toString().trim(); cam.applySteady() }
            else { s.physId = null; s.video = i == 1; shutter.text = if (s.video) "● REC" else "● SHOOT"; cam.restart() }
        }
        bar.addView(row(modeSpin, shutter))

        // ================= tab 1: Kamera =================
        cur = pages[0]
        add(head("stabilization / noise"))
        add(TextView(this).apply { text = "EIS always ON · OIS always OFF (forced)"; textSize = 12f; setTextColor(Color.GREEN) })
        nrSpin = spin(listOf("default")) { i -> s.nr = if (i == 0) -1 else nrList.getOrElse(i - 1) { -1 }; cam.update() }
        add(nrSpin)

        add(head("video"))
        sizeSpin = spin(listOf("-")) { i -> sizeList.getOrNull(i)?.let { s.vw = it.width; s.vh = it.height; if (s.video) cam.restart() } }
        add(sizeSpin)
        fpsSpin = spin(listOf("24 fps", "30 fps", "60 fps"), 1) { s.fps = intArrayOf(24, 30, 60)[it]; if (s.video) cam.restart() }
        add(row(fpsSpin, spin(listOf("H.264", "HEVC")) { s.hevc = it == 1; if (s.video) cam.restart() }))
        mbpsSpin = spin(listOf("8 Mbps", "20 Mbps", "50 Mbps", "100 Mbps"), 1) { s.mbps = intArrayOf(8, 20, 50, 100)[it]; if (s.video) cam.restart() }
        add(mbpsSpin)

        add(chk("Steady Pro: lock physical lens", true) { s.lockPhys = it })
        steadyE = EditText(this).apply { hint = "Steady Pro physical lens ID (e.g. 3)"; textSize = 12f; setSingleLine(); setText(prefs.getString("steadyPhys", "3")) }
        add(steadyE)
        add(head("photo / misc"))
        add(chk("RAW (DNG) + JPEG") { s.raw = it; if (!s.video) cam.restart() })
        add(row(spin(listOf("no timer", "3 s", "10 s")) { timerIdx = it }, spin(listOf("single", "burst 5", "burst 10")) { burstIdx = it }))
        add(row(chk("grid") { ov.grid = it; ov.invalidate() }, chk("level") { ov.level = it; ov.invalidate() }, chk("hist") { ov.hist = it; ov.invalidate() }))
        add(row(chk("shutter sound") { s.sound = it }, chk("geotag") { s.geo = it }))

        add(head("tools"))
        add(row(btn("Device info") { dialog("Cameras", cam.info()) },
            btn("EIS log") { dialog("EIS log (media: Pictures/EisCam, Movies/EisCam)", prefs.getString("eislog", "(empty)")!!) }))

        // ================= tab 2: EIS =================
        cur = pages[1]
        add(head("EIS session ID (vendor tag)"))
        tagE = EditText(this).apply { hint = "vendor tag name"; textSize = 12f; setSingleLine(); setText(prefs.getString("tag", "")) }
        add(tagE)
        add(row(spin(listOf("int", "byte", "int[]")) { s.tagType = listOf("int", "byte", "int[]")[it] },
            chk("hex", true) { s.hex = it }))
        idsE = EditText(this).apply { hint = "Custom IDs, comma separated (e.g. 0x1A, FF)"; textSize = 12f; minLines = 2; setText(prefs.getString("ids", "")) }
        add(idsE)
        idSpin = spin(listOf("Auto")) { i ->
            syncEis(); s.eisId = idItems.getOrNull(i)?.second; cam.restart()
        }
        add(row(btn("Update list") { reloadIds() }, idSpin))
        reloadIds()
        clipChk = chk("record 4s clip per ID (Video mode)", false) {}
        add(clipChk)
        add(row(btn("Test all IDs") {
            syncEis()
            if (tagE.text.isBlank()) { log("enter vendor tag name first"); return@btn }
            val list = listOf<String?>(null) + builtIn.map { it.second as String? } + ids()
            cam.probe(list, clipChk.isChecked) { log("probe finished") }
        }, btn("Apply tag") { syncEis(); cam.restart() }))
        add(row(btn("Mark ✓ stable") { cam.note(cam.s.eisId ?: "auto", "STABLE") }, btn("Mark ✗ not") { cam.note(cam.s.eisId ?: "auto", "NOT stable") }))

        add(head("always-on vendor keys (name=value, empty value = skipped)"))
        extraE = EditText(this).apply { textSize = 10f; minLines = 6; setText(prefs.getString("extra", defaultKeys)) }
        add(extraE)
        add(btn("Apply keys") { syncExtra(); cam.restart() })
        add(seek("EIS crop factor", 60, 0, { if (it == 0) "off" else String.format(java.util.Locale.US, "%.2f", 1f + it / 100f) }) { p ->
            val key = "xiaomi.electronic.image.stabilization.crop.factor"
            val v = if (p == 0) "" else String.format(java.util.Locale.US, "%.2f", 1f + p / 100f)
            val ls = extraE.text.lines().toMutableList()
            val i = ls.indexOfFirst { it.trim().startsWith(key) }
            if (i >= 0) ls[i] = "$key=$v" else ls.add("$key=$v")
            extraE.setText(ls.joinToString("\n")); syncExtra(); cam.update()
        })

        add(head("presets"))
        nameE = EditText(this).apply { hint = "preset name (e.g. brand)"; textSize = 12f; setSingleLine() }
        add(nameE)
        presetSpin = Spinner(this)
        reloadPresets(); add(presetSpin)
        add(row(btn("Save") {
            val n = nameE.text.toString().trim(); if (n.isEmpty()) return@btn
            val p = presets().put(n, JSONObject().put("tag", tagE.text.toString()).put("type", s.tagType).put("hex", s.hex).put("ids", idsE.text.toString()))
            prefs.edit().putString("presets", p.toString()).apply(); reloadPresets()
        }, btn("Load") {
            val n = presetSpin.selectedItem?.toString() ?: return@btn
            val o = presets().optJSONObject(n) ?: return@btn
            tagE.setText(o.optString("tag")); idsE.setText(o.optString("ids")); s.tagType = o.optString("type", "int"); s.hex = o.optBoolean("hex", true)
            reloadIds()
        }))
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        add(row(btn("Export→clip") { cm.setPrimaryClip(ClipData.newPlainText("presets", presets().toString())); log("presets copied") },
            btn("Import←clip") {
                try {
                    val t = cm.primaryClip?.getItemAt(0)?.text?.toString() ?: return@btn
                    val inc = JSONObject(t); val all = presets()
                    inc.keys().forEach { all.put(it, inc.get(it)) }
                    prefs.edit().putString("presets", all.toString()).apply(); reloadPresets(); log("presets imported")
                } catch (e: Exception) { log("import failed: ${e.message}") }
            }))

        // ================= tab 3: Manual =================
        cur = pages[2]
        add(head("exposure"))
        add(chk("manual exposure") { s.manualAe = it; cam.update() })
        add(seek("ISO", 100, 10, { "${50 + it * 31}" }) { s.iso = 50 + it * 31; cam.update() })
        add(seek("shutter 1/", 100, 50, { "${(2 * 4000.0.pow(it / 100.0)).toInt()}" }) {
            s.expNs = (1e9 / (2 * 4000.0.pow(it / 100.0))).toLong(); cam.update()
        })
        add(seek("EV", 20, 10, { "${it - 10}" }) { s.ev = it - 10; cam.update() })
        add(head("focus / white balance"))
        add(chk("manual focus") { s.manualAf = it; cam.update() })
        add(seek("focus (0=far)", 100, 0, { "$it%" }) { s.focus = it / 100f; cam.update() })
        val awbNames = listOf("auto", "incandescent", "fluorescent", "daylight", "cloudy")
        val awbVals = listOf(CaptureRequest.CONTROL_AWB_MODE_AUTO, CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT,
            CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT, CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT, CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT)
        add(spin(awbNames) { s.awb = awbVals[it]; cam.update() })
    }

    // ---------- level + histogram ----------
    @Suppress("DEPRECATION")
    private fun startSensors() {
        val sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sm.registerListener(object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val x = e.values[0].toDouble(); val y = e.values[1].toDouble()
                val (right, up) = when (windowManager.defaultDisplay.rotation) {
                    Surface.ROTATION_90 -> Pair(-y, x); Surface.ROTATION_180 -> Pair(-x, -y)
                    Surface.ROTATION_270 -> Pair(y, -x); else -> Pair(x, y)
                }
                ov.angle = Math.toDegrees(atan2(right, up)).toFloat()
                if (ov.level) ov.invalidate()
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }, acc, SensorManager.SENSOR_DELAY_UI)
    }

    private fun startHist() {
        ui.postDelayed(object : Runnable {
            override fun run() {
                if (ov.hist && tv.isAvailable) {
                    val bm = tv.getBitmap(64, 36)
                    if (bm != null) {
                        val px = IntArray(64 * 36); bm.getPixels(px, 0, 64, 0, 0, 64, 36)
                        val bins = IntArray(32)
                        for (p in px) bins[((0.299 * Color.red(p) + 0.587 * Color.green(p) + 0.114 * Color.blue(p)).toInt() * 32 / 256).coerceIn(0, 31)]++
                        ov.bins = bins; ov.invalidate()
                    }
                }
                ui.postDelayed(this, 700)
            }
        }, 700)
    }
}
