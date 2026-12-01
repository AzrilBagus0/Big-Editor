package com.example.bigeditor

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile

/** Project folder browser over the Storage Access Framework (internal storage + SD card). */
class FolderBrowser(private val act: AppCompatActivity, root: DocumentFile, private val onOpen: (Uri) -> Unit) {
    private val stack = ArrayList<DocumentFile>().apply { add(root) }
    private var items: List<DocumentFile> = emptyList()
    private val names = ArrayList<String>()
    private lateinit var adapter: ArrayAdapter<String>
    private lateinit var dialog: AlertDialog
    private val ui = Handler(Looper.getMainLooper())
    private val hasUp get() = stack.size > 1

    companion object { var clip: DocumentFile? = null; var cut = false }

    fun show() {
        val lv = ListView(act)
        adapter = ArrayAdapter(act, android.R.layout.simple_list_item_1, names)
        lv.adapter = adapter
        lv.setOnItemClickListener { _, _, pos, _ -> click(pos) }
        lv.setOnItemLongClickListener { _, _, pos, _ -> menu(pos); true }
        dialog = AlertDialog.Builder(act).setTitle(stack[0].name ?: "Project").setView(lv)
            .setPositiveButton("Close", null).setNeutralButton("Paste", null).create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { paste() }
        load()
    }

    private fun load() {
        val dir = stack[stack.size - 1]
        Thread {
            val list = dir.listFiles().sortedWith(compareBy({ !it.isDirectory }, { it.name?.lowercase() ?: "" }))
            ui.post {
                items = list; names.clear()
                if (hasUp) names.add("⬆  ..")
                for (f in list) names.add((if (f.isDirectory) "📁 " else "") + (f.name ?: "?"))
                adapter.notifyDataSetChanged()
                dialog.setTitle(dir.name ?: "Project")
            }
        }.start()
    }

    private fun item(pos: Int): DocumentFile? = items.getOrNull(pos - if (hasUp) 1 else 0)

    private fun click(pos: Int) {
        if (hasUp && pos == 0) { stack.removeAt(stack.size - 1); load(); return }
        val f = item(pos) ?: return
        if (f.isDirectory) { stack.add(f); load() } else { dialog.dismiss(); onOpen(f.uri) }
    }

    private fun menu(pos: Int) {
        val f = item(pos) ?: return
        AlertDialog.Builder(act).setTitle(f.name).setItems(arrayOf("Rename", "Delete", "Copy", "Cut")) { _, w ->
            when (w) {
                0 -> { val et = EditText(act).apply { setText(f.name) }
                    AlertDialog.Builder(act).setTitle("Rename").setView(et)
                        .setPositiveButton("OK") { _, _ -> f.renameTo(et.text.toString()); load() }
                        .setNegativeButton("Cancel", null).show() }
                1 -> AlertDialog.Builder(act).setTitle("Delete ${f.name}?")
                    .setPositiveButton("Delete") { _, _ -> f.delete(); load() }
                    .setNegativeButton("Cancel", null).show()
                2 -> { clip = f; cut = false; Toast.makeText(act, "Copied — open a folder and tap Paste", Toast.LENGTH_SHORT).show() }
                3 -> { clip = f; cut = true; Toast.makeText(act, "Cut — open a folder and tap Paste", Toast.LENGTH_SHORT).show() }
            }
        }.show()
    }

    private fun paste() {
        val src = clip ?: return Toast.makeText(act, "Nothing to paste", Toast.LENGTH_SHORT).show()
        val dest = stack[stack.size - 1]
        if (src.isDirectory && dest.uri.toString().startsWith(src.uri.toString()))
            return Toast.makeText(act, "Can't paste a folder into itself", Toast.LENGTH_SHORT).show()
        val wasCut = cut
        Thread {
            try { copyRec(src, dest); if (wasCut) { src.delete(); clip = null } } catch (_: Exception) {}
            ui.post { load() }
        }.start()
    }

    private fun copyRec(src: DocumentFile, dest: DocumentFile) {
        val name = src.name ?: return
        if (src.isDirectory) {
            val d = dest.createDirectory(name) ?: return
            for (c in src.listFiles()) copyRec(c, d)
        } else {
            val nf = dest.createFile("application/octet-stream", name) ?: return
            act.contentResolver.openInputStream(src.uri)?.use { i ->
                act.contentResolver.openOutputStream(nf.uri)?.use { o -> i.copyTo(o, 1 shl 20) }
            }
        }
    }
}
