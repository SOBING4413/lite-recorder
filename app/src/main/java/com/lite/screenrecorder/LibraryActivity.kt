package com.lite.screenrecorder

import android.app.Activity
import android.app.AlertDialog
import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/** Daftar semua rekaman yang dibuat aplikasi ini (video dan suara). */
class LibraryActivity : Activity() {

    private class Item(
        val uri: Uri,
        val name: String,
        val size: Long,
        val durationMs: Long,
        val dateMs: Long,
        val video: Boolean,
        val mime: String
    )

    private companion object {
        const val REQ_DELETE = 1
    }

    private val items = ArrayList<Item>()
    private lateinit var adapter: Adapter
    private lateinit var tvEmpty: TextView
    private lateinit var tvTotal: TextView
    private val io = Executors.newFixedThreadPool(2)
    private val cache = LruCache<String, Bitmap>(48)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_library)

        tvEmpty = findViewById(R.id.tvEmpty)
        tvTotal = findViewById(R.id.tvTotal)
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }

        adapter = Adapter()
        val lv = findViewById<ListView>(R.id.list)
        lv.adapter = adapter
        lv.setOnItemClickListener { _, _, pos, _ -> play(items[pos]) }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- data

    private fun load() {
        Thread {
            val all = ArrayList<Item>()
            all += query(true)
            all += query(false)
            all.sortByDescending { it.dateMs }
            runOnUiThread {
                items.clear()
                items.addAll(all)
                adapter.notifyDataSetChanged()
                tvEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                val total = items.sumOf { it.size }
                tvTotal.text = if (items.isEmpty()) "" else "${items.size} rekaman · ${Util.fmtSize(total)}"
            }
        }.start()
    }

    private fun query(video: Boolean): List<Item> {
        val coll = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val out = ArrayList<Item>()
        val cols = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DURATION,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.MIME_TYPE
        )
        try {
            // Tanpa izin media, sistem hanya menampilkan file milik aplikasi ini.
            contentResolver.query(
                coll, cols, "${MediaStore.MediaColumns.IS_PENDING}=0", null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    out += Item(
                        uri = ContentUris.withAppendedId(coll, c.getLong(0)),
                        name = c.getString(1) ?: "?",
                        size = c.getLong(2),
                        durationMs = c.getLong(3),
                        dateMs = c.getLong(4) * 1000,
                        video = video,
                        mime = c.getString(5) ?: if (video) "video/*" else "audio/*"
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    // ------------------------------------------------------------- aksi

    private fun play(it: Item) {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(it.uri, it.mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (_: Exception) {
            Toast.makeText(this, "Tidak ada aplikasi pemutar", Toast.LENGTH_SHORT).show()
        }
    }

    private fun share(it: Item) {
        val send = Intent(Intent.ACTION_SEND)
            .setType(it.mime)
            .putExtra(Intent.EXTRA_STREAM, it.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, "Bagikan rekaman"))
    }

    private fun rename(it: Item) {
        val dot = it.name.lastIndexOf('.')
        val base = if (dot > 0) it.name.substring(0, dot) else it.name
        val ext = if (dot > 0) it.name.substring(dot) else ""
        val input = EditText(this).apply {
            setText(base)
            setSelection(base.length)
            setSingleLine()
        }
        val box = LinearLayout(this).apply {
            setPadding(Util.dp(this@LibraryActivity, 24), Util.dp(this@LibraryActivity, 8),
                Util.dp(this@LibraryActivity, 24), 0)
            addView(input, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle("Ganti nama")
            .setView(box)
            .setPositiveButton("Simpan") { _, _ ->
                val newName = Util.cleanName(input.text.toString(), base) + ext
                try {
                    val v = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, newName)
                    }
                    contentResolver.update(it.uri, v, null, null)
                    load()
                } catch (_: Exception) {
                    Toast.makeText(this, "Tidak bisa mengganti nama file ini", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun confirmDelete(it: Item) {
        AlertDialog.Builder(this)
            .setTitle("Hapus rekaman?")
            .setMessage(it.name)
            .setPositiveButton("Hapus") { _, _ -> delete(it) }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun delete(it: Item) {
        try {
            contentResolver.delete(it.uri, null, null)
            load()
        } catch (e: SecurityException) {
            // File bukan milik aplikasi ini (mis. setelah pasang ulang): minta izin lewat dialog sistem.
            try {
                val sender = if (Build.VERSION.SDK_INT >= 30) {
                    MediaStore.createDeleteRequest(contentResolver, listOf(it.uri)).intentSender
                } else {
                    (e as? RecoverableSecurityException)?.userAction?.actionIntent?.intentSender
                }
                if (sender != null) {
                    startIntentSenderForResult(sender, REQ_DELETE, null, 0, 0, 0)
                } else {
                    Toast.makeText(this, "Tidak bisa menghapus file ini", Toast.LENGTH_LONG).show()
                }
            } catch (_: Exception) {
                Toast.makeText(this, "Tidak bisa menghapus file ini", Toast.LENGTH_LONG).show()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_DELETE) load()
    }

    // -------------------------------------------------------------- adapter

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(this@LibraryActivity)
                .inflate(R.layout.item_recording, parent, false).also {
                    val thumb = it.findViewById<ImageView>(R.id.imgThumb)
                    thumb.outlineProvider = ViewOutlineProvider.BACKGROUND
                    thumb.clipToOutline = true
                }
            val item = items[position]

            v.findViewById<TextView>(R.id.tvName).text = item.name
            v.findViewById<TextView>(R.id.tvMeta).text =
                "${Util.fmtTime(item.durationMs)} · ${Util.fmtSize(item.size)}"
            v.findViewById<TextView>(R.id.tvDate).text =
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(item.dateMs))

            val thumb = v.findViewById<ImageView>(R.id.imgThumb)
            val key = item.uri.toString()
            thumb.tag = key
            val cached = cache.get(key)
            if (cached != null) {
                thumb.scaleType = ImageView.ScaleType.CENTER_CROP
                thumb.setImageBitmap(cached)
            } else {
                thumb.scaleType = ImageView.ScaleType.CENTER_INSIDE
                thumb.setImageResource(if (item.video) R.drawable.ic_library else R.drawable.ic_music)
                thumb.setColorFilter(getColor(R.color.text2))
                if (item.video) loadThumb(item, thumb, key)
            }
            if (cached != null) thumb.clearColorFilter()

            v.findViewById<ImageButton>(R.id.btnShare).setOnClickListener { share(item) }
            v.findViewById<ImageButton>(R.id.btnMore).setOnClickListener { anchor ->
                PopupMenu(this@LibraryActivity, anchor).apply {
                    menu.add(0, 1, 0, "Putar")
                    menu.add(0, 2, 1, "Ganti nama")
                    menu.add(0, 3, 2, "Hapus")
                    setOnMenuItemClickListener { m ->
                        when (m.itemId) {
                            1 -> play(item)
                            2 -> rename(item)
                            3 -> confirmDelete(item)
                        }
                        true
                    }
                    show()
                }
            }
            return v
        }

        private fun loadThumb(item: Item, view: ImageView, key: String) {
            try {
                io.execute {
                    val bmp = try {
                        contentResolver.loadThumbnail(item.uri, Size(240, 240), null)
                    } catch (_: Exception) {
                        null
                    }
                    if (bmp != null) {
                        cache.put(key, bmp)
                        runOnUiThread {
                            if (view.tag == key) {
                                view.clearColorFilter()
                                view.scaleType = ImageView.ScaleType.CENTER_CROP
                                view.setImageBitmap(bmp)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // Executor sudah dimatikan karena layar ditutup.
            }
        }
    }
}
