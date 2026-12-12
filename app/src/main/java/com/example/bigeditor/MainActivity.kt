package com.example.bigeditor

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.content.Context.INPUT_METHOD_SERVICE
import android.webkit.WebView
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors

/** Open ANY file (all extensions) via the system picker, with write permission. */
class OpenAnyDoc : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
}

class MainActivity : AppCompatActivity() {
    private class Tab(val session: FileSession) { var scroll = 0 }

    private lateinit var rv: RecyclerView
    private lateinit var status: TextView
    private lateinit var tabBar: LinearLayout
    private lateinit var adapter: LineAdapter
    private val lm get() = rv.layoutManager as LinearLayoutManager
    private val tabs = ArrayList<Tab>()
    private var cur: Tab? = null
    private val session: FileSession? get() = cur?.session
    private var token = 0
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var pendingTree: ((Uri) -> Unit)? = null
    private var browserRoot: DocumentFile? = null
    private var lastQ = ""; private var lastRe = false; private var lastCs = false
    private val MAX_TOOL = 32L shl 20

    private val openDoc = registerForActivityResult(OpenAnyDoc()) { it?.let(::openUri) }
    private val openTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
        if (u != null) {
            try { contentResolver.takePersistableUriPermission(u,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {}
            pendingTree?.invoke(u)
        }
    }
    private val openZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(::showZip) }
    private val createZip = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { it?.let(::exportFolder) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContentView(R.layout.activity_main)
        rv = findViewById(R.id.rv); status = findViewById(R.id.status); tabBar = findViewById(R.id.tabs)
        findViewById<TextView>(R.id.action_open).setOnClickListener { openDoc.launch(arrayOf("*/*")) }
        findViewById<TextView>(R.id.action_save).setOnClickListener { save() }
        findViewById<TextView>(R.id.action_text).setOnClickListener { openFullTextEditor() }
        findViewById<TextView>(R.id.action_find).setOnClickListener { findDialog() }
        findViewById<TextView>(R.id.action_preview).setOnClickListener { preview() }
        findViewById<TextView>(R.id.action_folder).setOnClickListener {
            browserRoot?.let { FolderBrowser(this, it, ::openUri).show() } ?: pickFolder()
        }
        adapter = LineAdapter(::editLine)
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        intent?.data?.let(::openUri)
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); i.data?.let(::openUri) }
    override fun onDestroy() { super.onDestroy(); tabs.forEach { it.session.close() } }

    override fun onCreateOptionsMenu(m: Menu): Boolean { menuInflater.inflate(R.menu.main, m); return true }
    override fun onOptionsItemSelected(i: MenuItem): Boolean {
        when (i.itemId) {
            R.id.m_open -> openDoc.launch(arrayOf("*/*"))
            R.id.m_folder -> browserRoot?.let { FolderBrowser(this, it, ::openUri).show() } ?: pickFolder()
            R.id.m_newfolder -> pickFolder()
            R.id.m_zip -> openZip.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
            R.id.m_save -> save()
            R.id.m_textedit -> openFullTextEditor()
            R.id.m_undo -> session?.let { s -> val p = s.undo(); if (p >= 0) afterEdit(p) }
            R.id.m_redo -> session?.let { s -> val p = s.redo(); if (p >= 0) afterEdit(p) }
            R.id.m_find -> findDialog()
            R.id.m_next -> if (lastQ.isNotEmpty()) doFind() else findDialog()
            R.id.m_goto -> ask("Go to line", true) { it.toIntOrNull()?.let { n ->
                lm.scrollToPositionWithOffset((n - 1).coerceIn(0, (adapter.itemCount - 1).coerceAtLeast(0)), 0) } }
            R.id.m_close -> cur?.let { confirmClose(it) }
            R.id.m_hex -> session?.let { HexDialog.show(this, it) }
            R.id.m_preview -> preview()
            R.id.m_json -> rewrite { Tools.formatJson(it) }
            R.id.m_xml -> rewrite { Tools.formatXml(it) }
            R.id.m_validate -> validate()
            R.id.m_export -> exportAsk()
            R.id.m_savefile -> saveEditor()
            R.id.m_console -> consoleDialog()
        }
        return true
    }

    // ---------- tabs
    private fun openUri(uri: Uri) {
        tabs.firstOrNull { it.session.uri == uri }?.let { switchTo(it); return }
        try { contentResolver.takePersistableUriPermission(uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {}
        val s = try { FileSession(this, uri) } catch (e: Exception) { toast("Open failed: ${e.message}"); return }
        s.name = displayName(uri); s.lang = Highlighter.langFor(s.name)
        if (Recovery.restore(this, s)) toast("Recovered unsaved edits")
        val tab = Tab(s); tabs.add(tab); switchTo(tab)
        Console.log("opened ${s.name} (${s.size} bytes)")
        Thread {
            try { s.scan { ui.post { if (session === s) { adapter.refresh(); updateStatus() } } } }
            catch (e: Exception) { Console.log("index stopped: ${e.message}") }
        }.start()
    }

    private fun switchTo(t: Tab) {
        cur?.let { it.scroll = lm.findFirstVisibleItemPosition().coerceAtLeast(0) }
        cur = t
        adapter.setSession(t.session)
        lm.scrollToPositionWithOffset(t.scroll, 0)
        title = t.session.name
        renderTabs(); updateStatus()
    }

    private fun renderTabs() {
        tabBar.removeAllViews()
        for (t in tabs) tabBar.addView(TextView(this).apply {
            text = (if (t === cur) "●  " else "") + t.session.name +
                if (t.session.edits.isNotEmpty()) "  •" else ""
            setPadding(15, 0, 15, 0)
            gravity = android.view.Gravity.CENTER
            textSize = 12f
            maxWidth = 230
            setTextColor(if (t === cur) Color.WHITE else 0xFF9EADC1.toInt())
            background = GradientDrawable().apply {
                cornerRadius = 12f
                setColor(if (t === cur) 0xFF293B55.toInt() else 0xFF202A39.toInt())
                if (t === cur) setStroke(1, 0xFF42648E.toInt())
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            ).apply { setMargins(4, 6, 4, 6) }
            layoutParams = lp
            setOnClickListener { switchTo(t) }
            setOnLongClickListener { confirmClose(t); true }
        })
    }

    private fun removeTab(t: Tab) { token++; t.session.close(); tabs.remove(t); if (cur === t) cur = null }

    private fun closeTab(t: Tab) {
        val wasCur = t === cur
        removeTab(t)
        if (wasCur) {
            if (tabs.isNotEmpty()) switchTo(tabs.last())
            else { adapter.setSession(null); title = "Big Editor"; status.text = "Open a file, project folder or ZIP from the menu" }
        }
        renderTabs()
    }

    private fun confirmClose(t: Tab) {
        if (t.session.edits.isEmpty()) return closeTab(t)
        AlertDialog.Builder(this).setTitle("Close ${t.session.name}?").setMessage("Unsaved edits are kept for crash recovery.")
            .setPositiveButton("Close") { _, _ -> closeTab(t) }.setNegativeButton("Cancel", null).show()
    }

    private fun reload(tab: Tab) { val uri = tab.session.uri; removeTab(tab); openUri(uri) }

    private fun displayName(uri: Uri): String = try {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) c.getString(idx) else null
        } ?: uri.lastPathSegment ?: "file"
    } catch (_: Exception) { uri.lastPathSegment ?: "file" }

    private fun updateStatus() {
        val s = session ?: return
        status.text = "%d lines · %.1f MB · %d edits%s".format(
            s.lineCount, s.size / 1048576.0, s.edits.size, if (s.scanning) " · indexing…" else "")
    }

    // ---------- editing
    private fun persist() {
        val s = session ?: return
        val str = Recovery.serialize(s); val f = Recovery.file(this, s.uri)
        io.execute { try { if (str == null) f.delete() else f.writeText(str) } catch (_: Exception) {} }
    }

    private fun afterEdit(pos: Int) { adapter.invalidate(pos); persist(); updateStatus(); renderTabs() }

    private fun editLine(pos: Int) {
        val s = session ?: return
        val cur = s.line(pos)
        val et = EditText(this).apply {
            setText(if (cur.deleted) "" else cur.text)
            typeface = Typeface.MONOSPACE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        et.addTextChangedListener(object : TextWatcher {   // auto indentation
            override fun beforeTextChanged(a: CharSequence?, st: Int, c: Int, d: Int) {}
            override fun afterTextChanged(e: Editable?) {}
            override fun onTextChanged(t: CharSequence?, st: Int, before: Int, count: Int) {
                if (t == null || before != 0 || count != 1 || t[st] != '\n') return
                val ls = t.toString().lastIndexOf('\n', st - 1) + 1
                val ind = t.substring(ls, st).takeWhile { it == ' ' || it == '\t' }
                if (ind.isNotEmpty()) et.post { et.text.insert(et.selectionStart, ind) }
            }
        })
        val d = AlertDialog.Builder(this).setTitle("Line ${pos + 1}  (Enter = new line)").setView(et)
            .setPositiveButton("Apply") { _, _ -> s.setEdit(pos, true, et.text.toString()); afterEdit(pos) }
            .setNeutralButton("Delete") { _, _ -> s.setEdit(pos, true, null); afterEdit(pos) }
        if (s.edits.containsKey(pos)) d.setNegativeButton("Revert") { _, _ -> s.setEdit(pos, false, null); afterEdit(pos) }
        else d.setNegativeButton("Cancel", null)
        d.show()
    }

    /** Full-document text editing for normal-sized files; the virtual line editor remains available for huge files. */
    private fun openFullTextEditor() {
        val tab = cur ?: return toast("Open a text file first")
        val s = tab.session
        if (s.edits.isNotEmpty()) return toast("Save or discard line edits before opening full-text mode")
        val max = 32L shl 20
        if (s.size > max) return toast("Full-text mode is limited to 32 MB to protect memory. Use line mode for this large file.")
        status.text = "Loading full text…"
        Thread {
            try {
                val text = contentResolver.openInputStream(s.uri)!!.use { String(it.readBytes(), Charsets.UTF_8) }
                ui.post {
                    if (cur !== tab) return@post
                    val dialog = Dialog(this, android.R.style.Theme_Material_NoActionBar)
                    val root = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setBackgroundColor(0xFF10151E.toInt())
                    }
                    val bar = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        setPadding(8, 6, 8, 6)
                        setBackgroundColor(0xFF202A39.toInt())
                    }
                    val editor = EditText(this).apply {
                        setText(text)
                        setTextColor(0xFFD6E2F5.toInt())
                        setHintTextColor(0xFF718096.toInt())
                        setBackgroundColor(0xFF10151E.toInt())
                        typeface = Typeface.MONOSPACE
                        textSize = 13f
                        gravity = android.view.Gravity.TOP or android.view.Gravity.START
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        isSingleLine = false
                        setPadding(12, 12, 12, 24)
                        setHorizontallyScrolling(true)
                        setSelection(0)
                    }
                    fun action(label: String, onClick: () -> Unit) {
                        val button = TextView(this)
                        button.setText(label)
                        button.textSize = 12f
                        button.gravity = android.view.Gravity.CENTER
                        button.setTextColor(Color.WHITE)
                        button.setPadding(10, 10, 10, 10)
                        button.background = GradientDrawable().apply {
                            cornerRadius = 10f
                            setColor(0xFF34445B.toInt())
                        }
                        button.setOnClickListener { onClick() }
                        bar.addView(button, LinearLayout.LayoutParams(0, 42, 1f))
                    }
                    action("Expand") {
                        val decor = dialog.window?.decorView
                        val hidden = (decor?.systemUiVisibility ?: 0) and ViewGroup.SYSTEM_UI_FLAG_FULLSCREEN != 0
                        decor?.systemUiVisibility = if (hidden) 0 else
                            (ViewGroup.SYSTEM_UI_FLAG_FULLSCREEN or ViewGroup.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                             ViewGroup.SYSTEM_UI_FLAG_HIDE_NAVIGATION or ViewGroup.SYSTEM_UI_FLAG_LAYOUT_STABLE)
                    }
                    action("Save") {
                        val updated = editor.text.toString()
                        try {
                            contentResolver.openOutputStream(s.uri, "wt")!!.use { it.write(updated.toByteArray(Charsets.UTF_8)) }
                            dialog.dismiss(); toast("Saved"); reload(tab)
                        } catch (e: Throwable) { toast("Save failed: ${e.message}") }
                    }
                    action("Close") { dialog.dismiss() }
                    root.addView(bar, LinearLayout.LayoutParams(-1, 54))
                    root.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f))
                    dialog.setContentView(root)
                    dialog.setOnShowListener {
                        dialog.window?.setLayout(-1, -1)
                        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                        editor.requestFocus()
                        editor.post {
                            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                            imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
                        }
                    }
                    dialog.show()
                    dialog.window?.setLayout(-1, -1)
                    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                }
            } catch (e: Throwable) { ui.post { toast("Could not load text: ${e.message}"); updateStatus() } }
        }.start()
    }

    private fun save() {
        val tab = cur ?: return toast("Nothing open")
        val s = tab.session
        if (s.edits.isEmpty()) return toast("No changes")
        if (s.scanning) return toast("Still indexing — try again in a moment")
        status.text = "Saving…"
        Thread {
            try {
                s.save(); Recovery.file(this, s.uri).delete(); Console.log("saved ${s.name}")
                ui.post { toast("Saved"); reload(tab) }
            } catch (e: Throwable) { ui.post { toast("Save failed: ${e.message}"); updateStatus() } }
        }.start()
    }

    // ---------- find / replace
    private fun findDialog() {
        if (session == null) return
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 16, 40, 0) }
        val f = EditText(this).apply { hint = "Find"; setText(lastQ); setSingleLine() }
        val r = EditText(this).apply { hint = "Replace with"; setSingleLine() }
        val re = CheckBox(this).apply { text = "Regex"; isChecked = lastRe }
        val cs = CheckBox(this).apply { text = "Match case"; isChecked = lastCs }
        listOf(f, r, re, cs).forEach { box.addView(it) }
        fun grab() { lastQ = f.text.toString(); lastRe = re.isChecked; lastCs = cs.isChecked }
        AlertDialog.Builder(this).setTitle("Find / Replace").setView(box)
            .setPositiveButton("Find") { _, _ -> grab(); doFind() }
            .setNeutralButton("Replace all") { _, _ -> grab(); doReplace(r.text.toString()) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun opts() = if (lastCs) emptySet() else setOf(RegexOption.IGNORE_CASE)

    private fun doFind() {
        val s = session ?: return
        if (lastQ.isEmpty()) return
        val test: (String) -> Boolean = try {
            if (lastRe) { val re = Regex(lastQ, opts()); { t -> re.containsMatchIn(t) } }
            else { val q = lastQ; val ic = !lastCs; { t -> t.contains(q, ignoreCase = ic) } }
        } catch (e: Exception) { toast("Bad regex"); return }
        val tok = ++token
        val from = lm.findFirstVisibleItemPosition() + 1
        status.text = "Searching…"
        Thread {
            val r = s.find(from, { tok != token }, test)
            ui.post {
                if (tok == token) {
                    if (r >= 0) lm.scrollToPositionWithOffset(r, 0) else if (r == -1) toast("Not found")
                    updateStatus()
                }
            }
        }.start()
    }

    private fun doReplace(repl: String) {
        val tab = cur ?: return
        val s = tab.session
        if (lastQ.isEmpty()) return
        val re = try { if (lastRe) Regex(lastQ, opts()) else Regex(Regex.escape(lastQ), opts()) }
        catch (e: Exception) { toast("Bad regex"); return }
        val rep = if (lastRe) repl else Regex.escapeReplacement(repl)
        status.text = "Replacing…"
        Thread {
            try {
                val n = s.replaceAll(re, rep); Recovery.file(this, s.uri).delete()
                ui.post { toast("$n lines changed"); reload(tab) }
            } catch (e: Throwable) { ui.post { toast("Replace failed: ${e.message}"); updateStatus() } }
        }.start()
    }

    // ---------- tools
    private fun readTextGuarded(s: FileSession): String? {
        if (s.edits.isNotEmpty()) { ui.post { toast("Save first") }; return null }
        if (s.size > MAX_TOOL) { ui.post { toast("Too large for this tool (max 32 MB)") }; return null }
        return contentResolver.openInputStream(s.uri)!!.use { String(it.readBytes(), Charsets.UTF_8) }
    }

    private fun rewrite(tr: (String) -> String) {
        val tab = cur ?: return
        val s = tab.session
        status.text = "Working…"
        Thread {
            try {
                val txt = readTextGuarded(s) ?: run { ui.post { updateStatus() }; return@Thread }
                val out = tr(txt)
                contentResolver.openOutputStream(s.uri, "wt")!!.use { it.write(out.toByteArray(Charsets.UTF_8)) }
                ui.post { reload(tab) }
            } catch (e: Throwable) { ui.post { toast("Failed: ${e.message}"); updateStatus() } }
        }.start()
    }

    private fun validate() {
        val s = session ?: return
        val ext = s.name.substringAfterLast('.', "").lowercase()
        Thread {
            try {
                val txt = readTextGuarded(s) ?: return@Thread
                val (err, line) = Tools.validate(ext, txt)
                ui.post {
                    if (err == null) toast("Syntax OK")
                    else AlertDialog.Builder(this).setTitle("Syntax check")
                        .setMessage(if (line >= 0) "Line ${line + 1}: $err" else err)
                        .setPositiveButton("OK", null)
                        .apply { if (line >= 0) setNeutralButton("Go to line") { _, _ -> lm.scrollToPositionWithOffset(line, 0) } }
                        .show()
                }
            } catch (e: Throwable) { ui.post { toast("Check failed: ${e.message}") } }
        }.start()
    }

    private fun preview() {
        val s = session ?: return
        Thread {
            try {
                val html = readTextGuarded(s) ?: return@Thread
                ui.post {
                    val d = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
                    val w = WebView(this)
                    w.settings.javaScriptEnabled = true
                    w.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                    d.setContentView(w, ViewGroup.LayoutParams(-1, -1)); d.show()
                }
            } catch (e: Throwable) { ui.post { toast("Preview failed: ${e.message}") } }
        }.start()
    }

    private fun saveEditor() {
        val tab = cur ?: return toast("Open a .save file first")
        val s = tab.session
        if (s.edits.isNotEmpty()) return toast("Save text edits first")
        if (s.size > (64L shl 20)) return toast("Too large for the save editor (max 64 MB)")
        SaveEditor.show(this, s.uri, s.name) { reload(tab) }
    }

    private fun consoleDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 0) }
        val out = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 11f; text = Console.dump() }
        val sv = ScrollView(this).apply { addView(out) }
        val inp = EditText(this).apply { hint = "JavaScript to run, e.g. 1+2" }
        box.addView(sv, LinearLayout.LayoutParams(-1, 600)); box.addView(inp)
        val web = WebView(this).apply { settings.javaScriptEnabled = true }
        AlertDialog.Builder(this).setTitle("Developer console").setView(box)
            .setPositiveButton("Run JS") { _, _ ->
                val code = inp.text.toString()
                web.evaluateJavascript(code) { r -> Console.log("JS> $code = $r"); consoleDialog() }
            }.setNegativeButton("Close", null).show()
    }

    // ---------- folders and zip
    private fun pickFolder() {
        pendingTree = { u ->
            val root = DocumentFile.fromTreeUri(this, u)
            if (root != null) { browserRoot = root; FolderBrowser(this, root, ::openUri).show() }
        }
        openTree.launch(null)
    }

    private fun exportAsk() {
        if (browserRoot == null) return toast("Open a project folder first")
        createZip.launch("project.zip")
    }

    private fun exportFolder(dest: Uri) {
        val root = browserRoot ?: return
        status.text = "Exporting ZIP…"
        Thread {
            try {
                contentResolver.openOutputStream(dest)!!.use { ZipTool.exportFolder(this, root, it) }
                ui.post { toast("Exported"); updateStatus() }
            } catch (e: Throwable) { ui.post { toast("Export failed: ${e.message}") } }
        }.start()
    }

    private fun showZip(zip: Uri) {
        Thread {
            try {
                val names = ZipTool.list(this, zip)
                ui.post {
                    val lv = ListView(this)
                    lv.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, names)
                    val dlg = AlertDialog.Builder(this).setTitle("ZIP: ${names.size} files").setView(lv)
                        .setPositiveButton("Close", null)
                        .setNeutralButton("Extract all…") { _, _ ->
                            pendingTree = { tree ->
                                val dir = DocumentFile.fromTreeUri(this, tree)
                                if (dir != null) Thread {
                                    val n = try { ZipTool.extractAll(this, zip, dir) } catch (e: Throwable) { -1 }
                                    ui.post { toast(if (n >= 0) "Extracted $n files" else "Extract failed") }
                                }.start()
                            }
                            openTree.launch(null)
                        }.create()
                    lv.setOnItemClickListener { _, _, pos, _ ->
                        val entry = names[pos]
                        val safe = ZipTool.safe(entry) ?: return@setOnItemClickListener toast("Unsafe path")
                        dlg.dismiss()
                        Thread {
                            val f = File(cacheDir, "zip/${zip.toString().hashCode()}/$safe")
                            try { ZipTool.extractOne(this, zip, entry, f); ui.post { openUri(Uri.fromFile(f)) } }
                            catch (e: Throwable) { ui.post { toast("Extract failed: ${e.message}") } }
                        }.start()
                    }
                    dlg.show()
                }
            } catch (e: Throwable) { ui.post { toast("Not a readable ZIP: ${e.message}") } }
        }.start()
    }

    private fun ask(title: String, number: Boolean, onOk: (String) -> Unit) {
        val et = EditText(this)
        if (number) et.inputType = InputType.TYPE_CLASS_NUMBER
        AlertDialog.Builder(this).setTitle(title).setView(et)
            .setPositiveButton("OK") { _, _ -> onOk(et.text.toString()) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
