package app.potareader.core

/**
 * A deliberately small, language-agnostic highlighter. It knows comments, strings, numbers and
 * keywords for common language families. That's enough to make code readable on a phone without
 * shipping a full grammar engine.
 */
object Highlighter {

    class Lang(
        val lineComments: List<String> = emptyList(),
        val blockComments: List<Pair<String, String>> = emptyList(),
        val strings: List<String> = listOf("\"", "'"),
        val keywords: Set<String> = emptySet(),
        val literals: Set<String> = emptySet(),
        val caseInsensitive: Boolean = false,
        /** JSON-style: a string followed by ':' is a key. */
        val keyStrings: Boolean = false,
        /** Treat `key =` / `key:` at line start as attributes (ini, yaml, toml, properties). */
        val lineKeys: Boolean = false,
    )

    private fun kw(s: String) = s.split(' ').filter { it.isNotEmpty() }.toSet()

    private val C_LITERALS = kw("true false null nil none undefined NaN Infinity True False None nullptr this self super")

    private val CLIKE_KW = kw(
        "abstract as async await break case catch class const continue default defer delete do else enum " +
            "export extends extern final finally for fun func function go goto if impl implements import in " +
            "instanceof interface internal is let match mod module mut namespace new object open operator " +
            "override package private protected pub public return sealed static struct switch synchronized " +
            "throw throws trait try type typealias typeof union unsafe use using val var virtual void " +
            "volatile when where while with yield char int long short float double bool boolean byte " +
            "string String unsigned signed auto inline constexpr template typename sizeof data lateinit " +
            "companion suspend crate dyn ref out readonly declare keyof never any unknown from select chan " +
            "map range fallthrough lambda elif except raise pass def global nonlocal del assert not and or " +
            "end begin then unless until loop require require_once include echo foreach endif endforeach"
    )
    private val PY_KW = kw(
        "and as assert async await break class continue def del elif else except finally for from global " +
            "if import in is lambda nonlocal not or pass raise return try while with yield match case print"
    )
    private val RUBY_KW = kw(
        "alias and begin break case class def defined do else elsif end ensure for if in module next not or " +
            "redo rescue retry return self super then undef unless until when while yield require attr_accessor " +
            "attr_reader puts lambda proc private protected public"
    )
    private val SH_KW = kw(
        "if then else elif fi case esac for while until do done in function return local export readonly " +
            "declare set unset shift exit source alias echo printf cd test eval exec trap"
    )
    private val SQL_KW = kw(
        "select from where and or not insert into values update set delete create table alter drop index " +
            "view join inner left right outer full cross on as group by order having limit offset union all " +
            "distinct case when then else end is null like in between exists primary key foreign references " +
            "default constraint unique check begin commit rollback transaction with recursive returning " +
            "integer int bigint smallint text varchar char boolean date timestamp real float double numeric " +
            "serial asc desc if replace trigger procedure function returns declare"
    )
    private val LUA_KW = kw("and break do else elseif end false for function goto if in local nil not or repeat return then true until while")
    private val HS_KW = kw("case class data default deriving do else foreign if import in infix infixl infixr instance let module newtype of then type where")
    private val PS_KW = kw("begin break catch class continue data do dynamicparam else elseif end exit filter finally for foreach from function if in param process return switch throw trap try until using var while")
    private val CSS_KW = kw("important media import supports keyframes font-face from to and not only screen print")

    private val CLIKE = Lang(listOf("//"), listOf("/*" to "*/"), listOf("\"", "'", "`"), CLIKE_KW, C_LITERALS)
    private val HASH = Lang(listOf("#"), emptyList(), listOf("\"", "'"), PY_KW, C_LITERALS)

    private val byExt: Map<String, Lang> by lazy {
        val m = HashMap<String, Lang>()
        val clike = listOf(
            "kt", "kts", "java", "groovy", "gradle", "scala", "sc", "c", "h", "cpp", "cc", "cxx", "hpp", "hh",
            "hxx", "ino", "m", "mm", "cs", "fs", "fsx", "js", "mjs", "cjs", "jsx", "ts", "tsx", "go", "rs",
            "swift", "dart", "zig", "v", "sv", "glsl", "vert", "frag", "hlsl", "wgsl", "cu", "sol", "proto",
            "qml", "jsonnet", "vue", "svelte", "astro", "prisma", "d", "cr", "nim", "kotlin",
        )
        clike.forEach { m[it] = CLIKE }
        m["php"] = Lang(listOf("//", "#"), listOf("/*" to "*/"), listOf("\"", "'"), CLIKE_KW, C_LITERALS)
        val py = Lang(listOf("#"), emptyList(), listOf("\"\"\"", "'''", "\"", "'"), PY_KW, C_LITERALS)
        listOf("py", "pyw", "pyi", "bzl", "star", "gyp").forEach { m[it] = py }
        val rb = Lang(listOf("#"), listOf("=begin" to "=end"), listOf("\"", "'"), RUBY_KW, C_LITERALS)
        listOf("rb", "rake", "gemspec", "cr").forEach { m[it] = rb }
        val sh = Lang(listOf("#"), emptyList(), listOf("\"", "'", "`"), SH_KW, C_LITERALS)
        listOf("sh", "bash", "zsh", "fish", "ksh", "dockerfile", "makefile", "mk", "awk", "tcl", "env", "pl", "pm", "r", "jl", "ex", "exs", "nix", "cmake", "tf", "tfvars", "hcl", "coffee", "gitignore", "dockerignore", "gitattributes").forEach { m[it] = sh }
        m["ps1"] = Lang(listOf("#"), listOf("<#" to "#>"), listOf("\"", "'"), PS_KW, C_LITERALS, caseInsensitive = true)
        m["psm1"] = m["ps1"]!!
        m["psd1"] = m["ps1"]!!
        m["bat"] = Lang(listOf("rem ", "REM ", "::"), emptyList(), listOf("\""), kw("echo set if else goto call exit for in do not exist defined errorlevel setlocal endlocal shift pause"), emptySet(), caseInsensitive = true)
        m["cmd"] = m["bat"]!!
        m["sql"] = Lang(listOf("--", "#"), listOf("/*" to "*/"), listOf("'", "\"", "`"), SQL_KW, kw("true false null"), caseInsensitive = true)
        m["lua"] = Lang(listOf("--"), listOf("--[[" to "]]"), listOf("\"", "'"), LUA_KW, emptySet())
        m["hs"] = Lang(listOf("--"), listOf("{-" to "-}"), listOf("\""), HS_KW, kw("True False Nothing Just"))
        m["elm"] = m["hs"]!!
        val lisp = Lang(listOf(";"), emptyList(), listOf("\""), kw("def defn defmacro let fn if do cond when loop recur define lambda quote setq defun progn"), kw("nil true false t"))
        listOf("clj", "cljs", "cljc", "edn", "lisp", "el", "scm", "rkt").forEach { m[it] = lisp }
        val ml = Lang(emptyList(), listOf("(*" to "*)"), listOf("\""), kw("let in match with fun function type module open if then else rec and of begin end val"), kw("true false"))
        m["ml"] = ml; m["mli"] = ml
        m["erl"] = Lang(listOf("%"), emptyList(), listOf("\""), kw("case of end if receive after when fun try catch module export"), kw("true false"))
        m["hrl"] = m["erl"]!!
        m["tex"] = Lang(listOf("%"), emptyList(), emptyList(), emptySet(), emptySet())
        m["sty"] = m["tex"]!!; m["cls"] = m["tex"]!!; m["bib"] = m["tex"]!!
        val css = Lang(emptyList(), listOf("/*" to "*/"), listOf("\"", "'"), CSS_KW, emptySet())
        listOf("css", "less", "styl").forEach { m[it] = css }
        m["scss"] = Lang(listOf("//"), listOf("/*" to "*/"), listOf("\"", "'"), CSS_KW, emptySet())
        m["sass"] = m["scss"]!!
        val cfg = Lang(listOf("#", ";"), emptyList(), listOf("\"", "'"), emptySet(), kw("true false yes no on off null"), lineKeys = true)
        listOf("ini", "cfg", "conf", "properties", "toml", "editorconfig", "npmrc", "gitmodules", "reg", "inf", "service", "desktop").forEach { m[it] = cfg }
        val yaml = Lang(listOf("#"), emptyList(), listOf("\"", "'"), emptySet(), kw("true false yes no on off null ~"), lineKeys = true)
        m["yaml"] = yaml; m["yml"] = yaml
        m["graphql"] = Lang(listOf("#"), emptyList(), listOf("\"\"\"", "\""), kw("query mutation subscription fragment on type interface union enum input scalar schema extend implements directive"), kw("true false null"))
        m["gql"] = m["graphql"]!!
        m["pas"] = Lang(listOf("//"), listOf("{" to "}", "(*" to "*)"), listOf("'"), kw("begin end program unit uses var const type procedure function if then else while do for to repeat until case of record class"), kw("true false nil"), caseInsensitive = true)
        m["vb"] = Lang(listOf("'"), emptyList(), listOf("\""), kw("dim as if then else end sub function class module public private return for next each in while loop select case new"), kw("true false nothing"), caseInsensitive = true)
        m["f"] = Lang(listOf("!"), emptyList(), listOf("'", "\""), kw("program end subroutine function module use implicit none integer real character logical do if then else call return"), emptySet(), caseInsensitive = true)
        m["f90"] = m["f"]!!; m["f95"] = m["f"]!!
        m["asm"] = Lang(listOf(";", "#"), emptyList(), listOf("\"", "'"), emptySet(), emptySet())
        m["s"] = m["asm"]!!
        m["vhd"] = Lang(listOf("--"), emptyList(), listOf("\""), kw("entity architecture is begin end port in out signal process if then else library use"), emptySet(), caseInsensitive = true)
        m["vhdl"] = m["vhd"]!!
        m
    }

    val JSON = Lang(listOf("//"), listOf("/*" to "*/"), listOf("\""), emptySet(), setOf("true", "false", "null"), keyStrings = true)

    fun langFor(ext: String): Lang? = byExt[ext]

    fun isMarkup(ext: String) = ext in setOf(
        "xml", "html", "htm", "xhtml", "svg", "xsd", "xsl", "xslt", "plist", "rss", "atom", "kml", "gpx",
        "xaml", "csproj", "vbproj", "vcxproj", "fsproj", "props", "targets", "resx", "nuspec", "opml", "storyboard",
        "xib", "iml", "fxml", "ejs", "hbs", "mustache", "j2", "jinja", "twig", "liquid", "erb", "cshtml", "razor",
        "wsdl", "xliff", "xlf", "config", "manifest", "rdf", "owl", "dtd", "ttml", "graphml", "webloc", "xspf",
    )

    /** Accumulates HTML into per-line strings, closing and reopening spans at line breaks. */
    private class Lines {
        val out = ArrayList<String>()
        private val cur = StringBuilder()

        fun add(cls: String?, text: CharSequence) {
            var start = 0
            while (start <= text.length) {
                val nl = indexOf(text, '\n', start)
                val end = if (nl < 0) text.length else nl
                var seg = text.subSequence(start, end)
                if (seg.isNotEmpty() && seg[seg.length - 1] == '\r') seg = seg.subSequence(0, seg.length - 1)
                if (seg.isNotEmpty()) {
                    if (cls != null) cur.append("<span class=\"").append(cls).append("\">")
                    Html.escTo(cur, seg)
                    if (cls != null) cur.append("</span>")
                }
                if (nl < 0) break
                newline()
                start = nl + 1
            }
        }

        private fun indexOf(s: CharSequence, c: Char, from: Int): Int {
            for (i in from until s.length) if (s[i] == c) return i
            return -1
        }

        fun newline() {
            out.add(cur.toString())
            cur.setLength(0)
        }

        fun finish(): List<String> {
            out.add(cur.toString())
            return out
        }
    }

    /** Splits plain text into escaped lines with no colouring. */
    fun plainLines(text: String): List<String> {
        val l = Lines()
        l.add(null, text)
        return l.finish()
    }

    fun highlight(text: String, lang: Lang): List<String> {
        val l = Lines()
        val n = text.length
        var i = 0
        var plainStart = 0
        var atLineStart = true
        fun flushPlain(upTo: Int) {
            if (upTo > plainStart) l.add(null, text.subSequence(plainStart, upTo))
        }
        outer@ while (i < n) {
            val c = text[i]
            if (c == '\n') { atLineStart = true; i++; continue }
            // line keys (ini/yaml/toml): highlight "key" before '=' or ':' at start of line
            if (lang.lineKeys && atLineStart) {
                var j = i
                while (j < n && (text[j] == ' ' || text[j] == '\t' || text[j] == '-')) j++
                if (j < n && text[j] == '[') {
                    val close = text.indexOf(']', j)
                    val eol = text.indexOf('\n', j).let { if (it < 0) n else it }
                    if (close in j until eol) {
                        flushPlain(j)
                        l.add("t", text.subSequence(j, close + 1))
                        i = close + 1; plainStart = i; atLineStart = false; continue
                    }
                }
                var k = j
                while (k < n && text[k] != '=' && text[k] != ':' && text[k] != '\n' && text[k] != '#' && text[k] != ' ' ) k++
                var k2 = k
                while (k2 < n && text[k2] == ' ') k2++
                if (k > j && k2 < n && (text[k2] == '=' || (text[k2] == ':' && (k2 + 1 >= n || text[k2 + 1] == ' ' || text[k2 + 1] == '\n' || text[k2 + 1] == '\r')))) {
                    flushPlain(j)
                    l.add("a", text.subSequence(j, k))
                    i = k; plainStart = i; atLineStart = false; continue
                }
            }
            if (c != ' ' && c != '\t') atLineStart = false
            // block comments
            for ((open, close) in lang.blockComments) {
                if (text.startsWith(open, i)) {
                    val end = text.indexOf(close, i + open.length).let { if (it < 0) n else it + close.length }
                    flushPlain(i); l.add("c", text.subSequence(i, end)); i = end; plainStart = i
                    continue@outer
                }
            }
            for (lc in lang.lineComments) {
                if (text.startsWith(lc, i) && (lc != "#" || i == 0 || !text[i - 1].isLetterOrDigit())) {
                    val end = text.indexOf('\n', i).let { if (it < 0) n else it }
                    flushPlain(i); l.add("c", text.subSequence(i, end)); i = end; plainStart = i
                    continue@outer
                }
            }
            for (q in lang.strings) {
                if (text.startsWith(q, i)) {
                    var j = i + q.length
                    val multi = q.length == 3 || q == "`"
                    while (j < n) {
                        if (text[j] == '\\' && q != "'''" ) { j += 2; continue }
                        if (text.startsWith(q, j)) { j += q.length; break }
                        if (text[j] == '\n' && !multi) break
                        j++
                    }
                    if (j > n) j = n
                    var cls = "s"
                    if (lang.keyStrings) {
                        var k = j
                        while (k < n && (text[k] == ' ' || text[k] == '\t')) k++
                        if (k < n && text[k] == ':') cls = "a"
                    }
                    flushPlain(i); l.add(cls, text.subSequence(i, j)); i = j; plainStart = i
                    continue@outer
                }
            }
            if (c.isDigit() && (i == 0 || !isIdent(text[i - 1]))) {
                var j = i + 1
                while (j < n && (text[j].isLetterOrDigit() || text[j] == '.' || text[j] == '_')) j++
                flushPlain(i); l.add("n", text.subSequence(i, j)); i = j; plainStart = i
                continue
            }
            if (isIdentStart(c) && (i == 0 || !isIdent(text[i - 1]))) {
                var j = i + 1
                while (j < n && isIdent(text[j])) j++
                val word = text.substring(i, j)
                val w = if (lang.caseInsensitive) word.lowercase() else word
                val cls = when {
                    w in lang.keywords -> "k"
                    w in lang.literals || word in lang.literals -> "b"
                    else -> null
                }
                if (cls != null) { flushPlain(i); l.add(cls, word); plainStart = j }
                i = j
                continue
            }
            i++
        }
        flushPlain(n)
        return l.finish()
    }

    private fun isIdentStart(c: Char) = c.isLetter() || c == '_' || c == '$' || c == '@'
    private fun isIdent(c: Char) = c.isLetterOrDigit() || c == '_' || c == '$'

    /** Highlights XML/HTML: tags, attribute names and values, comments. */
    fun highlightMarkup(text: String): List<String> {
        val l = Lines()
        val n = text.length
        var i = 0
        var plainStart = 0
        fun flush(upTo: Int) { if (upTo > plainStart) l.add(null, text.subSequence(plainStart, upTo)) }
        while (i < n) {
            if (text[i] != '<') { i++; continue }
            when {
                text.startsWith("<!--", i) -> {
                    val end = text.indexOf("-->", i + 4).let { if (it < 0) n else it + 3 }
                    flush(i); l.add("c", text.subSequence(i, end)); i = end; plainStart = i
                }
                text.startsWith("<![CDATA[", i) -> {
                    val end = text.indexOf("]]>", i).let { if (it < 0) n else it + 3 }
                    flush(i); l.add("s", text.subSequence(i, end)); i = end; plainStart = i
                }
                i + 1 < n && (text[i + 1].isLetter() || text[i + 1] == '/' || text[i + 1] == '?' || text[i + 1] == '!') -> {
                    flush(i)
                    var j = i + 1
                    while (j < n && (text[j] == '/' || text[j] == '?' || text[j] == '!')) j++
                    while (j < n && !text[j].isWhitespace() && text[j] != '>' && text[j] != '/' && text[j] != '?') j++
                    l.add("t", text.subSequence(i, j))
                    // attributes
                    var k = j
                    while (k < n && text[k] != '>') {
                        val ch = text[k]
                        when {
                            ch == '"' || ch == '\'' -> {
                                val end = text.indexOf(ch, k + 1).let { if (it < 0) n else it + 1 }
                                l.add("s", text.subSequence(k, end)); k = end
                            }
                            ch.isLetter() || ch == '_' || ch == ':' -> {
                                var e = k + 1
                                while (e < n && (text[e].isLetterOrDigit() || text[e] in "-_:.")) e++
                                l.add("a", text.subSequence(k, e)); k = e
                            }
                            else -> { l.add("p", ch.toString()); k++ }
                        }
                    }
                    if (k < n) { l.add("t", ">"); k++ }
                    i = k; plainStart = i
                }
                else -> i++
            }
        }
        flush(n)
        return l.finish()
    }

    /** Colours unified-diff lines. */
    fun highlightDiff(text: String): List<String> {
        return plainLines(text).mapIndexed { _, line ->
            when {
                line.startsWith("+++") || line.startsWith("---") -> "<span class=\"dh\">$line</span>"
                line.startsWith("+") -> "<span class=\"dp\">$line</span>"
                line.startsWith("-") -> "<span class=\"dm\">$line</span>"
                line.startsWith("@@") -> "<span class=\"dh\">$line</span>"
                else -> line
            }
        }
    }
}
