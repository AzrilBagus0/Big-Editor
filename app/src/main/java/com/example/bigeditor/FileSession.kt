package com.example.bigeditor

import android.content.Context
import android.net.Uri
import android.util.LruCache
import java.io.*
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Collections

/**
 * Random-access view of a huge file (built for ~500 MB+).
 * RAM use: one 8-byte checkpoint per 64 lines + a small LRU of decoded 64-line blocks.
 * Edits are a line-level overlay applied on save, so the file is never loaded whole.
 */
class FileSession(private val ctx: Context, val uri: Uri) : Closeable {
    class Line(val text: String, val truncated: Boolean, val deleted: Boolean)
    class Change(val pos: Int, val oldHas: Boolean, val old: String?, val newHas: Boolean, val new: String?)

    var name: String = "file"
    var lang: Highlighter.Lang? = null
    private val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("Cannot open file")
    private val ch: FileChannel = FileInputStream(pfd.fileDescriptor).channel
    val size: Long = ch.size()

    private var cps = LongArray(1 shl 14)
    @Volatile private var cpCount = 0
    @Volatile var lineCount = 0; private set
    @Volatile var scanning = true; private set
    /** Lines safe to display now (complete 64-line blocks while indexing). */
    val readyLines: Int get() = if (scanning) maxOf(0, (cpCount - 1) * STEP) else lineCount

    val edits: MutableMap<Int, String?> = Collections.synchronizedMap(HashMap())
    private val undoStack = ArrayList<Change>()
    private val redoStack = ArrayList<Change>()
    private val blocks = LruCache<Int, Array<Line>>(16)

    private fun addCp(o: Long) = synchronized(this) {
        if (cpCount == cps.size) cps = cps.copyOf(cps.size * 2)
        cps[cpCount] = o; cpCount++
    }
    private fun cp(b: Int): Long = synchronized(this) { cps[b] }

    fun scan(onProgress: () -> Unit) {
        addCp(0); lineCount = 1
        val bb = ByteBuffer.allocate(1 shl 20); val a = bb.array()
        var pos = 0L; var tick = 0L
        while (true) {
            bb.clear()
            val n = ch.read(bb, pos)
            if (n <= 0) break
            for (i in 0 until n) if (a[i] == NL) {
                val next = pos + i + 1
                if (next < size) { if (lineCount % STEP == 0) addCp(next); lineCount++ }
            }
            pos += n
            val now = System.currentTimeMillis()
            if (now - tick > 150) { tick = now; onProgress() }
        }
        scanning = false
        onProgress()
    }

    private fun block(b: Int): Array<Line> {
        blocks.get(b)?.let { return it }
        val first = b * STEP
        val n = minOf(STEP, lineCount - first)
        if (n <= 0) return emptyArray()
        val start = cp(b)
        val end = if (b + 1 < cpCount) cp(b + 1) else size
        val total = (end - start).coerceAtLeast(0)
        val len = minOf(total, MAX_BLOCK.toLong()).toInt()
        val bb = ByteBuffer.allocate(len)
        var p = start
        while (bb.hasRemaining()) { val r = ch.read(bb, p); if (r <= 0) break; p += r }
        val arr = bb.array(); val got = bb.position()
        val out = ArrayList<Line>(n)
        var s = 0
        for (k in 0 until n) {
            if (k > 0 && s >= got) { out.add(Line("", true, false)); continue }
            var e = s
            while (e < got && arr[e] != NL) e++
            val hasNl = e < got
            var truncated = !hasNl && total > len
            var l = e - s
            if (l > MAX_LINE) { l = MAX_LINE; truncated = true }
            if (!truncated && l > 0 && arr[s + l - 1] == CR) l--
            out.add(Line(String(arr, s, l, Charsets.UTF_8), truncated, false))
            s = e + 1
        }
        val res = out.toTypedArray()
        blocks.put(b, res)
        return res
    }

    fun line(i: Int): Line {
        if (edits.containsKey(i)) { val e = edits[i]; return Line(e ?: "", false, e == null) }
        val b = i / STEP; val k = i % STEP
        var arr = block(b)
        if (k >= arr.size) { blocks.remove(b); arr = block(b) }
        return if (k < arr.size) arr[k] else Line("", true, false)
    }

    // ---- edits with undo/redo
    fun setEdit(pos: Int, has: Boolean, v: String?) {
        val oh = edits.containsKey(pos); val ov = edits[pos]
        applyEdit(pos, has, v)
        undoStack.add(Change(pos, oh, ov, has, v))
        if (undoStack.size > 5000) undoStack.removeAt(0)
        redoStack.clear()
    }
    private fun applyEdit(pos: Int, has: Boolean, v: String?) { if (has) edits[pos] = v else edits.remove(pos) }
    fun undo(): Int {
        if (undoStack.isEmpty()) return -1
        val c = undoStack.removeAt(undoStack.size - 1); applyEdit(c.pos, c.oldHas, c.old); redoStack.add(c); return c.pos
    }
    fun redo(): Int {
        if (redoStack.isEmpty()) return -1
        val c = redoStack.removeAt(redoStack.size - 1); applyEdit(c.pos, c.newHas, c.new); undoStack.add(c); return c.pos
    }

    // ---- search (block-sequential, so it is fast on big files). Returns line, -1 none, -2 cancelled.
    fun find(from: Int, cancelled: () -> Boolean, test: (String) -> Boolean): Int {
        val total = readyLines
        if (total == 0) return -1
        val start = if (from >= total) 0 else from
        val nb = (total + STEP - 1) / STEP
        var b = start / STEP
        for (v in 0..nb) {
            if (cancelled()) return -2
            val base = b * STEP
            val cnt = minOf(STEP, total - base)
            for (k in 0 until cnt) {
                val li = base + k
                if (v == 0 && li < start) continue
                if (v == nb && li >= start) break
                val l = line(li)
                if (!l.deleted && test(l.text)) return li
            }
            b = (b + 1) % nb
        }
        return -1
    }

    // ---- save
    private fun offsetOf(i: Int): Long {
        if (i >= lineCount) return size
        var pos = cp(i / STEP); var skip = i % STEP
        if (skip == 0) return pos
        val bb = ByteBuffer.allocate(1 shl 16); val a = bb.array()
        while (skip > 0) {
            bb.clear(); val n = ch.read(bb, pos)
            if (n <= 0) break
            for (k in 0 until n) if (a[k] == NL) { skip--; if (skip == 0) return pos + k + 1 }
            pos += n
        }
        return size
    }

    private fun copyLines(a: Int, b: Int, out: FileChannel) {
        if (a >= lineCount) return
        var pos = offsetOf(a); val end = offsetOf(b)
        while (pos < end) { val n = ch.transferTo(pos, end - pos, out); if (n <= 0) break; pos += n }
    }

    private fun writeBack(tmp: File) {
        val os = ctx.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot write (read-only source?)")
        os.use { o -> FileInputStream(tmp).use { it.copyTo(o, 1 shl 20) } }
        tmp.delete()
    }

    fun save() {
        val tmp = File(ctx.cacheDir, "save.tmp")
        val keys = synchronized(edits) { edits.keys.sorted() }
        FileOutputStream(tmp).use { fos ->
            val out = fos.channel; var cur = 0
            for (k in keys) {
                copyLines(cur, k, out)
                edits[k]?.let { fos.write((it + "\n").toByteArray(Charsets.UTF_8)) }
                cur = k + 1
            }
            copyLines(cur, lineCount, out)
        }
        writeBack(tmp)
    }

    /** Streaming find&replace over the whole file (also applies pending line edits). Returns changed lines. */
    fun replaceAll(re: Regex, repl: String): Int {
        val tmp = File(ctx.cacheDir, "replace.tmp")
        var count = 0; var lineNo = 0
        ctx.contentResolver.openInputStream(uri)!!.use { inp ->
            BufferedOutputStream(FileOutputStream(tmp), 1 shl 20).use { out ->
                val buf = ByteArray(1 shl 20); val acc = ByteArrayOutputStream()
                fun flush(hasNl: Boolean) {
                    val text = String(acc.toByteArray(), Charsets.UTF_8); acc.reset()
                    if (edits.containsKey(lineNo)) {
                        edits[lineNo]?.let { out.write((it + "\n").toByteArray(Charsets.UTF_8)) }
                        count++
                    } else {
                        val r = re.replace(text, repl)
                        if (r != text) count++
                        out.write(r.toByteArray(Charsets.UTF_8))
                        if (hasNl) out.write(10)
                    }
                    lineNo++
                }
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    var s = 0
                    for (i in 0 until n) if (buf[i] == NL) { acc.write(buf, s, i - s); flush(true); s = i + 1 }
                    if (s < n) acc.write(buf, s, n - s)
                }
                if (acc.size() > 0) flush(false)
            }
        }
        writeBack(tmp)
        return count
    }

    fun readBytes(off: Long, n: Int): ByteArray {
        val bb = ByteBuffer.allocate(n); var p = off
        while (bb.hasRemaining()) { val r = ch.read(bb, p); if (r <= 0) break; p += r }
        return bb.array().copyOf(bb.position())
    }

    override fun close() { try { ch.close(); pfd.close() } catch (_: Exception) {} }

    companion object {
        const val STEP = 64
        const val MAX_LINE = 200_000
        const val MAX_BLOCK = 16 shl 20
        private const val NL: Byte = 10
        private const val CR: Byte = 13
    }
}
