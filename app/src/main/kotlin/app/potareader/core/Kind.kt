package app.potareader.core

/** Every kind of file potaReader knows how to show. */
enum class Kind(
    val label: String,
    /** Short badge text shown in the recent-files list. */
    val badge: String,
    /** True when a "view source" toggle makes sense (rendered vs. raw text). */
    val hasSource: Boolean = false,
    /** True when the content is plain text, so line wrapping applies. */
    val textual: Boolean = false,
) {
    PDF("PDF document", "PDF"),
    MARKDOWN("Markdown", "MD", hasSource = true, textual = true),
    JSON("JSON", "JSON", hasSource = true, textual = true),
    JSONL("JSON Lines", "JSONL", hasSource = true, textual = true),
    CSV("CSV table", "CSV", hasSource = true, textual = true),
    TSV("TSV table", "TSV", hasSource = true, textual = true),
    XML("XML", "XML", textual = true),
    HTML("HTML page", "HTML", hasSource = true, textual = true),
    SVG("SVG image", "SVG", hasSource = true, textual = true),
    CODE("Source code", "CODE", textual = true),
    TEXT("Plain text", "TXT", textual = true),
    DOCX("Word document", "DOCX"),
    DOC("Word 97–2003 document", "DOC"),
    XLSX("Excel workbook", "XLSX"),
    XLS("Excel 97–2003 workbook", "XLS"),
    PPTX("PowerPoint presentation", "PPTX"),
    PPT("PowerPoint 97–2003 presentation", "PPT"),
    ODT("OpenDocument text", "ODT"),
    ODS("OpenDocument spreadsheet", "ODS"),
    ODP("OpenDocument presentation", "ODP"),
    RTF("Rich Text document", "RTF"),
    EPUB("EPUB e-book", "EPUB"),
    IMAGE("Image", "IMG"),
    ARCHIVE("ZIP archive", "ZIP"),
    PROTECTED("Password-protected document", "LOCK"),
    BINARY("Binary file", "BIN"),
}

/** Result of sniffing a file: what it is, plus the extension used to pick a code highlighter. */
data class Detected(val kind: Kind, val ext: String)
