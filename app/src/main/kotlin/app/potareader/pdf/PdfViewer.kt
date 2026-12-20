package app.potareader.pdf

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.drawable.ColorDrawable
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import app.potareader.R
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Continuous-scroll PDF viewer on top of the platform [PdfRenderer]: no third-party code.
 * Zoom widens the page column inside a horizontal scroller and re-renders pages sharper.
 */
@SuppressLint("ViewConstructor")
class PdfViewer private constructor(
    context: Context,
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    private val sizes: List<FloatArray>,
    private val exec: ExecutorService,
) : FrameLayout(context) {

    /** Opened document, ready to be shown. Created off the main thread. */
    class Doc internal constructor(
        val pfd: ParcelFileDescriptor,
        val renderer: PdfRenderer,
        val sizes: List<FloatArray>,
        val exec: ExecutorService,
    )

    companion object {
        private const val MIN_ZOOM = 1f
        private const val MAX_ZOOM = 5f
        private const val MAX_PIXELS = 8_000_000

        /** Opens the PDF and measures every page. Call from a background thread. */
        fun open(pfd: ParcelFileDescriptor): Doc {
            val exec = Executors.newSingleThreadExecutor()
            val renderer = PdfRenderer(pfd)
            val sizes = ArrayList<FloatArray>(renderer.pageCount)
            for (i in 0 until renderer.pageCount) {
                val page = renderer.openPage(i)
                try {
                    sizes.add(floatArrayOf(page.width.toFloat().coerceAtLeast(1f), page.height.toFloat().coerceAtLeast(1f)))
                } finally {
                    page.close()
                }
            }
            return Doc(pfd, renderer, sizes, exec)
        }

        fun create(context: Context, doc: Doc) = PdfViewer(context, doc.pfd, doc.renderer, doc.sizes, doc.exec)

        private val INVERT = ColorMatrixColorFilter(
            ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)),
        )
    }

    val pageCount get() = sizes.size
    var invert = false
        set(value) { field = value; adapter.notifyDataSetChanged() }

    private val main = Handler(Looper.getMainLooper())
    private val hScroll = HorizontalScrollView(context)
    private val column = Column(context)
    private val list = ListView(context)
    private val indicator = TextView(context)
    private val adapter = PageAdapter()
    private var zoom = 1f
    private var viewportW = 0
    private var closed = false
    @Volatile private var firstVisible = 0
    @Volatile private var lastVisible = 0
    private val pending = HashSet<String>()
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 5).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val hideIndicator = Runnable { indicator.animate().alpha(0f).setDuration(250).start() }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    init {
        val gap = context.getColor(R.color.pdf_gap)
        setBackgroundColor(gap)
        hScroll.isFillViewport = true
        hScroll.isHorizontalScrollBarEnabled = true
        list.divider = ColorDrawable(gap)
        list.dividerHeight = dp(8f).toInt()
        list.setPadding(0, dp(8f).toInt(), 0, dp(8f).toInt())
        list.clipToPadding = false
        list.selector = ColorDrawable(Color.TRANSPARENT)
        list.isFastScrollEnabled = sizes.size > 20
        list.adapter = adapter
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {}
            override fun onScroll(view: AbsListView?, first: Int, visible: Int, total: Int) {
                firstVisible = first
                lastVisible = first + visible - 1
                updateIndicator()
            }
        })
        column.addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        hScroll.addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(hScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        indicator.setBackgroundResource(R.drawable.pill)
        indicator.setTextColor(context.getColor(R.color.bg))
        indicator.textSize = 13f
        indicator.setPadding(dp(14f).toInt(), dp(6f).toInt(), dp(14f).toInt(), dp(6f).toInt())
        indicator.alpha = 0f
        addView(indicator, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).also {
            it.bottomMargin = dp(20f).toInt()
        })
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && w != viewportW) {
            viewportW = w
            applyColumnWidth()
        }
    }

    private fun applyColumnWidth() {
        column.requestLayout()
        adapter.notifyDataSetChanged()
    }

    /** HorizontalScrollView measures children with UNSPECIFIED width, so force ours. */
    private inner class Column(ctx: Context) : FrameLayout(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = (viewportW * zoom).toInt().coerceAtLeast(1)
            super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), heightMeasureSpec)
        }
    }

    private fun updateIndicator() {
        if (sizes.isEmpty()) return
        val page = (firstVisible + 1).coerceAtMost(sizes.size)
        indicator.text = "$page / ${sizes.size}"
        indicator.animate().cancel()
        indicator.alpha = 1f
        main.removeCallbacks(hideIndicator)
        main.postDelayed(hideIndicator, 1200)
    }

    fun currentPage() = firstVisible

    fun goToPage(index: Int) {
        list.setSelection(index.coerceIn(0, sizes.size - 1))
    }

    // ---- rendering -----------------------------------------------------------------------------

    /** Bitmap width for the current zoom, capped by a pixel budget per page. */
    private fun targetWidth(page: Int): Int {
        val w = (viewportW * zoom).toInt().coerceAtLeast(1)
        val s = sizes[page]
        val maxW = Math.sqrt(MAX_PIXELS * s[0] / s[1].toDouble()).toInt()
        // Round to 64px buckets so tiny width changes reuse cached bitmaps.
        return (minOf(w, maxW) / 64 * 64).coerceAtLeast(64)
    }

    private fun key(page: Int, w: Int) = "$page@$w"

    private fun request(page: Int) {
        if (closed || page !in sizes.indices || viewportW == 0) return
        val w = targetWidth(page)
        val k = key(page, w)
        if (cache.get(k) != null || !pending.add(k)) return
        exec.execute {
            val wanted = page in (firstVisible - 2)..(lastVisible + 2)
            val bmp = if (closed || !wanted) null else try {
                val s = sizes[page]
                val h = (w * s[1] / s[0]).toInt().coerceAtLeast(1)
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                b.eraseColor(Color.WHITE)
                val p = renderer.openPage(page)
                try { p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) } finally { p.close() }
                b
            } catch (t: Throwable) {
                null
            }
            main.post {
                pending.remove(k)
                if (bmp != null && !closed) {
                    cache.put(k, bmp)
                    for (i in 0 until list.childCount) {
                        val v = list.getChildAt(i) as? PageView ?: continue
                        if (v.page == page) v.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    private fun anyCached(page: Int): Bitmap? {
        cache.get(key(page, targetWidth(page)))?.let { return it }
        return cache.snapshot().entries.firstOrNull { it.key.startsWith("$page@") }?.value
    }

    private inner class PageView(ctx: Context) : ImageView(ctx) {
        var page = -1

        init {
            scaleType = ScaleType.FIT_XY
        }

        fun bind(p: Int) {
            val changed = p != page
            page = p
            setBackgroundColor(if (invert) Color.BLACK else Color.WHITE)
            colorFilter = if (invert) INVERT else null
            contentDescription = "Page ${p + 1}"
            setImageBitmap(anyCached(p))
            if (changed) requestLayout()
            request(p)
            request(p + 1)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val s = sizes.getOrNull(page) ?: floatArrayOf(1f, 1.414f)
            setMeasuredDimension(w, (w * s[1] / s[0]).toInt())
        }
    }

    private inner class PageAdapter : BaseAdapter() {
        override fun getCount() = sizes.size
        override fun getItem(position: Int) = position
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView as? PageView ?: PageView(context).also {
                it.layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            v.bind(position)
            return v
        }
    }

    // ---- zoom ------------------------------------------------------------------------------------

    // Pinch is tracked directly as (current finger span / span at second touch-down). This is
    // robust to fast or coarse gestures where ScaleGestureDetector's slop/min-span thresholds
    // and incremental scale factors would leave the scale at ~1.
    private var pinching = false
    private var swallow = false
    private var pinchStart = 1f
    private var pinchTarget = 1f
    private var startSpan = 1f
    private var focusX = 0f
    private var focusY = 0f

    private fun span(ev: MotionEvent): Float =
        Math.hypot((ev.getX(0) - ev.getX(1)).toDouble(), (ev.getY(0) - ev.getY(1)).toDouble()).toFloat()

    private fun beginPinch(ev: MotionEvent) {
        pinching = true
        pinchStart = zoom
        pinchTarget = zoom
        startSpan = span(ev).coerceAtLeast(1f)
        focusX = (ev.getX(0) + ev.getX(1)) / 2f
        focusY = (ev.getY(0) + ev.getY(1)) / 2f
        hScroll.pivotX = focusX - hScroll.left
        hScroll.pivotY = focusY - hScroll.top
    }

    private fun updatePinch(ev: MotionEvent) {
        if (ev.pointerCount < 2) return
        pinchTarget = (pinchStart * span(ev) / startSpan).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val s = pinchTarget / pinchStart
        hScroll.scaleX = s
        hScroll.scaleY = s
    }

    private fun endPinch(commit: Boolean) {
        hScroll.scaleX = 1f
        hScroll.scaleY = 1f
        pinching = false
        if (commit) setZoom(pinchTarget, focusX, focusY)
    }

    private val tapDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            setZoom(if (zoom > 1.3f) 1f else 2.5f, e.x, e.y)
            return true
        }
    })

    private fun setZoom(newZoom: Float, fx: Float, fy: Float) {
        val f = newZoom / zoom
        if (Math.abs(f - 1f) < 0.02f) return
        // Anchor: the page under the focus point and the offset inside it.
        var anchorPos = list.firstVisiblePosition
        var offsetInPage = 0f
        for (i in 0 until list.childCount) {
            val c = list.getChildAt(i)
            if (fy >= c.top && fy < c.bottom + list.dividerHeight) {
                anchorPos = list.firstVisiblePosition + i
                offsetInPage = fy - c.top
                break
            }
        }
        val contentX = hScroll.scrollX + fx
        zoom = newZoom
        applyColumnWidth()
        column.post {
            list.setSelectionFromTop(anchorPos, (fy - offsetInPage * f).toInt())
            hScroll.scrollTo((contentX * f - fx).toInt().coerceAtLeast(0), 0)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val action = ev.actionMasked
        when (action) {
            MotionEvent.ACTION_POINTER_DOWN -> if (!pinching && ev.pointerCount == 2) beginPinch(ev)
            MotionEvent.ACTION_MOVE -> if (pinching) updatePinch(ev)
            MotionEvent.ACTION_POINTER_UP -> if (pinching) {
                // Only the first two pointers define the pinch; the lifting pointer is still in ev.
                if (ev.actionIndex <= 1) { updatePinch(ev); endPinch(commit = true) }
            }
            MotionEvent.ACTION_UP -> if (pinching) endPinch(commit = true)
            MotionEvent.ACTION_CANCEL -> if (pinching) endPinch(commit = false)
        }
        tapDetector.onTouchEvent(ev)
        if (pinching || ev.pointerCount > 1) {
            if (!swallow) {
                swallow = true
                val cancel = MotionEvent.obtain(ev)
                cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
            }
            return true
        }
        if (swallow) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) swallow = false
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    fun close() {
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null)
        exec.execute {
            try { renderer.close() } catch (_: Exception) {}
            try { pfd.close() } catch (_: Exception) {}
        }
        exec.shutdown()
        cache.evictAll()
    }
}
