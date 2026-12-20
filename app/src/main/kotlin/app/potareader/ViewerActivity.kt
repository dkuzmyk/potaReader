package app.potareader

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.Toolbar
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import app.potareader.core.Detected
import app.potareader.core.Detector
import app.potareader.core.Kind
import app.potareader.core.Renderer
import app.potareader.formats.ZipDoc
import app.potareader.pdf.PdfViewer
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.util.concurrent.Executors

class ViewerActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()

    private lateinit var toolbar: Toolbar
    private lateinit var content: FrameLayout
    private lateinit var progress: ProgressBar
    private lateinit var message: TextView
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchCount: TextView

    private var uri: Uri? = null
    private var info: FileAccess.Info? = null
    private var detected: Detected? = null
    private var localFile: File? = null
    private var htmlFile: File? = null
    private var webView: WebView? = null
    private var pdf: PdfViewer? = null
    private var showSource = false
    private var wrap = true
    @Volatile private var destroyed = false
    private var backCallback: Any? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_viewer)
        Edge.setup(this, findViewById(R.id.root))
        toolbar = findViewById(R.id.toolbar)
        content = findViewById(R.id.content)
        progress = findViewById(R.id.progress)
        message = findViewById(R.id.message)
        searchBar = findViewById(R.id.search_bar)
        searchInput = findViewById(R.id.search_input)
        searchCount = findViewById(R.id.search_count)

        toolbar.setNavigationOnClickListener { finish() }
        toolbar.inflateMenu(R.menu.viewer)
        toolbar.setOnMenuItemClickListener { onMenu(it) }
        setupSearch()
        updateMenu()

        wrap = Prefs.wrap(this)
        showSource = savedInstanceState?.getBoolean("source") ?: false
        load(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("source", showSource)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        load(intent)
    }

    override fun onDestroy() {
        destroyed = true
        pdf?.close()
        webView?.destroy()
        io.execute {
            localFile?.delete()
            htmlFile?.delete()
        }
        io.shutdown()
        super.onDestroy()
    }

    // ---- loading -----------------------------------------------------------------------------

    private fun ui(block: () -> Unit) = runOnUiThread { if (!destroyed && !isFinishing) block() }

    private fun load(intent: Intent) {
        progress.visibility = View.VISIBLE
        message.visibility = View.GONE
        val sharedText = if (intent.action == Intent.ACTION_SEND && streamOf(intent) == null) intent.getStringExtra(Intent.EXTRA_TEXT) else null
        val target = if (intent.action == Intent.ACTION_SEND) streamOf(intent) else intent.data
        if (target == null && sharedText == null) { showMessage(getString(R.string.no_file)); return }
        uri = target
        io.execute {
            try {
                if (sharedText != null) {
                    val f = FileAccess.saveText(this, sharedText)
                    val name = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() } ?: "Shared text.txt"
                    info = FileAccess.Info(name, f.length(), "text/plain")
                    localFile = f
                    renderDocument(f, Detector.detect(f, name, "text/plain"))
                    return@execute
                }
                val u = target!!
                val inf = FileAccess.query(this, u)
                info = inf
                ui { toolbar.title = inf.name }
                val head = FileAccess.readHead(this, u, 2048)
                if (FileAccess.isPdf(head)) {
                    openPdf(u, inf)
                    return@execute
                }
                val file = FileAccess.copyToCache(this, u, inf)
                localFile = file
                val det = Detector.detect(file, inf.name, inf.mime)
                if (det.kind == Kind.PDF) {
                    openPdfFile(file, inf)
                    return@execute
                }
                renderDocument(file, det)
            } catch (e: SecurityException) {
                ui { showMessage(getString(R.string.access_lost)); forgetRecent() }
            } catch (e: FileNotFoundException) {
                ui { showMessage(getString(R.string.not_found)); forgetRecent() }
            } catch (e: Throwable) {
                ui { showMessage(e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun streamOf(intent: Intent): Uri? = if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    } else intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri

    private fun forgetRecent() {
        uri?.let { RecentFiles(this).remove(it.toString()) }
    }

    private fun remember(kind: Kind) {
        val u = uri ?: return
        val inf = info ?: return
        if (u.scheme != "content" || !canReopenLater(u)) return
        RecentFiles(this).add(RecentFiles.Entry(u.toString(), inf.name, kind.name, inf.size, System.currentTimeMillis()))
    }

    /**
     * Files opened from another app ("Open with") usually come with a one-time grant that ends
     * with this screen. Only list a file in recents if we hold, or can take, lasting access to it;
     * otherwise tapping it later would just fail.
     */
    private fun canReopenLater(u: Uri): Boolean {
        val cr = contentResolver
        if (cr.persistedUriPermissions.any { it.uri == u && it.isReadPermission }) return true
        if (intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION == 0) return false
        return try {
            cr.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun renderDocument(file: File, det: Detected) {
        detected = det
        val name = info?.name ?: file.name
        val result = Renderer.render(Renderer.Request(file, name, det, showSource, wrap, Edge.isDark(this)))
        val out = File(cacheDir, "view-${System.identityHashCode(this)}.html")
        out.writeText(result.html)
        htmlFile = out
        ui {
            remember(det.kind)
            showWeb()
            updateMenu()
        }
    }

    private fun rerender() {
        val file = localFile ?: return
        val det = detected ?: return
        progress.visibility = View.VISIBLE
        io.execute {
            try { renderDocument(file, det) } catch (e: Throwable) { ui { showMessage(e.message ?: "Error") } }
        }
    }

    private fun openPdf(u: Uri, inf: FileAccess.Info) {
        // Permission problems surface here as SecurityException and are handled by load().
        val pfd = contentResolver.openFileDescriptor(u, "r") ?: throw FileNotFoundException()
        val doc = try {
            openPdfDoc(pfd)
        } catch (e: SecurityException) {
            ui { showMessage(getString(R.string.pdf_protected)) } // PdfRenderer's signal for encryption
            return
        } catch (e: Exception) {
            null // not seekable or a provider quirk: fall back to a local copy
        }
        if (doc != null) { showPdf(doc, inf); return }
        val file = FileAccess.copyToCache(this, u, inf)
        localFile = file
        openPdfFile(file, inf)
    }

    private fun openPdfFile(file: File, inf: FileAccess.Info) {
        try {
            showPdf(openPdfDoc(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)), inf)
        } catch (e: SecurityException) {
            ui { showMessage(getString(R.string.pdf_protected)) }
        } catch (e: Exception) {
            ui { showMessage(getString(R.string.pdf_broken)) }
        }
    }

    private fun openPdfDoc(pfd: ParcelFileDescriptor): PdfViewer.Doc = try {
        PdfViewer.open(pfd)
    } catch (e: Throwable) {
        try { pfd.close() } catch (_: Exception) {}
        throw e
    }

    private fun showPdf(doc: PdfViewer.Doc, inf: FileAccess.Info) {
        detected = Detected(Kind.PDF, "pdf")
        ui {
            remember(Kind.PDF)
            webView?.let { content.removeView(it); it.destroy() }
            webView = null
            val v = PdfViewer.create(this, doc)
            v.invert = Prefs.invertPdf(this)
            pdf = v
            content.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            progress.visibility = View.GONE
            toolbar.subtitle = resources.getQuantityString(R.plurals.pages, v.pageCount, v.pageCount)
            updateMenu()
        }
    }

    // ---- web view ----------------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebView(): WebView {
        webView?.let { return it }
        val wv = WebView(this)
        wv.setBackgroundColor(getColor(R.color.bg))
        wv.settings.apply {
            javaScriptEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            builtInZoomControls = true
            displayZoomControls = false
            loadWithOverviewMode = false
            useWideViewPort = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            textZoom = Prefs.textZoom(this@ViewerActivity)
            defaultTextEncodingName = "utf-8"
            mediaPlaybackRequiresUserGesture = true
        }
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                if (url.host == HOST) {
                    when (url.path) {
                        "/view.html" -> htmlFile?.takeIf { it.exists() }?.let {
                            return WebResourceResponse("text/html", "utf-8", FileInputStream(it))
                        }
                        "/raw" -> localFile?.takeIf { it.exists() }?.let {
                            val mime = if (detected?.kind == Kind.SVG) "image/svg+xml"
                            else ZipDoc.imageMime("x." + (detected?.ext ?: "")) ?: info?.mime ?: "application/octet-stream"
                            return WebResourceResponse(mime, null, FileInputStream(it))
                        }
                    }
                }
                if (url.scheme == "data") return null
                // Everything else (remote images, scripts…) is blocked: the app is offline by design.
                return WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.host == HOST) {
                    if (url.path != "/view.html") Toast.makeText(this@ViewerActivity, R.string.local_link, Toast.LENGTH_SHORT).show()
                    return url.path != "/view.html"
                }
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE))
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(this@ViewerActivity, R.string.no_app, Toast.LENGTH_SHORT).show()
                }
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                progress.visibility = View.GONE
            }
        }
        wv.setFindListener { active, count, done ->
            if (done) searchCount.text = if (count == 0) "0/0" else "${active + 1}/$count"
        }
        content.addView(wv, 0, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        webView = wv
        return wv
    }

    private fun showWeb() {
        message.visibility = View.GONE
        val wv = ensureWebView()
        wv.loadUrl("https://$HOST/view.html?v=${System.nanoTime()}")
    }

    private fun showMessage(text: String) {
        progress.visibility = View.GONE
        message.text = text
        message.visibility = View.VISIBLE
    }

    // ---- menu --------------------------------------------------------------------------------

    private fun updateMenu() {
        val menu = toolbar.menu
        val kind = detected?.kind
        val isPdf = kind == Kind.PDF
        val isWeb = kind != null && !isPdf
        menu.findItem(R.id.action_search).isVisible = isWeb
        menu.findItem(R.id.action_source).apply {
            isVisible = kind?.hasSource == true
            isChecked = showSource
        }
        menu.findItem(R.id.action_wrap).apply {
            isVisible = kind?.textual == true || kind == Kind.XLSX || kind == Kind.XLS || kind == Kind.ODS
            isChecked = wrap
        }
        menu.findItem(R.id.action_text_size).isVisible = isWeb
        menu.findItem(R.id.action_goto).isVisible = isPdf
        menu.findItem(R.id.action_invert).apply { isVisible = isPdf; isChecked = Prefs.invertPdf(this@ViewerActivity) }
        val external = uri != null
        menu.findItem(R.id.action_share).isVisible = external
        menu.findItem(R.id.action_open_with).isVisible = external
        menu.findItem(R.id.action_info).isVisible = kind != null
    }

    private fun onMenu(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_search -> openSearch()
            R.id.action_source -> { showSource = !showSource; rerender() }
            R.id.action_wrap -> { wrap = !wrap; Prefs.setWrap(this, wrap); rerender() }
            R.id.action_text_size -> textSizeDialog()
            R.id.action_goto -> goToPageDialog()
            R.id.action_invert -> {
                val v = !Prefs.invertPdf(this)
                Prefs.setInvertPdf(this, v)
                pdf?.invert = v
                updateMenu()
            }
            R.id.action_share -> uri?.let { u ->
                val send = Intent(Intent.ACTION_SEND).setType(info?.mime ?: "*/*").putExtra(Intent.EXTRA_STREAM, u)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startChooser(send, getString(R.string.share))
            }
            R.id.action_open_with -> uri?.let { u ->
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(u, info?.mime ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startChooser(view, getString(R.string.open_with))
            }
            R.id.action_info -> infoDialog()
            else -> return false
        }
        return true
    }

    private fun startChooser(intent: Intent, title: String) {
        try {
            startActivity(Intent.createChooser(intent, title))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.no_app, Toast.LENGTH_SHORT).show()
        }
    }

    private fun textSizeDialog() {
        val wv = webView ?: return
        val pad = (20 * resources.displayMetrics.density).toInt()
        val label = TextView(this).apply { textSize = 16f; setPadding(pad, pad / 2, pad, 0) }
        val bar = SeekBar(this).apply {
            max = 15 // 50% … 200% in steps of 10
            progress = ((wv.settings.textZoom - 50) / 10).coerceIn(0, 15)
            setPadding(pad, pad, pad, pad)
        }
        fun apply(p: Int) {
            val z = 50 + p * 10
            label.text = "$z%"
            wv.settings.textZoom = z
            Prefs.setTextZoom(this, z)
        }
        label.text = "${wv.settings.textZoom}%"
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) { if (fromUser) apply(progress) }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(label); addView(bar) }
        AlertDialog.Builder(this).setTitle(R.string.text_size).setView(box)
            .setPositiveButton(R.string.ok, null)
            .setNeutralButton("100%") { _, _ -> apply(5) }
            .show()
    }

    private fun goToPageDialog() {
        val v = pdf ?: return
        val pad = (20 * resources.displayMetrics.density).toInt()
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = getString(R.string.page_hint, v.pageCount)
            setText((v.currentPage() + 1).toString())
            selectAll()
        }
        val box = FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.go_to_page).setView(box)
            .setPositiveButton(R.string.ok) { _, _ -> input.text.toString().toIntOrNull()?.let { v.goToPage(it - 1) } }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
    }

    private fun infoDialog() {
        val inf = info ?: return
        val lines = ArrayList<String>()
        lines.add("Name: ${inf.name}")
        detected?.let { lines.add("Type: ${it.kind.label}") }
        if (inf.size >= 0) lines.add("Size: ${Formatter.formatFileSize(this, inf.size)} (${"%,d".format(inf.size)} bytes)")
        inf.mime?.let { lines.add("MIME: $it") }
        pdf?.let { lines.add("Pages: ${it.pageCount}") }
        uri?.authority?.let { lines.add("Source: $it") }
        AlertDialog.Builder(this).setTitle(R.string.file_info).setMessage(lines.joinToString("\n"))
            .setPositiveButton(R.string.ok, null).show()
    }

    // ---- search ------------------------------------------------------------------------------

    private fun setupSearch() {
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString().orEmpty()
                if (q.isEmpty()) { webView?.clearMatches(); searchCount.text = "" } else webView?.findAllAsync(q)
            }
        })
        searchInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                webView?.findNext(true); true
            } else false
        }
        findViewById<ImageButton>(R.id.search_next).setOnClickListener { webView?.findNext(true) }
        findViewById<ImageButton>(R.id.search_prev).setOnClickListener { webView?.findNext(false) }
        findViewById<ImageButton>(R.id.search_close).setOnClickListener { closeSearch() }
    }

    private fun openSearch() {
        searchBar.visibility = View.VISIBLE
        searchInput.requestFocus()
        getSystemService(InputMethodManager::class.java)?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
        if (Build.VERSION.SDK_INT >= 33 && backCallback == null) {
            val cb = OnBackInvokedCallback { closeSearch() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
            backCallback = cb
        }
    }

    private fun closeSearch() {
        searchBar.visibility = View.GONE
        searchInput.setText("")
        webView?.clearMatches()
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(searchInput.windowToken, 0)
        if (Build.VERSION.SDK_INT >= 33) {
            (backCallback as? OnBackInvokedCallback)?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
    }

    @Deprecated("Used below API 33 only")
    override fun onBackPressed() {
        if (searchBar.visibility == View.VISIBLE) closeSearch()
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    companion object {
        const val HOST = "potareader.local"
    }
}
