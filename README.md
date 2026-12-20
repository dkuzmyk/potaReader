<img src="art/icon-512.png" alt="potaReader icon: a potato reading an open book" width="96" align="right">

# potaReader

A lightweight, offline Android reader for almost any human-readable file: PDF, Word, Excel,
PowerPoint, OpenDocument, Markdown, JSON, CSV, RTF, EPUB, source code and plain text.

- **Small.** Built on plain platform views with no AndroidX, Compose or Material libraries.
  The only third-party dependency is [commonmark-java](https://github.com/commonmark/commonmark-java)
  for Markdown. Office formats are parsed by hand-written code.
- **Private.** The app has **no internet permission**, and documents never leave the phone.
  Rendered pages run with JavaScript disabled, and every external request is blocked.
- **Opens from anywhere.** Use the in-app file picker (Storage Access Framework, no storage
  permission needed), or choose potaReader from "Open with" or "Share" in any app. Tap a file
  in a file manager, pick potaReader and choose **Always**, and files of that type open in
  potaReader straight away from then on.

## Supported formats

| Family | Extensions | What you get |
|---|---|---|
| PDF | `.pdf` | Continuous scroll, pinch and double-tap zoom, page indicator, go to page, "dark pages" mode |
| Word | `.docx`, `.doc` | Headings, bold/italic/underline, real list numbering, tables with merged cells, images, links, footnotes, text boxes. `.doc` shows text and tables. |
| Excel | `.xlsx`, `.xls` | All sheets with tabs, shared strings, number/date/percent/currency formats, merged cells, cached formula results |
| PowerPoint | `.pptx`, `.ppt` | Slide cards with titles, bullets, tables, images and speaker notes |
| OpenDocument | `.odt`, `.ods`, `.odp` | Text, spreadsheets and presentations |
| Rich text | `.rtf` | Paragraphs, formatting, tables, embedded PNG/JPEG pictures |
| E-books | `.epub` | Chapters in reading order, with images |
| Markdown | `.md`, `.markdown`, … | GitHub-flavoured: tables, task lists, strikethrough, front matter. Source toggle. |
| Data | `.json`, `.jsonl`, `.csv`, `.tsv`, `.xml`, `.yaml`, `.toml`, `.ini`, … | JSON pretty-printed and highlighted; CSV/TSV as a sticky-header table with delimiter auto-detection |
| Code | 150+ extensions (`.kt`, `.py`, `.js`, `.sql`, `.sh`, `Dockerfile`, …) | Line numbers and lightweight syntax highlighting |
| Web | `.html`, `.svg` | Rendered safely (no scripts, no network) or as source |
| Text | `.txt`, `.log`, `.srt`, … and unknown text files | UTF-8 / UTF-16 / Windows-1252 auto-detected, wrap toggle |
| Other | `.zip`, images, binaries | ZIP contents listing, image viewer, hex dump |

Every text view supports find-in-document, text size, and dark mode (the app follows the system
theme). Files are detected by their content first, so wrong or missing extensions still work.

## Building

Requirements: JDK 17+ (21 recommended) and an Android SDK with platform 36.

```sh
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # minified with R8; signed with the debug key for local installs
./gradlew testDebugUnitTest  # JVM tests for every format converter
```

To render a folder of your own sample files to HTML for inspection:

```sh
POTA_SAMPLES=/path/to/samples POTA_OUT=/tmp/pota-out ./gradlew testDebugUnitTest
```

## How it works

```
app/src/main/kotlin/app/potareader/
├── MainActivity.kt        # Recent files + "Open file" (ACTION_OPEN_DOCUMENT)
├── ViewerActivity.kt      # Loads a URI, picks a viewer, search/share/menu
├── Support.kt             # Edge-to-edge insets, prefs, recents, content:// helpers
├── pdf/PdfViewer.kt       # PdfRenderer-based continuous viewer with zoom
├── core/                  # Pure JVM, unit-tested
│   ├── Detector.kt        # Magic bytes → extension → MIME → text sniffing
│   ├── Renderer.kt        # Dispatches a file to its converter, returns one HTML page
│   ├── Html.kt            # Shared stylesheet (light/dark), escaping
│   ├── Highlighter.kt     # Small multi-language syntax highlighter
│   └── TextDecode.kt      # Charset detection
└── formats/               # One converter per format family
    ├── DocxFormat.kt, XlsxFormat.kt, PptxFormat.kt, OdfFormat.kt
    ├── LegacyFormats.kt   # .doc / .xls / .ppt via the Cfb (OLE2) reader
    ├── RtfFormat.kt, TextFormats.kt (Markdown, JSON, CSV, EPUB, hex, zip)
    └── Grid.kt, XNode.kt, Zip.kt (shared helpers, number formats)
```

Non-PDF documents are converted to HTML on a background thread. The page is written to the cache
and served to a locked-down `WebView` through `shouldInterceptRequest`. PDFs are drawn page by
page with the platform `PdfRenderer` into an LRU bitmap cache.

The launcher icon comes from `art/gen_icon.py`, which writes `art/icon.svg` and the adaptive icon's
foreground and monochrome vectors from the same shapes. Run `python3 art/gen_icon.py` after
changing it.

## Limitations

- Legacy `.doc` files show text and tables but no formatting. Legacy `.ppt` files show text only.
- Spreadsheets show cached formula results; nothing is recalculated.
- Encrypted Office files and password-protected PDFs can't be opened.
- Very large files are truncated: text after 8 MB, sheets after 3,000 rows × 120 columns.
- PDF text search and selection aren't available, because the platform renderer doesn't expose
  text on older Android versions.

## License

potaReader is released under the [MIT License](LICENSE). It bundles
[commonmark-java](https://github.com/commonmark/commonmark-java), which is under the BSD 2-Clause
License.
