package com.lite.screenrecorder

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var list: LinearLayout

    private val videoRows = ArrayList<View>()
    private val audioOnlyRows = ArrayList<View>()
    private var overlaySwitch: Switch? = null
    private var permSub: TextView? = null

    private class Row(val root: LinearLayout, val title: TextView, val sub: TextView)

    private fun dp(v: Int) = Util.dp(this, v)
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Bilah atas
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(12), dp(16), dp(4))
        }
        val back = ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            setColorFilter(getColor(R.color.text))
            contentDescription = "Kembali"
            background = selectable(true)
            setOnClickListener { finish() }
        }
        bar.addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        bar.addView(TextView(this).apply {
            text = "Pengaturan"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(getColor(R.color.text))
        })
        root.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP))

        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(32))
        }
        root.addView(
            ScrollView(this).apply { addView(list) },
            LinearLayout.LayoutParams(MATCH, 0, 1f)
        )
        setContentView(root)

        build()
        applyDeps()
    }

    override fun onResume() {
        super.onResume()
        // Kalau izin overlay dicabut/ditolak, matikan saklarnya.
        if (prefs.b(Prefs.OVERLAY) && !Settings.canDrawOverlays(this)) {
            prefs.putB(Prefs.OVERLAY, false)
            overlaySwitch?.isChecked = false
        }
        permSub?.text = permText()
    }

    // ----------------------------------------------------------- isi layar

    private fun build() {
        var c = section("Perekaman")
        choice(c, "Jenis rekaman", Prefs.TYPE, Options.type) { applyDeps() }

        c = section("Video")
        choice(c, "Format video", Prefs.VCODEC, Options.vcodec, videoRows)
        choice(c, "Resolusi", Prefs.RES, Options.res, videoRows)
        choice(c, "Frame rate", Prefs.FPS, Options.fps, videoRows)
        choice(c, "Bitrate video", Prefs.BITRATE, Options.bitrate, videoRows)
        choice(c, "Orientasi", Prefs.ORIENT, Options.orient, videoRows)

        c = section("Audio")
        choice(c, "Sumber suara", Prefs.ASRC, Options.asrc)
        choice(c, "Format file (mode hanya suara)", Prefs.AFORMAT, Options.aformat, audioOnlyRows)
        choice(c, "Kualitas audio (AAC/Opus)", Prefs.ABITRATE, Options.abitrate)
        choice(c, "Sample rate (AAC/WAV; Opus selalu 48 kHz)", Prefs.SRATE, Options.srate)
        slider(c, "Volume audio internal", Prefs.GAIN_INT)
        slider(c, "Volume mikrofon", Prefs.GAIN_MIC)

        c = section("Kontrol")
        choice(c, "Hitung mundur", Prefs.COUNTDOWN, Options.countdown)
        choice(c, "Berhenti otomatis", Prefs.AUTOSTOP, Options.autostop)
        overlaySwitch = toggle(
            c, "Kontrol melayang",
            "Timer, jeda, dan stop di atas layar. Ikut terekam di video.",
            Prefs.OVERLAY
        ) { on ->
            if (on && !Settings.canDrawOverlays(this)) {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            }
        }
        toggle(c, "Goyang untuk berhenti", "Goyang HP 3 kali untuk menghentikan rekaman.", Prefs.SHAKE)
        toggle(c, "Getar", "Getar singkat saat mulai, jeda, dan selesai.", Prefs.VIBRATE)
        toggle(c, "Sembunyikan aplikasi saat mulai", "Aplikasi ini tidak ikut terekam di video.", Prefs.HIDEAPP)

        c = section("Penyimpanan & sistem")
        text(c, "Awalan nama file", Prefs.PREFIX, "Rec")
        text(c, "Nama folder", Prefs.FOLDER, "LiteRecorder")
        toggle(
            c, "Jaga CPU tetap aktif",
            "Rekaman tidak terputus walau layar mati.", Prefs.WAKELOCK
        )
        toggle(
            c, "Berhenti jika penyimpanan hampir penuh",
            "Menyimpan rekaman sebelum ruang tersisa < 100 MB.", Prefs.LOWSTORAGE
        )

        c = section("Izin & akses cepat")
        val perm = row(c, "Izin aplikasi", permText())
        permSub = perm.sub
        perm.root.setOnClickListener { fixPermissions() }
        val tile = row(
            c, "Ubin Pengaturan Cepat",
            "Tarik panel notifikasi > ikon pensil > tambahkan \"Rekam layar\". " +
                "Tekan lama ikon aplikasi di launcher untuk pintasan Mulai merekam."
        )
        tile.root.isClickable = false

        c = section("Lainnya")
        val reset = row(c, "Kembalikan pengaturan awal", "Semua pilihan di atas kembali ke bawaan.")
        reset.root.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Kembalikan pengaturan awal?")
                .setPositiveButton("Ya") { _, _ -> prefs.clear(); recreate() }
                .setNegativeButton("Batal", null)
                .show()
        }
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (_: Exception) {
            ""
        }
        val about = row(c, "Lite Recorder", "Versi $version · tanpa iklan, tanpa library tambahan")
        about.root.isClickable = false
    }

    // ------------------------------------------------------ komponen baris

    private fun selectable(borderless: Boolean = false) = obtainStyledAttributes(
        intArrayOf(
            if (borderless) android.R.attr.selectableItemBackgroundBorderless
            else android.R.attr.selectableItemBackground
        )
    ).let { ta ->
        val d = ta.getDrawable(0)
        ta.recycle()
        d
    }

    private fun section(title: String): LinearLayout {
        list.addView(TextView(this).apply {
            text = title.uppercase()
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.08f
            setTextColor(getColor(R.color.accent))
            setPadding(dp(8), dp(22), 0, dp(8))
        })
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card)
        }
        list.addView(card, LinearLayout.LayoutParams(MATCH, WRAP))
        return card
    }

    private fun divider(card: LinearLayout) {
        if (card.childCount == 0) return
        card.addView(View(this).apply { setBackgroundColor(getColor(R.color.divider)) },
            LinearLayout.LayoutParams(MATCH, 1).apply { marginStart = dp(16) })
    }

    private fun row(card: LinearLayout, title: String, summary: String): Row {
        divider(card)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
            background = selectable()
        }
        val t = TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(getColor(R.color.text))
        }
        val s = TextView(this).apply {
            text = summary
            textSize = 13f
            setTextColor(getColor(R.color.text2))
            setPadding(0, dp(2), 0, 0)
        }
        root.addView(t)
        root.addView(s)
        card.addView(root, LinearLayout.LayoutParams(MATCH, WRAP))
        return Row(root, t, s)
    }

    private fun choice(
        card: LinearLayout, title: String, key: String, opts: List<Option>,
        group: MutableList<View>? = null, onChange: (() -> Unit)? = null
    ) {
        val r = row(card, title, "")
        fun refresh() { r.sub.text = Options.label(opts, prefs.s(key)) }
        refresh()
        r.root.setOnClickListener {
            val cur = opts.indexOfFirst { it.value == prefs.s(key) }.coerceAtLeast(0)
            AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(opts.map { it.label }.toTypedArray(), cur) { d, which ->
                    prefs.putS(key, opts[which].value)
                    refresh()
                    onChange?.invoke()
                    applyDeps()
                    d.dismiss()
                }
                .setNegativeButton("Batal", null)
                .show()
        }
        group?.add(r.root)
    }

    private fun toggle(
        card: LinearLayout, title: String, summary: String, key: String,
        onChange: ((Boolean) -> Unit)? = null
    ): Switch {
        divider(card)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            background = selectable()
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(getColor(R.color.text))
        })
        texts.addView(TextView(this).apply {
            text = summary
            textSize = 13f
            setTextColor(getColor(R.color.text2))
            setPadding(0, dp(2), 0, 0)
        })
        root.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        val sw = Switch(this).apply {
            isChecked = prefs.b(key)
            setOnCheckedChangeListener { _, on ->
                prefs.putB(key, on)
                onChange?.invoke(on)
            }
        }
        root.addView(sw)
        root.setOnClickListener { sw.toggle() }
        card.addView(root, LinearLayout.LayoutParams(MATCH, WRAP))
        return sw
    }

    private fun slider(card: LinearLayout, title: String, key: String) {
        divider(card)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(10))
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(TextView(this).apply {
            text = title
            textSize = 16f
            setTextColor(getColor(R.color.text))
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        val value = TextView(this).apply {
            textSize = 14f
            setTextColor(getColor(R.color.text2))
        }
        head.addView(value)
        root.addView(head)

        val seek = SeekBar(this).apply {
            max = 200
            progress = prefs.i(key)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    value.text = "$p%"
                }

                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {
                    prefs.putI(key, s.progress)
                }
            })
        }
        value.text = "${seek.progress}%"
        root.addView(seek, LinearLayout.LayoutParams(MATCH, WRAP))
        card.addView(root, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun text(card: LinearLayout, title: String, key: String, hint: String) {
        val r = row(card, title, prefs.s(key))
        r.root.setOnClickListener {
            val input = EditText(this).apply {
                setText(prefs.s(key))
                setSelection(text.length)
                this.hint = hint
                inputType = InputType.TYPE_CLASS_TEXT
                setSingleLine()
            }
            val box = LinearLayout(this).apply {
                setPadding(dp(24), dp(8), dp(24), 0)
                addView(input, LinearLayout.LayoutParams(MATCH, WRAP))
            }
            AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage("Hanya huruf, angka, spasi, _ dan -")
                .setView(box)
                .setPositiveButton("Simpan") { _, _ ->
                    val clean = Util.cleanName(input.text.toString(), hint)
                    prefs.putS(key, clean)
                    r.sub.text = clean
                }
                .setNegativeButton("Batal", null)
                .show()
        }
    }

    // ----------------------------------------------------------- dependensi

    private fun applyDeps() {
        val screen = prefs.s(Prefs.TYPE) == "screen"
        videoRows.forEach { setEnabled(it, screen) }
        audioOnlyRows.forEach { setEnabled(it, !screen) }
    }

    private fun setEnabled(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else 0.4f
    }

    // ----------------------------------------------------------------- izin

    private fun missingRuntimePerms(): List<String> {
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            need += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            need += Manifest.permission.POST_NOTIFICATIONS
        }
        return need
    }

    private fun permText(): String {
        fun mark(ok: Boolean) = if (ok) "✓" else "✗"
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notif = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val overlay = Settings.canDrawOverlays(this)
        return "Mikrofon ${mark(mic)}   Notifikasi ${mark(notif)}   Tampil di atas aplikasi ${mark(overlay)}\n" +
            "Ketuk untuk memperbaiki yang belum diberikan."
    }

    private fun fixPermissions() {
        val need = missingRuntimePerms()
        when {
            need.isNotEmpty() -> requestPermissions(need.toTypedArray(), 1)
            !Settings.canDrawOverlays(this) -> startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            else -> startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        permSub?.text = permText()
    }
}
