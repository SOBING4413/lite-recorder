package com.lite.screenrecorder

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        const val ACTION_QUICK_START = "com.lite.screenrecorder.QUICK_START"
        private const val REQ_PERMISSIONS = 1
        private const val REQ_CAPTURE = 2
    }

    private lateinit var prefs: Prefs
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var tvState: TextView
    private lateinit var tvTimer: TextView
    private lateinit var tvSummary: TextView
    private lateinit var tvHint: TextView
    private lateinit var pbLevel: ProgressBar
    private lateinit var btnTypeScreen: TextView
    private lateinit var btnTypeAudio: TextView
    private lateinit var swInternal: Switch
    private lateinit var swMic: Switch
    private lateinit var btnRecord: FrameLayout
    private lateinit var btnPause: FrameLayout
    private lateinit var imgRecord: ImageView
    private lateinit var imgPause: ImageView

    private var loading = false

    private val ticker = object : Runnable {
        override fun run() {
            refreshUi()
            ui.postDelayed(this, 300)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        tvState = findViewById(R.id.tvState)
        tvTimer = findViewById(R.id.tvTimer)
        tvSummary = findViewById(R.id.tvSummary)
        tvHint = findViewById(R.id.tvHint)
        pbLevel = findViewById(R.id.pbLevel)
        btnTypeScreen = findViewById(R.id.btnTypeScreen)
        btnTypeAudio = findViewById(R.id.btnTypeAudio)
        swInternal = findViewById(R.id.swInternal)
        swMic = findViewById(R.id.swMic)
        btnRecord = findViewById(R.id.btnRecord)
        btnPause = findViewById(R.id.btnPause)
        imgRecord = findViewById(R.id.imgRecord)
        imgPause = findViewById(R.id.imgPause)

        findViewById<ImageButton>(R.id.btnLibrary).setOnClickListener {
            startActivity(Intent(this, LibraryActivity::class.java))
        }
        findViewById<ImageButton>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        btnTypeScreen.setOnClickListener { setType("screen") }
        btnTypeAudio.setOnClickListener { setType("audio") }
        swInternal.setOnCheckedChangeListener { _, _ -> if (!loading) writeSource() }
        swMic.setOnCheckedChangeListener { _, _ -> if (!loading) writeSource() }

        btnRecord.setOnClickListener {
            if (RecorderService.active) sendToService(RecorderService.ACTION_STOP) else beginStart()
        }
        btnPause.setOnClickListener { sendToService(RecorderService.ACTION_TOGGLE) }

        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        if (i?.action == ACTION_QUICK_START) {
            i.action = null
            if (!RecorderService.active) beginStart()
        }
    }

    override fun onResume() {
        super.onResume()
        loadFromPrefs()
        ui.post(ticker)
    }

    override fun onPause() {
        ui.removeCallbacks(ticker)
        super.onPause()
    }

    // ------------------------------------------------------------ tampilan

    private fun setType(t: String) {
        if (RecorderService.active) return
        prefs.putS(Prefs.TYPE, t)
        // Mode suara butuh minimal satu sumber suara.
        if (t == "audio" && prefs.s(Prefs.ASRC) == "none") prefs.putS(Prefs.ASRC, "internal")
        loadFromPrefs()
    }

    private fun writeSource() {
        val i = swInternal.isChecked
        val m = swMic.isChecked
        prefs.putS(Prefs.ASRC, if (i && m) "both" else if (i) "internal" else if (m) "mic" else "none")
        refreshUi()
    }

    private fun loadFromPrefs() {
        loading = true
        val src = prefs.s(Prefs.ASRC)
        swInternal.isChecked = src == "internal" || src == "both"
        swMic.isChecked = src == "mic" || src == "both"
        loading = false
        refreshUi()
    }

    private fun refreshUi() {
        val st = RecorderService.state
        val idle = st == RecorderService.IDLE
        val screen = prefs.s(Prefs.TYPE) == "screen"

        // Segmen jenis rekaman
        btnTypeScreen.setBackgroundResource(if (screen) R.drawable.bg_seg_on else R.drawable.bg_seg_off)
        btnTypeAudio.setBackgroundResource(if (!screen) R.drawable.bg_seg_on else R.drawable.bg_seg_off)
        btnTypeScreen.setTextColor(if (screen) 0xFFFFFFFF.toInt() else getColor(R.color.text))
        btnTypeAudio.setTextColor(if (!screen) 0xFFFFFFFF.toInt() else getColor(R.color.text))
        for (v in listOf<View>(btnTypeScreen, btnTypeAudio, swInternal, swMic)) v.isEnabled = idle
        btnTypeScreen.alpha = if (idle) 1f else 0.5f
        btnTypeAudio.alpha = if (idle) 1f else 0.5f

        // Status + timer
        tvState.text = when (st) {
            RecorderService.COUNTDOWN -> "BERSIAP…"
            RecorderService.RECORDING -> "● MEREKAM"
            RecorderService.PAUSED -> "DIJEDA"
            else -> "SIAP"
        }
        tvTimer.text = Util.fmtTime(RecorderService.elapsedMs())
        pbLevel.progress = if (st == RecorderService.RECORDING) RecorderService.level else 0

        // Tombol
        imgRecord.setImageResource(
            when {
                !idle -> R.drawable.ic_stop
                screen -> R.drawable.ic_record
                else -> R.drawable.ic_mic
            }
        )
        val rec = RecorderService.recording
        btnPause.visibility = if (rec) View.VISIBLE else View.INVISIBLE
        imgPause.setImageResource(if (st == RecorderService.PAUSED) R.drawable.ic_play else R.drawable.ic_pause)

        tvSummary.text = summary(screen)
        tvHint.text = if (!screen && prefs.s(Prefs.ASRC) == "none") {
            "Pilih minimal satu sumber suara untuk mode Hanya suara."
        } else {
            "Aplikasi yang memblokir perekaman (DRM seperti Netflix, panggilan telepon) tetap " +
                "terekam tanpa suara — itu aturan Android. Atur format, kualitas, hitung mundur, " +
                "kontrol melayang dan lainnya lewat ikon pengaturan."
        }
    }

    private fun summary(screen: Boolean): String {
        val src = Options.short(Options.asrc, prefs.s(Prefs.ASRC))
        return if (screen) {
            listOf(
                Options.short(Options.vcodec, prefs.s(Prefs.VCODEC)),
                Options.short(Options.res, prefs.s(Prefs.RES)),
                Options.short(Options.fps, prefs.s(Prefs.FPS)),
                src
            ).joinToString(" · ")
        } else {
            val fmt = prefs.s(Prefs.AFORMAT)
            val parts = mutableListOf(Options.short(Options.aformat, fmt))
            if (fmt != "wav") parts += "${prefs.s(Prefs.ABITRATE)} kbps"
            parts += src
            parts.joinToString(" · ")
        }
    }

    // ------------------------------------------------------------ memulai

    private fun beginStart() {
        val screen = prefs.s(Prefs.TYPE) == "screen"
        val src = prefs.s(Prefs.ASRC)
        if (!screen && src == "none") {
            Toast.makeText(this, "Pilih sumber suara dulu", Toast.LENGTH_SHORT).show()
            return
        }

        val need = ArrayList<String>()
        if (src != "none" && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            need += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            need += Manifest.permission.POST_NOTIFICATIONS
        }
        if (need.isEmpty()) proceed() else requestPermissions(need.toTypedArray(), REQ_PERMISSIONS)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMISSIONS) return

        val audioIdx = permissions.indexOf(Manifest.permission.RECORD_AUDIO)
        if (audioIdx >= 0 && grantResults[audioIdx] != PackageManager.PERMISSION_GRANTED) {
            if (prefs.s(Prefs.TYPE) == "audio") {
                Toast.makeText(this, "Izin mikrofon dibutuhkan untuk merekam suara", Toast.LENGTH_LONG).show()
                return
            }
            prefs.putS(Prefs.ASRC, "none")
            loadFromPrefs()
            Toast.makeText(this, "Izin audio ditolak, merekam tanpa suara", Toast.LENGTH_LONG).show()
        }
        proceed()
    }

    private fun proceed() {
        if (prefs.b(Prefs.OVERLAY) && !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Kontrol melayang tidak aktif: izin belum diberikan", Toast.LENGTH_LONG).show()
        }
        val cfg = ConfigBuilder.build(this)
        if (cfg.needsProjection) {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            @Suppress("DEPRECATION")
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE)
        } else {
            // Hanya mikrofon: tidak perlu izin rekam layar.
            launchService(0, null)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode == RESULT_OK && data != null) {
            launchService(resultCode, data)
        } else {
            Toast.makeText(this, "Izin merekam dibatalkan", Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchService(code: Int, data: Intent?) {
        val i = Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_START)
        if (data != null) {
            i.putExtra(RecorderService.EXTRA_CODE, code).putExtra(RecorderService.EXTRA_DATA, data)
        }
        startForegroundService(i)
        // Sembunyikan aplikasi supaya tidak ikut terekam (hanya mode layar).
        if (prefs.b(Prefs.HIDEAPP) && prefs.s(Prefs.TYPE) == "screen") moveTaskToBack(true)
    }

    private fun sendToService(action: String) {
        startService(Intent(this, RecorderService::class.java).setAction(action))
    }
}
