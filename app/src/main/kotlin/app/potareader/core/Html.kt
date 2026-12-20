package app.potareader.core

/** HTML helpers and the single stylesheet every rendered document shares. */
object Html {

    fun esc(s: CharSequence): String {
        val sb = StringBuilder(s.length + 16)
        escTo(sb, s)
        return sb.toString()
    }

    fun escTo(sb: StringBuilder, s: CharSequence) {
        for (c in s) {
            when (c) {
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '&' -> sb.append("&amp;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                '\u0000' -> sb.append('\uFFFD')
                else -> sb.append(c)
            }
        }
    }

    /** Body layout presets. */
    enum class Layout(val cls: String) { PROSE("prose"), CODE("code-body"), GRID("grid-body"), MEDIA("media-body") }

    class Options(val dark: Boolean, val wrap: Boolean = true)

    fun page(title: String, body: CharSequence, layout: Layout, opts: Options): String {
        val sb = StringBuilder(body.length + CSS.length + 512)
        sb.append("<!DOCTYPE html><html class=\"")
        if (opts.dark) sb.append("dark ")
        if (opts.wrap) sb.append("wrap")
        sb.append("\"><head><meta charset=\"utf-8\">")
        sb.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
        sb.append("<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data: https://potareader.local; style-src 'unsafe-inline'; media-src https://potareader.local\">")
        sb.append("<title>").append(esc(title)).append("</title><style>").append(CSS).append("</style></head>")
        sb.append("<body class=\"").append(layout.cls).append("\">")
        sb.append(body)
        sb.append("</body></html>")
        return sb.toString()
    }

    fun note(text: String): String = "<div class=\"note\">${esc(text)}</div>"

    fun error(title: String, detail: String?): String = buildString {
        append("<div class=\"error\"><h2>").append(esc(title)).append("</h2>")
        if (!detail.isNullOrBlank()) append("<p>").append(esc(detail)).append("</p>")
        append("</div>")
    }

    private val CSS = """
:root{--bg:#fffdf9;--fg:#1f1a14;--muted:#73685b;--border:#e4dacb;--soft:#f6f0e7;--card:#fffaf2;--accent:#9a5b13;--th:#f2e8d8;--mark:#ffe28a;--markfg:#1f1a14;
--k:#a0369a;--s:#3f7d3a;--c:#8b8f99;--n:#9a5b00;--t:#c2413a;--a:#8a5a00;--p:#6b6258}
html.dark{--bg:#15120e;--fg:#ece4d8;--muted:#a69a8b;--border:#3a3229;--soft:#211c16;--card:#1b1712;--accent:#f0b566;--th:#2a231b;--mark:#7a5c12;--markfg:#fff6e0;
--k:#d38ee0;--s:#9ccc85;--c:#7f8590;--n:#e3a868;--t:#ef8a80;--a:#e6c07b;--p:#b3a796}
*{box-sizing:border-box}
html{background:var(--bg);color:var(--fg);-webkit-text-size-adjust:100%}
body{margin:0;padding:16px;font:16px/1.6 system-ui,-apple-system,Roboto,"Segoe UI",sans-serif;overflow-wrap:break-word}
a{color:var(--accent)}
img,svg,video{max-width:100%;height:auto}
mark{background:var(--mark);color:var(--markfg);border-radius:2px}
hr{border:0;border-top:1px solid var(--border);margin:1.5em 0}
h1,h2,h3,h4,h5,h6{line-height:1.25;margin:1.4em 0 .5em}
h1{font-size:1.75em}h2{font-size:1.4em}h3{font-size:1.2em}h4{font-size:1.05em}h5,h6{font-size:1em}
body>:first-child,.prose>:first-child{margin-top:0}
.prose{max-width:46em;margin:0 auto}
blockquote{margin:1em 0;padding:.2em 1em;border-left:4px solid var(--border);color:var(--muted)}
code,kbd,samp,pre{font-family:ui-monospace,"Roboto Mono","Droid Sans Mono","Cascadia Mono",monospace;font-size:.9em}
:not(pre)>code{background:var(--soft);padding:.1em .35em;border-radius:4px}
pre{background:var(--soft);padding:12px 14px;border-radius:8px;overflow-x:auto;line-height:1.45}
html.wrap .prose pre{white-space:pre-wrap;overflow-wrap:anywhere}
table{border-collapse:collapse;margin:1em 0}
.prose table{display:block;overflow-x:auto;max-width:100%}
th,td{border:1px solid var(--border);padding:6px 10px;vertical-align:top;text-align:left}
th{background:var(--th);font-weight:600}
td>p:first-child,th>p:first-child{margin-top:0}td>p:last-child,th>p:last-child{margin-bottom:0}
li.task{list-style:none}li.task input{margin:0 .45em 0 -1.3em}
td[align=right],th[align=right]{text-align:right}td[align=center],th[align=center]{text-align:center}
details{margin:1em 0}summary{cursor:pointer;color:var(--muted)}
.note{background:var(--soft);border-left:3px solid var(--accent);padding:8px 12px;margin:0 0 14px;color:var(--muted);font-size:14px;border-radius:4px}
.error{max-width:40em;margin:10vh auto;text-align:center;color:var(--muted)}
.error h2{color:var(--fg)}
.frontmatter{font-size:13px;color:var(--muted)}
/* code view */
body.code-body{padding:0}
.code-body .note{margin:12px}
.code{font:13px/1.55 ui-monospace,"Roboto Mono","Droid Sans Mono",monospace;margin:0;padding:10px 0 24px;counter-reset:ln;background:none;border-radius:0;white-space:pre;overflow-x:auto}
.code .l{display:block;position:relative;padding:0 14px 0 calc(var(--g,3ch) + 22px);min-height:1.55em}
.code .l::before{counter-increment:ln;content:counter(ln);position:absolute;left:0;width:calc(var(--g,3ch) + 8px);text-align:right;color:var(--muted);opacity:.6}
html.wrap .code{white-space:pre-wrap;overflow-wrap:anywhere}
.code .k{color:var(--k)}.code .s{color:var(--s)}.code .c{color:var(--c);font-style:italic}.code .n{color:var(--n)}
.code .t{color:var(--t)}.code .a{color:var(--a)}.code .b{color:var(--n);font-weight:600}.code .p{color:var(--p)}
.code .dp{color:var(--s)}.code .dm{color:var(--t)}.code .dh{color:var(--k)}
/* grid view (csv, sheets) */
body.grid-body{padding:0}
.grid-body .note,.grid-body h2,.grid-body .tabs{margin-left:12px;margin-right:12px}
.grid-body h2{margin-top:20px;font-size:1.1em}
table.grid{border-collapse:separate;border-spacing:0;font-size:14px;margin:0 0 24px;line-height:1.4}
.grid th,.grid td{border:0;border-right:1px solid var(--border);border-bottom:1px solid var(--border);padding:5px 9px;white-space:pre-wrap;max-width:28em;min-width:2.5em}
.grid thead th{position:sticky;top:0;background:var(--th);z-index:2;text-align:left}
.grid thead th.col{text-align:center;color:var(--muted);font-weight:500}
.grid .rn{position:sticky;left:0;background:var(--th);color:var(--muted);text-align:right;font-weight:500;z-index:1;font-variant-numeric:tabular-nums;min-width:0}
.grid thead .rn{z-index:3}
.grid td.num{text-align:right;font-variant-numeric:tabular-nums;white-space:nowrap}
.grid td.nw{white-space:nowrap}
.grid tbody tr:nth-child(even) td{background:var(--soft)}
html:not(.wrap) .grid td{white-space:pre;max-width:none}
.tabs{display:flex;flex-wrap:wrap;gap:6px;margin:12px 0}
.tabs a{padding:4px 12px;border:1px solid var(--border);border-radius:999px;text-decoration:none;color:var(--fg);font-size:14px}
/* documents */
.doc-table{display:block;overflow-x:auto;max-width:100%}
.li{display:flex;gap:.45em;margin:.25em 0}
.li .mk{flex:none;min-width:1.3em;text-align:right;color:var(--muted)}
.li>.tx{flex:1;min-width:0}
.sp{height:.6em}
.tab{display:inline-block;width:2em}
.title{font-size:2em;margin-bottom:.2em}
.subtitle{color:var(--muted);font-size:1.2em;margin-top:0}
.center{text-align:center}.right{text-align:right}.justify{text-align:justify}
.ph{display:inline-block;padding:2px 8px;border:1px dashed var(--border);border-radius:6px;color:var(--muted);font-size:13px}
.footnotes{font-size:.9em;color:var(--muted);border-top:1px solid var(--border);margin-top:2em;padding-top:.5em}
/* slides */
.slide{background:var(--card);border:1px solid var(--border);border-radius:14px;padding:18px 20px;margin:0 auto 18px;max-width:46em;box-shadow:0 1px 2px rgba(0,0,0,.05)}
.slide-no{font-size:12px;letter-spacing:.08em;text-transform:uppercase;color:var(--muted);margin-bottom:6px}
.slide h2{margin:.1em 0 .5em;font-size:1.35em}
.slide ul{padding-left:1.3em;margin:.4em 0}
.slide .notes{border-top:1px dashed var(--border);margin-top:12px;padding-top:8px;font-size:14px;color:var(--muted)}
/* media */
body.media-body{display:flex;align-items:center;justify-content:center;min-height:100vh;padding:12px;background-image:linear-gradient(45deg,var(--soft) 25%,transparent 25%),linear-gradient(-45deg,var(--soft) 25%,transparent 25%),linear-gradient(45deg,transparent 75%,var(--soft) 75%),linear-gradient(-45deg,transparent 75%,var(--soft) 75%);background-size:20px 20px;background-position:0 0,0 10px,10px -10px,-10px 0}
.media-body img{max-width:100%;max-height:100%}
/* hex */
.hex{font:12.5px/1.5 ui-monospace,"Roboto Mono",monospace;white-space:pre;overflow-x:auto;background:none;padding:12px}
.hex .o{color:var(--muted)}.hex .x{color:var(--fg)}.hex .ch{color:var(--s)}
/* epub */
.chapter{border-bottom:1px solid var(--border);padding-bottom:1.5em;margin-bottom:1.5em}
""".trimIndent()
}
