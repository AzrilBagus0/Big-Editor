package com.example.bigeditor

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import java.io.*
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource

object Console {
    private val lines = ArrayList<String>()
    @Synchronized fun log(m: String) { lines.add(m); if (lines.size > 500) lines.removeAt(0) }
    @Synchronized fun dump(): String = lines.joinToString("\n")
}

/** Crash protection: unsaved line edits are mirrored to app storage after every change. */
object Recovery {
    fun file(ctx: Context, uri: Uri): File =
        File(File(ctx.filesDir, "recovery").apply { mkdirs() }, uri.toString().hashCode().toString() + ".json")

    fun serialize(s: FileSession): String? {
        val list = synchronized(s.edits) { s.edits.entries.map { it.key to it.value } }
        if (list.isEmpty()) return null
        val arr = JSONArray()
        for ((k, v) in list) arr.put(JSONArray().put(k).put(v ?: JSONObject.NULL))
        return JSONObject().put("size", s.size).put("edits", arr).toString()
    }

    fun restore(ctx: Context, s: FileSession): Boolean = try {
        val f = file(ctx, s.uri)
        if (!f.exists()) false else {
            val o = JSONObject(f.readText())
            if (o.getLong("size") != s.size) false else {
                val a = o.getJSONArray("edits")
                for (i in 0 until a.length()) {
                    val e = a.getJSONArray(i)
                    s.edits[e.getInt(0)] = if (e.isNull(1)) null else e.getString(1)
                }
                a.length() > 0
            }
        }
    } catch (_: Exception) { false }
}

object Tools {
    fun formatJson(t: String): String {
        val s = t.trim()
        return if (s.startsWith("[")) JSONArray(s).toString(2) else JSONObject(s).toString(2)
    }

    fun formatXml(x: String): String {
        val t = TransformerFactory.newInstance().newTransformer()
        t.setOutputProperty(OutputKeys.INDENT, "yes")
        t.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2")
        val w = StringWriter()
        t.transform(StreamSource(StringReader(x)), StreamResult(w))
        return w.toString()
    }

    /** Returns (error message or null, zero-based line or -1). */
    fun validate(ext: String, txt: String): Pair<String?, Int> {
        when (ext) {
            "json" -> try { JSONTokener(txt).nextValue(); return null to -1 }
            catch (e: JSONException) {
                val m = e.message ?: "invalid JSON"
                val idx = Regex("character (\\d+)").find(m)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                var line = 0
                for (i in 0 until minOf(idx, txt.length)) if (txt[i] == '\n') line++
                return m.take(120) to line
            }
            "xml", "svg", "xsd", "xsl", "plist" -> {
                val p = XmlPullParserFactory.newInstance().newPullParser()
                p.setInput(StringReader(txt))
                return try { while (p.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) { }; null to -1 }
                catch (e: XmlPullParserException) { (e.message ?: "invalid XML").take(120) to (p.lineNumber - 1).coerceAtLeast(0) }
            }
        }
        return "Only JSON and XML checks are supported" to -2
    }
}

object ZipTool {
    fun safe(name: String): String? {
        val parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        return parts.joinToString("/")
    }

    fun list(ctx: Context, uri: Uri): List<String> {
        val out = ArrayList<String>()
        ZipInputStream(BufferedInputStream(ctx.contentResolver.openInputStream(uri)!!)).use { z ->
            while (true) { val e = z.nextEntry ?: break; if (!e.isDirectory) out.add(e.name) }
        }
        return out
    }

    fun extractOne(ctx: Context, uri: Uri, name: String, dest: File): Boolean {
        dest.parentFile?.mkdirs()
        ZipInputStream(BufferedInputStream(ctx.contentResolver.openInputStream(uri)!!)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.name == name) { FileOutputStream(dest).use { z.copyTo(it, 1 shl 16) }; return true }
            }
        }
        return false
    }

    fun extractAll(ctx: Context, uri: Uri, dir: DocumentFile): Int {
        var n = 0
        ZipInputStream(BufferedInputStream(ctx.contentResolver.openInputStream(uri)!!)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val path = safe(e.name) ?: continue
                val parts = path.split('/')
                var d: DocumentFile = dir
                val dirParts = if (e.isDirectory) parts else parts.dropLast(1)
                var ok = true
                for (p in dirParts) { d = d.findFile(p) ?: d.createDirectory(p) ?: run { ok = false; d }; if (!ok) break }
                if (!ok || e.isDirectory) continue
                val f = d.createFile("application/octet-stream", parts.last()) ?: continue
                ctx.contentResolver.openOutputStream(f.uri)?.use { z.copyTo(it, 1 shl 16) }
                n++
            }
        }
        return n
    }

    fun exportFolder(ctx: Context, dir: DocumentFile, out: OutputStream) {
        ZipOutputStream(BufferedOutputStream(out)).use { z -> add(ctx, z, dir, "") }
    }
    private fun add(ctx: Context, z: ZipOutputStream, d: DocumentFile, prefix: String) {
        for (f in d.listFiles()) {
            val n = prefix + (f.name ?: continue)
            if (f.isDirectory) add(ctx, z, f, "$n/")
            else { z.putNextEntry(ZipEntry(n)); ctx.contentResolver.openInputStream(f.uri)?.use { it.copyTo(z, 1 shl 16) }; z.closeEntry() }
        }
    }
}
