package com.example.bigeditor

import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.*
import java.math.BigInteger
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Minimal pickle (protocol 0-3) reader/patcher: finds named numbers/bools/strings and rewrites just those opcodes. */
object Pickle {
    class Item(val start: Int, val end: Int, val kind: Int, val type: String, val value: String, val label: String)
    class Unsupported(m: String) : Exception(m)

    fun parse(d: ByteArray): List<Item> {
        val items = ArrayList<Item>(); val memo = HashMap<Int, String>()
        var p = 0; var cand: String? = null; var lastStr: String? = null
        fun u8(i: Int) = d[i].toInt() and 0xFF
        fun u32(i: Int) = u8(i) or (u8(i + 1) shl 8) or (u8(i + 2) shl 16) or (u8(i + 3) shl 24)
        fun line(i: Int): Int { var j = i; while (j < d.size && d[j] != 10.toByte()) j++; return j + 1 }
        while (p < d.size) {
            val op = u8(p); val st = p
            when (op) {
                0x71 -> { lastStr?.let { memo[u8(p + 1)] = it }; p += 2; continue }
                0x72 -> { lastStr?.let { memo[u32(p + 1)] = it }; p += 5; continue }
                0x70 -> { val e = line(p); lastStr?.let { memo[String(d, p + 1, maxOf(0, e - p - 2)).trim().toIntOrNull() ?: -1] = it }; p = e; continue }
            }
            val c = cand; cand = null; lastStr = null
            fun add(end: Int, type: String, v: String) { if (c != null) items.add(Item(st, end, op, type, v, c)) }
            when (op) {
                0x68 -> { cand = memo[u8(p + 1)]; p += 2 }
                0x6a -> { cand = memo[u32(p + 1)]; p += 5 }
                0x67 -> { p = line(p) }
                0x80 -> { val ver = u8(p + 1); if (ver >= 4) throw Unsupported("pickle protocol $ver (only 0–3 supported)"); p += 2 }
                0x2e -> p = d.size
                0x4a -> { add(p + 5, "int", u32(p + 1).toString()); p += 5 }
                0x4b -> { add(p + 2, "int", u8(p + 1).toString()); p += 2 }
                0x4d -> { add(p + 3, "int", (u8(p + 1) or (u8(p + 2) shl 8)).toString()); p += 3 }
                0x8a -> {
                    val n = u8(p + 1)
                    if (n <= 8) {
                        val v = if (n == 0) BigInteger.ZERO else BigInteger(d.copyOfRange(p + 2, p + 2 + n).reversedArray())
                        add(p + 2 + n, "int", v.toString())
                    }
                    p += 2 + n
                }
                0x8b -> p += 5 + u32(p + 1)
                0x47 -> { add(p + 9, "float", ByteBuffer.wrap(d, p + 1, 8).double.toString()); p += 9 }
                0x88 -> { add(p + 1, "bool", "true"); p += 1 }
                0x89 -> { add(p + 1, "bool", "false"); p += 1 }
                0x58, 0x54 -> {
                    val n = u32(p + 1); val s = String(d, p + 5, n, Charsets.UTF_8)
                    add(p + 5 + n, "str", s); cand = s; lastStr = s; p += 5 + n
                }
                0x55 -> {
                    val n = u8(p + 1); val s = String(d, p + 2, n, Charsets.UTF_8)
                    add(p + 2 + n, "str", s); cand = s; lastStr = s; p += 2 + n
                }
                0x42 -> p += 5 + u32(p + 1)
                0x43 -> p += 2 + u8(p + 1)
                0x28, 0x7d, 0x5d, 0x29, 0x74, 0x64, 0x75, 0x73, 0x61, 0x65, 0x6c, 0x4e, 0x85, 0x86, 0x87,
                0x52, 0x62, 0x81, 0x6f, 0x51, 0x30, 0x31, 0x32 -> p += 1
                0x63, 0x69 -> p = line(line(p + 1))
                0x49, 0x4c, 0x46, 0x53, 0x56, 0x50 -> p = line(p + 1)
                0x82 -> p += 2
                0x83 -> p += 3
                0x84 -> p += 5
                else -> throw Unsupported("opcode 0x%02X at byte %d".format(op, p))
            }
        }
        return items
    }

    private fun le32(n: Int) = byteArrayOf(n.toByte(), (n shr 8).toByte(), (n shr 16).toByte(), (n shr 24).toByte())

    fun encode(it: Item, text: String): ByteArray = when (it.type) {
        "int" -> {
            val v = BigInteger(text.trim())
            if (it.kind == 0x8a || v.bitLength() > 31) {
                val b = v.toByteArray().reversedArray()
                if (b.size > 255) throw NumberFormatException("number too large")
                byteArrayOf(0x8a.toByte(), b.size.toByte()) + b
            } else {
                val x = v.toInt()
                when {
                    x in 0..255 -> byteArrayOf(0x4b, x.toByte())
                    x in 0..65535 -> byteArrayOf(0x4d, (x and 255).toByte(), (x shr 8).toByte())
                    else -> byteArrayOf(0x4a) + le32(x)
                }
            }
        }
        "float" -> byteArrayOf(0x47) + ByteBuffer.allocate(8).putDouble(text.trim().toDouble()).array()
        "bool" -> byteArrayOf(if (text.trim().lowercase() in setOf("true", "1", "yes")) 0x88.toByte() else 0x89.toByte())
        else -> {
            val b = text.toByteArray(Charsets.UTF_8)
            if (it.kind == 0x58) byteArrayOf(0x58) + le32(b.size) + b
            else if (b.size < 256) byteArrayOf(0x55, b.size.toByte()) + b
            else byteArrayOf(0x54) + le32(b.size) + b
        }
    }

    fun apply(d: ByteArray, edits: Map<Item, String>): ByteArray {
        val bos = ByteArrayOutputStream(d.size + 64); var p = 0
        for (it in edits.keys.sortedBy { it.start }) {
            bos.write(d, p, it.start - p); bos.write(encode(it, edits[it]!!)); p = it.end
        }
        bos.write(d, p, d.size - p)
        return bos.toByteArray()
    }
}

/** A Ren'Py .save (ZIP containing a "log" pickle) or a bare pickle file. */
class SaveFile(val raw: ByteArray) {
    val isZip = raw.size > 3 && raw[0] == 'P'.code.toByte() && raw[1] == 'K'.code.toByte()
    val pickle: ByteArray = if (isZip) {
        var found: ByteArray? = null
        ZipInputStream(ByteArrayInputStream(raw)).use { z ->
            while (true) { val e = z.nextEntry ?: break; if (e.name == "log") { found = z.readBytes(); break } }
        }
        found ?: throw IOException("No \"log\" entry in this ZIP — not a Ren'Py save")
    } else raw

    fun rebuild(newPickle: ByteArray): ByteArray {
        if (!isZip) return newPickle
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { out ->
            ZipInputStream(ByteArrayInputStream(raw)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val data = z.readBytes()
                    val ne = ZipEntry(e.name); if (e.time >= 0) ne.time = e.time
                    out.putNextEntry(ne); out.write(if (e.name == "log") newPickle else data); out.closeEntry()
                }
            }
        }
        return bos.toByteArray()
    }
}

object SaveEditor {
    fun show(act: AppCompatActivity, uri: Uri, name: String, onSaved: () -> Unit) {
        Thread {
            try {
                val raw = act.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                val sf = SaveFile(raw)
                val items = Pickle.parse(sf.pickle)
                act.runOnUiThread { ui(act, uri, name, sf, items, onSaved) }
            } catch (e: Throwable) {
                act.runOnUiThread { Toast.makeText(act, "Can't read save: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun ui(act: AppCompatActivity, uri: Uri, name: String, sf: SaveFile, items: List<Pickle.Item>, onSaved: () -> Unit) {
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 0) }
        val search = EditText(act).apply { hint = "Search (money, gold, affection…)"; setSingleLine() }
        val strs = CheckBox(act).apply { text = "Include text values" }
        val lv = ListView(act)
        box.addView(search); box.addView(strs); box.addView(lv, LinearLayout.LayoutParams(-1, 900))
        val pending = LinkedHashMap<Pickle.Item, String>()
        var shown = listOf<Pickle.Item>()
        val rows = ArrayList<String>()
        val ad = ArrayAdapter(act, android.R.layout.simple_list_item_1, rows)
        lv.adapter = ad
        fun refresh() {
            val q = search.text.toString().trim().lowercase()
            shown = items.filter { x ->
                (strs.isChecked || x.type != "str") &&
                    (q.isEmpty() || x.label.lowercase().contains(q) || x.value.lowercase().contains(q))
            }.take(500)
            rows.clear()
            for (x in shown) rows.add((if (pending.containsKey(x)) "* " else "") + "${x.label} = ${pending[x] ?: x.value}   [${x.type}]")
            ad.notifyDataSetChanged()
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun afterTextChanged(e: Editable?) { refresh() }
        })
        strs.setOnCheckedChangeListener { _, _ -> refresh() }
        lv.setOnItemClickListener { _, _, pos, _ ->
            val x = shown[pos]
            val et = EditText(act).apply { setText(pending[x] ?: x.value) }
            AlertDialog.Builder(act).setTitle("${x.label} [${x.type}]").setView(et)
                .setPositiveButton("Set") { _, _ ->
                    val t = et.text.toString()
                    try { Pickle.encode(x, t); pending[x] = t; refresh() }
                    catch (e: Exception) { Toast.makeText(act, "Invalid ${x.type}", Toast.LENGTH_SHORT).show() }
                }.setNegativeButton("Cancel", null).show()
        }
        AlertDialog.Builder(act).setTitle("Save editor · ${items.size} values").setView(box)
            .setPositiveButton("Write file") { _, _ ->
                if (pending.isEmpty()) return@setPositiveButton
                Thread {
                    try {
                        val dir = act.getExternalFilesDir(null) ?: act.filesDir
                        val bak = File(dir, "backup_${System.currentTimeMillis()}_$name")
                        bak.writeBytes(sf.raw)
                        val out = sf.rebuild(Pickle.apply(sf.pickle, pending))
                        act.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(out) }
                        act.runOnUiThread {
                            Toast.makeText(act, "Saved. Backup: ${bak.absolutePath}", Toast.LENGTH_LONG).show(); onSaved()
                        }
                    } catch (e: Throwable) {
                        act.runOnUiThread { Toast.makeText(act, "Write failed: ${e.message}", Toast.LENGTH_LONG).show() }
                    }
                }.start()
            }.setNegativeButton("Close", null).show()
        refresh()
    }
}
