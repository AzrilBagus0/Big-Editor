package com.example.bigeditor

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan

/** Lightweight per-line syntax highlighter (no multi-line state, so it stays O(1) memory on huge files). */
object Highlighter {
    class Lang(
        val kw: Set<String>, val lineComments: List<String> = emptyList(), val blockComment: Boolean = false,
        val ignoreCase: Boolean = false, val tags: Boolean = false, val ini: Boolean = false, val md: Boolean = false)

    private fun w(v: String) = v.split(' ').toSet()
    private val JS = w("var let const function return if else for while do switch case break continue new this class extends import export from default try catch finally throw typeof instanceof in of async await yield true false null undefined")
    private val PY = w("def class return if elif else for while import from as with try except finally raise lambda pass break continue in is not and or None True False yield global nonlocal async await")
    private val RPY = PY + w("label menu jump call scene show hide define default init python image transform screen play stop queue pause window narrator")
    private val JAVA = w("public private protected static final class interface enum extends implements new return if else for while do switch case break continue try catch finally throw throws import package void int long double float boolean char byte short this super null true false abstract synchronized volatile instanceof")
    private val KT = w("fun val var class object interface when is in as if else for while do return break continue try catch finally throw import package override open private public protected internal data sealed companion init this super null true false suspend lateinit by it")
    private val C = w("int long double float char void short unsigned signed struct union enum typedef static const extern if else for while do switch case break continue return sizeof goto volatile register auto NULL true false")
    private val CPP = C + w("class namespace using template typename public private protected virtual new delete this nullptr try catch throw bool inline operator friend")
    private val CS = JAVA + w("namespace using var string readonly override virtual partial async await get set foreach out ref params object")
    private val PHP = w("function return if else elseif for foreach while do switch case break continue new class extends implements public private protected static echo print require include require_once include_once try catch finally throw null true false array isset empty use namespace")
    private val SQL = w("select from where insert into values update set delete create table alter drop index join inner left right outer on group by order having limit and or not null as distinct union primary key foreign references count sum avg min max like in between is")
    private val LUA = w("local function end if then else elseif for while do repeat until return break in and or not nil true false")
    private val YAML = w("true false null yes no")
    private val JSON = w("true false null")
    private val RUST = w("as break const continue crate else enum extern false fn for if impl in let loop match mod move mut pub ref return self Self static struct super trait true type unsafe use where while async await dyn i8 i16 i32 i64 u8 u16 u32 u64 usize isize f32 f64 bool char str")
    private val GO = w("break case chan const continue default defer else fallthrough for func go goto if import interface map package range return select struct switch type var bool byte complex64 complex128 error float32 float64 int int8 int16 int32 int64 rune string uint uint8 uint16 uint32 uint64 uintptr")
    private val RUBY = w("BEGIN END alias and begin break case class def defined do else elsif end ensure false for if in module next nil not or redo rescue retry return self super then true undef unless until when while yield")
    private val DART = w("abstract as assert async await break case catch class const continue covariant default deferred do dynamic else enum export extends extension external factory false final finally for Function get hide if implements import in interface is late library mixin new null on operator part required rethrow return set show static super switch sync this throw true try typedef var void while with yield")
    private val SHELL = w("if then else elif fi for while do done case esac function in select until time coproc")

    fun langFor(name: String): Lang? = when (name.substringAfterLast('.', "").lowercase()) {
        "html", "htm", "xml", "svg", "xsd", "xsl", "plist" -> Lang(emptySet(), tags = true)
        "css", "scss" -> Lang(emptySet(), blockComment = true)
        "js", "mjs", "ts" -> Lang(JS, listOf("//"), true)
        "json" -> Lang(JSON)
        "py", "pyw" -> Lang(PY, listOf("#"))
        "rpy" -> Lang(RPY, listOf("#"))
        "php" -> Lang(PHP, listOf("//", "#"), true)
        "java" -> Lang(JAVA, listOf("//"), true)
        "kt", "kts" -> Lang(KT, listOf("//"), true)
        "c", "h" -> Lang(C, listOf("//"), true)
        "cpp", "cc", "cxx", "hpp" -> Lang(CPP, listOf("//"), true)
        "cs" -> Lang(CS, listOf("//"), true)
        "ini", "cfg", "conf", "properties" -> Lang(emptySet(), listOf(";", "#"), ini = true)
        "yaml", "yml" -> Lang(YAML, listOf("#"))
        "sql" -> Lang(SQL, listOf("--"), true, ignoreCase = true)
        "lua" -> Lang(LUA, listOf("--"))
        "md", "markdown" -> Lang(emptySet(), md = true)
        "rs" -> Lang(RUST, listOf("//"), true)
        "go" -> Lang(GO, listOf("//"), true)
        "rb", "ruby" -> Lang(RUBY, listOf("#"))
        "dart" -> Lang(DART, listOf("//"), true)
        "sh", "bash", "zsh" -> Lang(SHELL, listOf("#"))
        "swift" -> Lang(w("class struct enum extension func let var if else guard switch case default for while repeat return break continue fallthrough import inout init deinit self Self super nil true false throws throw try catch async await actor protocol"), listOf("//"), true)
        "pl", "pm" -> Lang(w("my our local sub use package strict warnings if else elsif unless while until for foreach return last next redo die eval require"), listOf("#"))
        else -> null // plain-text fallback for every other extension
    }

    private const val KW = 0xFFB26BD6.toInt()
    private const val STR = 0xFFD2691E.toInt()
    private const val CM = 0xFF5E9C4B.toInt()
    private const val NUM = 0xFF2E86C1.toInt()
    private const val TAG = 0xFFD9534F.toInt()

    fun apply(t: String, lang: Lang?): CharSequence {
        if (lang == null || t.isEmpty() || t.length > 3000) return t
        val sp = SpannableString(t)
        val n = t.length
        fun color(a: Int, b: Int, c: Int) = sp.setSpan(ForegroundColorSpan(c), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (lang.md) {
            if (t.startsWith("#")) { color(0, n, KW); sp.setSpan(StyleSpan(Typeface.BOLD), 0, n, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            return sp
        }
        if (lang.ini && t.trimStart().startsWith("[")) color(0, n, KW)
        var i = 0
        while (i < n) {
            val c = t[i]
            if (lang.lineComments.any { t.startsWith(it, i) }) { color(i, n, CM); break }
            if (lang.blockComment && t.startsWith("/*", i)) {
                val e = t.indexOf("*/", i + 2); val end = if (e < 0) n else e + 2
                color(i, end, CM); i = end; continue
            }
            if (lang.tags && t.startsWith("<!--", i)) {
                val e = t.indexOf("-->", i + 4); val end = if (e < 0) n else e + 3
                color(i, end, CM); i = end; continue
            }
            if (lang.tags) {
                if (c == '<') {
                    val e = t.indexOf('>', i); val end = if (e < 0) n else e + 1
                    color(i, end, TAG)
                    var j = i
                    while (j < end) {
                        if (t[j] == '"' || t[j] == '\'') {
                            val q = t[j]; val e2 = t.indexOf(q, j + 1)
                            val se = if (e2 < 0 || e2 >= end) end else e2 + 1
                            color(j, se, STR); j = se
                        } else j++
                    }
                    i = end; continue
                }
                i++; continue
            }
            if (c == '"' || c == '\'' || c == '`') {
                var j = i + 1
                while (j < n && t[j] != c) { if (t[j] == '\\') j++; j++ }
                val end = minOf(j + 1, n); color(i, end, STR); i = end; continue
            }
            if (c.isDigit()) {
                var j = i; while (j < n && (t[j].isLetterOrDigit() || t[j] == '.')) j++
                color(i, j, NUM); i = j; continue
            }
            if (c.isLetter() || c == '_') {
                var j = i; while (j < n && (t[j].isLetterOrDigit() || t[j] == '_')) j++
                val word = t.substring(i, j)
                if (lang.kw.contains(if (lang.ignoreCase) word.lowercase() else word)) color(i, j, KW)
                i = j; continue
            }
            i++
        }
        return sp
    }
}
