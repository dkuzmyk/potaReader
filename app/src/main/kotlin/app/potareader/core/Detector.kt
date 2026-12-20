package app.potareader.core

import app.potareader.formats.Cfb
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Works out what a file is from its magic bytes first, then its name, then its MIME type,
 * and finally by checking whether the bytes look like text.
 */
object Detector {

    private val MARKDOWN = setOf("md", "markdown", "mdown", "mkd", "mkdn", "mdwn", "mdx", "rmd", "qmd")
    private val JSON = setOf(
        "json", "geojson", "topojson", "webmanifest", "har", "jsonc", "json5", "ipynb", "gltf",
        "mcmeta", "babelrc", "eslintrc", "prettierrc", "jshintrc", "arb",
    )
    private val JSONL = setOf("jsonl", "ndjson", "jsonlines")
    private val XML = setOf(
        "xml", "xsd", "xsl", "xslt", "rss", "atom", "kml", "gpx", "plist", "wsdl", "xaml", "xliff",
        "xlf", "csproj", "vbproj", "vcxproj", "fsproj", "props", "targets", "resx", "nuspec", "opml",
        "tmx", "dae", "storyboard", "xib", "iml", "config", "manifest", "fxml", "xul", "rdf", "owl",
        "musicxml", "mxl", "sitemap", "webloc", "xspf", "x3d", "graphml", "ttml", "dtd",
    )
    private val HTML = setOf("html", "htm", "xhtml", "shtml", "xht")
    private val IMAGES = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "avif")
    private val TEXT = setOf(
        "txt", "text", "log", "out", "err", "nfo", "diz", "me", "1st", "asc", "srt", "vtt", "sub",
        "lrc", "rst", "adoc", "asciidoc", "org", "textile", "wiki", "mediawiki", "pod", "eml",
        "mbox", "ics", "ical", "vcf", "vcard", "lst", "todo", "cue", "m3u", "m3u8", "pls", "url",
        "desktop", "ass", "ssa", "sbv", "license", "readme", "changelog", "authors", "copying",
        "install", "news", "faq", "pem", "crt", "csr", "key", "pub", "rtx",
        "info", "man", "ms", "nroff", "troff", "dic", "aff", "po", "pot", "strings",
        "lock", "sum", "list", "pid",
    )
    /** Extensions that get syntax highlighting. */
    val CODE = setOf(
        "kt", "kts", "java", "groovy", "gradle", "scala", "sc", "c", "h", "cpp", "cc", "cxx", "hpp",
        "hh", "hxx", "ino", "m", "mm", "cs", "fs", "fsx", "vb", "js", "mjs", "cjs", "jsx", "ts",
        "tsx", "go", "rs", "swift", "dart", "php", "py", "pyw", "pyi", "rb", "rake", "gemspec",
        "pl", "pm", "lua", "r", "jl", "sh", "bash", "zsh", "fish", "ksh", "ps1", "psm1", "psd1",
        "bat", "cmd", "sql", "css", "scss", "sass", "less", "styl", "vue", "svelte", "yaml", "yml",
        "toml", "ini", "cfg", "conf", "properties", "env", "gitignore", "gitattributes",
        "gitmodules", "editorconfig", "npmrc", "dockerignore", "dockerfile", "makefile", "mk",
        "cmake", "proto", "graphql", "gql", "tf", "tfvars", "hcl", "nix", "ex", "exs", "erl",
        "hrl", "hs", "elm", "clj", "cljs", "cljc", "edn", "lisp", "el", "scm", "rkt", "ml", "mli",
        "v", "sv", "vhd", "vhdl", "asm", "s", "f", "f90", "f95", "pas", "d", "zig", "nim", "cr",
        "coffee", "awk", "tcl", "diff", "patch", "tex", "sty", "cls", "bib", "reg", "inf", "service",
        "glsl", "vert", "frag", "hlsl", "wgsl", "cu", "sol", "pro", "qml", "jsonnet", "bzl",
        "star", "pkl", "ron", "prisma", "http", "rest", "ejs", "hbs", "mustache", "j2", "jinja",
        "twig", "liquid", "erb", "haml", "pug", "razor", "cshtml", "astro",
    )

    /** Bare file names (no extension) that are known text formats, mapped to a highlighter key. */
    private val NAMED = mapOf(
        "makefile" to "makefile", "gnumakefile" to "makefile", "dockerfile" to "dockerfile",
        "containerfile" to "dockerfile", "gemfile" to "rb", "rakefile" to "rb", "podfile" to "rb",
        "vagrantfile" to "rb", "brewfile" to "rb", "jenkinsfile" to "groovy", "procfile" to "yaml",
        "build" to "bzl", "workspace" to "bzl", "cmakelists.txt" to "cmake", "justfile" to "makefile",
        "pipfile" to "toml", "cargo.lock" to "toml", "go.mod" to "go", "go.sum" to "txt",
        ".bashrc" to "sh", ".zshrc" to "sh", ".profile" to "sh", ".bash_profile" to "sh",
        ".gitconfig" to "ini", ".env" to "env",
    )

    fun extOf(name: String): String {
        val base = name.substringAfterLast('/').lowercase(Locale.ROOT)
        val dot = base.lastIndexOf('.')
        return if (dot >= 0 && dot < base.length - 1) base.substring(dot + 1) else ""
    }

    fun detect(file: File, name: String, mime: String?): Detected {
        val head = ByteArray(4096)
        val n = file.inputStream().use { input ->
            var total = 0
            while (total < head.size) {
                val r = input.read(head, total, head.size - total)
                if (r < 0) break
                total += r
            }
            total
        }
        val lowerName = name.substringAfterLast('/').lowercase(Locale.ROOT)
        val ext = extOf(name)

        // 1. Magic bytes.
        if (startsWith(head, n, "%PDF")) return Detected(Kind.PDF, ext)
        if (n >= 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
            (head[2] == 0x03.toByte() || head[2] == 0x05.toByte())
        ) {
            sniffZip(file)?.let { return Detected(it, ext) }
        }
        if (n >= 8 && head.copyOf(8).contentEquals(Cfb.SIGNATURE)) {
            sniffOle(file)?.let { return Detected(it, ext) }
        }
        if (startsWith(head, n, "{\\rtf")) return Detected(Kind.RTF, ext)
        if (n >= 8 && head[0] == 0x89.toByte() && startsWith(head.copyOfRange(1, n), n - 1, "PNG")) {
            return Detected(Kind.IMAGE, ext.ifEmpty { "png" })
        }
        if (n >= 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()) {
            return Detected(Kind.IMAGE, "jpg")
        }
        if (startsWith(head, n, "GIF8")) return Detected(Kind.IMAGE, "gif")
        if (n >= 12 && startsWith(head, n, "RIFF") && String(head, 8, 4, Charsets.ISO_8859_1) == "WEBP") {
            return Detected(Kind.IMAGE, "webp")
        }

        // 2. File name.
        NAMED[lowerName]?.let { return Detected(Kind.CODE, it) }
        when (ext) {
            "pdf" -> return Detected(Kind.PDF, ext)
            in MARKDOWN -> return Detected(Kind.MARKDOWN, ext)
            in JSONL -> return Detected(Kind.JSONL, ext)
            in JSON -> return Detected(Kind.JSON, ext)
            "csv" -> return Detected(Kind.CSV, ext)
            "tsv", "tab", "psv" -> return Detected(Kind.TSV, ext)
            "svg" -> return Detected(Kind.SVG, ext)
            in HTML -> return Detected(Kind.HTML, ext)
            in XML -> return Detected(Kind.XML, ext)
            in IMAGES -> return Detected(Kind.IMAGE, ext)
            "rtf" -> return Detected(Kind.RTF, ext)
            in CODE -> return Detected(Kind.CODE, ext)
            in TEXT -> return Detected(Kind.TEXT, ext)
        }
        if (lowerName.startsWith("readme") || lowerName.startsWith("license") ||
            lowerName.startsWith("changelog") || lowerName.startsWith("copying")
        ) return Detected(Kind.TEXT, ext)

        // 3. MIME type reported by the content provider.
        val m = mime?.lowercase(Locale.ROOT).orEmpty()
        when {
            m == "application/pdf" -> return Detected(Kind.PDF, ext)
            m == "text/markdown" || m == "text/x-markdown" -> return Detected(Kind.MARKDOWN, ext)
            m == "application/json" || m.endsWith("+json") -> return Detected(Kind.JSON, ext)
            m == "text/csv" || m == "text/comma-separated-values" -> return Detected(Kind.CSV, ext)
            m == "text/tab-separated-values" -> return Detected(Kind.TSV, ext)
            m == "text/html" || m == "application/xhtml+xml" -> return Detected(Kind.HTML, ext)
            m == "image/svg+xml" -> return Detected(Kind.SVG, ext)
            m == "text/xml" || m == "application/xml" || m.endsWith("+xml") -> return Detected(Kind.XML, ext)
            m == "text/rtf" || m == "application/rtf" -> return Detected(Kind.RTF, ext)
            m.startsWith("image/") && m.substringAfter('/') in setOf("png", "jpeg", "gif", "webp", "bmp", "avif") ->
                return Detected(Kind.IMAGE, ext)
        }

        // 4. Content sniffing.
        if (TextDecode.looksLikeText(head, n)) {
            val text = TextDecode.decode(head, n).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            return when {
                text.startsWith("<?xml") -> if (text.contains("<svg")) Detected(Kind.SVG, ext) else Detected(Kind.XML, ext)
                text.startsWith("<!DOCTYPE html", ignoreCase = true) || text.startsWith("<html", ignoreCase = true) ->
                    Detected(Kind.HTML, ext)
                (text.startsWith("{") || text.startsWith("[")) && looksLikeJson(text) -> Detected(Kind.JSON, ext)
                else -> Detected(Kind.TEXT, ext)
            }
        }
        if (m.startsWith("text/")) return Detected(Kind.TEXT, ext)
        return Detected(Kind.BINARY, ext)
    }

    private fun looksLikeJson(text: String): Boolean {
        val t = text.trimStart()
        if (t.length < 2) return false
        val second = t.substring(1).trimStart().firstOrNull() ?: return false
        return second == '"' || second == '{' || second == '[' || second == '}' || second == ']' ||
            second.isDigit() || second == '-' || t.startsWith("[t") || t.startsWith("[f") || t.startsWith("[n")
    }

    private fun sniffZip(file: File): Kind? = try {
        ZipFile(file).use { zip ->
            val mimetype = zip.getEntry("mimetype")?.let { e ->
                zip.getInputStream(e).use { String(it.readBytes().take(100).toByteArray(), Charsets.US_ASCII).trim() }
            }
            when {
                zip.getEntry("word/document.xml") != null -> Kind.DOCX
                zip.getEntry("xl/workbook.xml") != null -> Kind.XLSX
                zip.getEntry("ppt/presentation.xml") != null -> Kind.PPTX
                mimetype == "application/vnd.oasis.opendocument.text" ||
                    mimetype == "application/vnd.oasis.opendocument.text-template" -> Kind.ODT
                mimetype == "application/vnd.oasis.opendocument.spreadsheet" ||
                    mimetype == "application/vnd.oasis.opendocument.spreadsheet-template" -> Kind.ODS
                mimetype == "application/vnd.oasis.opendocument.presentation" ||
                    mimetype == "application/vnd.oasis.opendocument.presentation-template" -> Kind.ODP
                mimetype == "application/epub+zip" || zip.getEntry("META-INF/container.xml") != null -> Kind.EPUB
                else -> Kind.ARCHIVE
            }
        }
    } catch (e: Exception) {
        null
    }

    private fun sniffOle(file: File): Kind? = try {
        val cfb = Cfb(file.readBytes())
        when {
            cfb.has("EncryptedPackage") -> Kind.PROTECTED
            cfb.has("WordDocument") -> Kind.DOC
            cfb.has("Workbook") || cfb.has("Book") -> Kind.XLS
            cfb.has("PowerPoint Document") -> Kind.PPT
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    private fun startsWith(b: ByteArray, n: Int, s: String): Boolean {
        if (n < s.length) return false
        for (i in s.indices) if (b[i] != s[i].code.toByte()) return false
        return true
    }
}
