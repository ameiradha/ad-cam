package dev.eiscam

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.*
import android.widget.*
import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.pow

class MainActivity : Activity() {
    private var _eisBtnInstalled = false

    private fun installEisPresetButton() {
        if (_eisBtnInstalled) return
        try {
            val root = findViewById<android.view.ViewGroup>(android.R.id.content) ?: return
            val btn = android.widget.Button(this).apply {
                tag = "eisPresetBtn"
                text = "EIS ID"
                textSize = 12f
                setPadding(28, 20, 28, 20)
                setBackgroundColor(0xFF6750A4.toInt())
                setTextColor(0xFFFFFFFF.toInt())
                setOnClickListener { showEisPresetDialog() }
            }
            val lp = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.TOP or android.view.Gravity.END
            ).apply { setMargins(16, 120, 16, 16) }
            root.addView(btn, lp)
            _eisBtnInstalled = true
        } catch (e: Exception) {
            android.util.Log.e("EisPreset", "install gagal: " + e.message)
        }
    }

    private fun showEisPresetDialog() {
        val labels = mutableListOf<String>(); val items = mutableListOf<EisPresets.Preset?>()
        EisPresets.list.groupBy { it.category }.forEach { (cat, g) ->
            labels.add("--- " + cat + " ---"); items.add(null)
            g.forEach { labels.add(it.id + " · " + it.name + " · [" + it.processor + "]"); items.add(it) }
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Preset EIS ID (" + EisPresets.list.size + " pilihan)")
            .setItems(labels.toTypedArray()) { _, i ->
                items.getOrNull(i)?.let { p ->
                    try { cam.s.eisId = p.id } catch (_: Throwable) {}
                    try { prefs.edit().putString("eisId", p.id).apply() } catch (_: Throwable) {}
                    updateEisEditText(p.id)
                    android.widget.Toast.makeText(this,
                        "EIS " + p.id + " · " + p.name + " · " + p.processor,
                        android.widget.Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Tutup", null).show()
    }

    private fun updateEisEditText(newId: String): Boolean {
        val root = findViewById<android.view.ViewGroup>(android.R.id.content) ?: return false
        return walkForEisEdit(root, newId)
    }

    private fun walkForEisEdit(v: android.view.View?, newId: String): Boolean {
        if (v == null) return false
        if (v is android.widget.EditText) {
            val h = v.hint?.toString()?.lowercase() ?: ""
            val t = v.tag?.toString()?.lowercase() ?: ""
            if (h.contains("eis") || t.contains("eis")) { v.setText(newId); return true }
        }
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) if (walkForEisEdit(v.getChildAt(i), newId)) return true
        }
        return false
    }

        android.app.AlertDialog.Builder(this)
            .setTitle("Preset EIS ID (${EisPresets.list.size} pilihan)")
            .setItems(labels.toTypedArray()) { _, i ->
                items.getOrNull(i)?.let { p ->
                    cam.s.eisId = p.id
                    prefs.edit().putString("eisId", p.id).apply()
                    val upd = updateEisEditText(p.id)
                    android.widget.Toast.makeText(this,
                        "EIS ${p.id} · ${p.name}" + (if (!upd) " (medan EIS manual)" else ""),
                        android.widget.Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Tutup", null).show()
    }
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) if (walkForEisEdit(v.getChildAt(i), newId)) return true
        }
        return false
    }

    private lateinit var cam: Cam
    private lateinit var tv: AspectTextureView
    private lateinit var ov: Overlay
    private lateinit var shutter: ShutterView
    private lateinit var sheet: LinearLayout
    private lateinit var chip: TextView
    private lateinit var thumb: ImageView
    private lateinit var cur: LinearLayout
    private lateinit var pages: List<LinearLayout>
    private lateinit var sizeSpin: Spinner
    private lateinit var nrSpin: Spinner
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
    private val lensBtns = HashMap<Float, TextView>()
    private val modeViews = ArrayList<TextView>()
    private var mode = 0; private var recStart = 0L; private var sheetH = 0
    private var lastUri: Uri? = null; private var lastMime = ""
    private val prefs by lazy { getSharedPreferences("eiscam", 0) }
    private var permOk = false; private var surfOk = false; private var started = false
    private var timerIdx = 0; private var burstIdx = 0
    private var nrList = listOf<Int>(); private var sizeList = listOf<android.util.Size>()
    private var sizeLabels = listOf<String>()
    private val builtIn = listOf("Std (0x0)" to "0x0", "0x8354 (Tran)" to "0x8354", "0x8004" to "0x8004",
        "0x8021" to "0x8021", "0x8008" to "0x8008", "0x8028" to "0x8028", "0x800B" to "0x800B")
    private var idItems: List<Pair<String, String?>> = listOf("Auto" to null)

    // ---------- small UI helpers ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun rounded(c: Int, r: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(r).toFloat() }
    private fun btn(t: String, f: () -> Unit) = Button(this).apply {
        text = t; textSize = 12f; isAllCaps = false; minHeight = 0; minimumHeight = 0
        setTextColor(Color.WHITE); background = rounded(Color.parseColor("#3A3A3C"), 10)
        setPadding(dp(8), dp(9), dp(8), dp(9))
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
        v.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }) }
    }
    private fun head(t: String) = TextView(this).apply { text = "— $t"; textSize = 11f; setTextColor(Color.parseColor("#FFD60A")); setPadding(0, dp(14), 0, dp(4)) }
    private fun add(v: View) { cur.addView(v) }
    private fun log(m: String) = ui.post {
        lines.addLast(m); while (lines.size > 300) lines.removeFirst()
    }
    private fun showLog() {
        val body = lines.reversed().joinToString("\n")
        val tvLog = TextView(this).apply {
            text = if (body.isEmpty()) "(no messages)" else body
            textSize = 10f; typeface = Typeface.MONOSPACE; setPadding(dp(16), dp(8), dp(16), dp(8)); setTextIsSelectable(true)
        }
        AlertDialog.Builder(this).setTitle("Log").setView(ScrollView(this).apply { addView(tvLog) })
            .setPositiveButton("Close", null).setNeutralButton("Clear") { _, _ -> lines.clear() }.show()
    }
    private fun toggleSheet() {
        if (sheet.visibility == View.VISIBLE)
            sheet.animate().translationY(sheetH.toFloat()).setDuration(220).withEndAction { sheet.visibility = View.GONE }.start()
        else {
            sheet.translationY = sheetH.toFloat(); sheet.visibility = View.VISIBLE
            sheet.animate().translationY(0f).setDuration(220).start()
        }
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (sheet.visibility == View.VISIBLE) toggleSheet() else super.onBackPressed() }
    private fun highlightLens(sel: Float) {
        lensBtns.forEach { (r, v) ->
            val n = if (r < 1f) ".6" else "${r.toInt()}"
            v.text = if (r == sel) n + "x" else n
            v.setTextColor(if (r == sel) Color.parseColor("#FFD60A") else Color.WHITE)
            if (r == sel) v.background = rounded(Color.parseColor("#99000000"), 19) else v.setBackgroundColor(Color.TRANSPARENT)
        }
    }
    private fun paintModes() {
        modeViews.forEachIndexed { i, m -> m.setTextColor(if (i == mode) Color.parseColor("#FFD60A") else Color.parseColor("#C7C7CC")) }
    }
    private fun setMode(i: Int) {
        mode = i; paintModes()
        val s = cam.s
        if (i == 2) { s.steadyPhys = steadyE.text.toString().trim(); cam.applySteady(); highlightLens(0.6f) }
        else { s.physId = null; s.video = i == 1; shutter.video = s.video; shutter.recording = false; shutter.invalidate(); cam.restart() }
    }
    private fun openLast() {
        val u = lastUri ?: return
        try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, lastMime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        catch (e: Exception) { log("open gallery: ${e.message}") }
    }
    private fun startChip() {
        ui.postDelayed(object : Runnable {
            override fun run() {
                val s = cam.s
                if (shutter.recording != cam.recording) { shutter.recording = cam.recording; shutter.invalidate() }
                if (cam.recording) {
                    if (recStart == 0L) recStart = SystemClock.elapsedRealtime()
                    val sec = ((SystemClock.elapsedRealtime() - recStart) / 1000).toInt()
                    chip.text = String.format(java.util.Locale.US, "● %02d:%02d", sec / 60, sec % 60)
                    chip.background = rounded(Color.parseColor("#FF3B30"), 12)
                } else {
                    recStart = 0L
                    chip.text = if (s.video) "${s.vh}p · ${s.fps}" + (if (mode == 2) " · STEADY" else "")
                        else if (s.raw) "RAW + JPEG" else "JPEG"
                    chip.background = rounded(Color.parseColor("#2C2C2E"), 12)
                }
                ui.postDelayed(this, 500)
            }
        }, 500)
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
            ui.postDelayed({ shutter.recording = cam.recording; shutter.invalidate() }, 400)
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
        window.statusBarColor = Color.BLACK; window.navigationBarColor = Color.BLACK
        val yellow = Color.parseColor("#FFD60A")

        // preview + lens pills (iPhone style)
        val previewFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(tv, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            addView(ov, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        }
        tv.ar = 0.75f; ov.ar = 0.75f
        val lensRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            background = rounded(Color.parseColor("#55000000"), 24); setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        for (r in listOf(0.6f, 1f, 2f, 4f)) {
            val lv = TextView(this).apply {
                gravity = Gravity.CENTER; textSize = 12f; typeface = Typeface.DEFAULT_BOLD
                isEnabled = false; alpha = 0.4f
                setOnClickListener { cam.lenses.firstOrNull { it.ratio == r }?.let { cam.selectLens(it); highlightLens(r) } }
            }
            lensBtns[r] = lv
            lensRow.addView(lv, LinearLayout.LayoutParams(dp(38), dp(38)).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
        highlightLens(1f)
        previewFrame.addView(lensRow, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(12) })

        // top bar: log button + info chip
        chip = TextView(this).apply {
            gravity = Gravity.CENTER; textSize = 12f; setTextColor(Color.WHITE)
            setPadding(dp(12), dp(4), dp(12), dp(4)); background = rounded(Color.parseColor("#2C2C2E"), 12)
        }
        val logBtn = TextView(this).apply {
            text = "LOG"; textSize = 11f; setTextColor(Color.parseColor("#8E8E93")); gravity = Gravity.CENTER
            setPadding(dp(16), dp(8), dp(16), dp(8)); setOnClickListener { showLog() }
        }
        val topBar = FrameLayout(this).apply {
            addView(logBtn, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))
            addView(chip, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }

        // mode carousel
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        listOf("PHOTO", "VIDEO", "STEADY").forEachIndexed { i, n ->
            val m = TextView(this).apply {
                text = n; textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(14), dp(10), dp(14), dp(10)); setOnClickListener { setMode(i) }
            }
            modeViews.add(m); modeRow.addView(m)
        }
        paintModes()

        // bottom: thumbnail, shutter, settings
        shutter = ShutterView(this).apply { setOnClickListener { trigger() } }
        thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.parseColor("#2C2C2E"))
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(10).toFloat()) }
            }
            clipToOutline = true; setOnClickListener { openLast() }
        }
        val gear = TextView(this).apply {
            text = "⚙"; textSize = 22f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = rounded(Color.parseColor("#2C2C2E"), 26); setOnClickListener { toggleSheet() }
        }
        val bottom = FrameLayout(this).apply {
            addView(thumb, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = dp(32) })
            addView(shutter, FrameLayout.LayoutParams(dp(76), dp(76), Gravity.CENTER))
            addView(gear, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(32) })
        }

        // settings sheet (tabs: Kamera / EIS / Manual)
        sheetH = (resources.displayMetrics.heightPixels * 0.68f).toInt()
        pages = List(3) { LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(6), dp(14), dp(24)) } }
        val tabViews = ArrayList<TextView>()
        fun showTab(k: Int) {
            pages.forEachIndexed { j, p -> p.visibility = if (j == k) View.VISIBLE else View.GONE }
            tabViews.forEachIndexed { j, tvw -> tvw.setTextColor(if (j == k) yellow else Color.WHITE) }
        }
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Kamera", "EIS", "Manual").forEachIndexed { i, n ->
            val tb = TextView(this).apply { text = n; textSize = 14f; setPadding(dp(14), dp(14), dp(14), dp(14)); setOnClickListener { showTab(i) } }
            tabViews.add(tb); tabs.addView(tb)
        }
        showTab(0)
        val close = TextView(this).apply {
            text = "✕"; textSize = 18f; setTextColor(Color.WHITE); setPadding(dp(18), dp(12), dp(18), dp(12)); setOnClickListener { toggleSheet() }
        }
        val header = FrameLayout(this).apply {
            addView(tabs, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))
            addView(close, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; pages.forEach { addView(it) } }
        val r20 = dp(20).toFloat()
        sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(Color.parseColor("#1C1C1E")); cornerRadii = floatArrayOf(r20, r20, r20, r20, 0f, 0f, 0f, 0f) }
            addView(header, LinearLayout.LayoutParams(-1, -2))
            addView(ScrollView(this@MainActivity).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
            visibility = View.GONE
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK)
            addView(topBar, LinearLayout.LayoutParams(-1, dp(48)))
            addView(previewFrame, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(modeRow, LinearLayout.LayoutParams(-1, dp(44)))
            addView(bottom, LinearLayout.LayoutParams(-1, dp(100)))
        }
        setContentView(FrameLayout(this)
        installEisPresetButton().apply {
            setBackgroundColor(Color.BLACK)
            addView(col, FrameLayout.LayoutParams(-1, -1))
            addView(sheet, FrameLayout.LayoutParams(-1, sheetH, Gravity.BOTTOM))
        })
        cam = Cam(this, tv) { log(it) }
        cam.onSize = { w, h ->
            @Suppress("DEPRECATION")
            val rot = windowManager.defaultDisplay.rotation
            val ar = if (rot == Surface.ROTATION_0 || rot == Surface.ROTATION_180) h / w.toFloat() else w / h.toFloat()
            tv.ar = ar; ov.ar = ar; tv.requestLayout(); ov.requestLayout()
        }
        cam.onLenses = { onLensesReady() }
        cam.onSaved = { uri, mime ->
            lastUri = uri; lastMime = mime
            if (Build.VERSION.SDK_INT >= 29) {
                try { thumb.setImageBitmap(contentResolver.loadThumbnail(uri, android.util.Size(200, 200), null)) }
                catch (e: Exception) { log("thumbnail: ${e.message}") }
            }
        }
        cam.onSteady = { fps, is2k ->
            fpsSpin.setSelection(if (fps == 60) 2 else 1, false)
            mbpsSpin.setSelection(2, false)
            val idx = sizeList.indexOfFirst { it.height == (if (is2k) 1440 else 1080) }
            if (idx >= 0) sizeSpin.setSelection(idx, false)
            shutter.video = true; shutter.recording = false; shutter.invalidate()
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
        startSensors(); startHist(); startChip()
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
        lensBtns.forEach { (r, bt) -> bt.isEnabled = cam.lenses.any { it.ratio == r }; bt.alpha = if (bt.isEnabled) 1f else 0.4f }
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
