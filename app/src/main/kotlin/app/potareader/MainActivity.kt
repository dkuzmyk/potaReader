package app.potareader

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toolbar
import app.potareader.core.Kind

class MainActivity : Activity() {
    private lateinit var recents: RecentFiles
    private lateinit var list: ListView
    private lateinit var empty: View
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Edge.setup(this, findViewById(R.id.root))
        recents = RecentFiles(this)
        FileAccess.cleanup(this)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        toolbar.inflateMenu(R.menu.main)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_clear -> { recents.clear(); refresh(); true }
                R.id.action_about -> {
                    AlertDialog.Builder(this).setTitle(R.string.app_name).setMessage(R.string.about_body)
                        .setPositiveButton(R.string.ok, null).show()
                    true
                }
                else -> false
            }
        }

        list = findViewById(R.id.recent_list)
        empty = findViewById(R.id.empty)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ -> openViewer(Uri.parse(adapter.items[pos].uri)) }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            val e = adapter.items[pos]
            AlertDialog.Builder(this)
                .setMessage(getString(R.string.remove_from_recent, e.name))
                .setPositiveButton(R.string.remove) { _, _ -> recents.remove(e.uri); refresh() }
                .setNegativeButton(R.string.cancel, null)
                .show()
            true
        }
        findViewById<Button>(R.id.open_button).setOnClickListener { pickFile() }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        adapter.items = recents.list()
        adapter.notifyDataSetChanged()
        empty.visibility = if (adapter.items.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (adapter.items.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun pickFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_OPEN)
        } catch (e: Exception) {
            android.widget.Toast.makeText(this, R.string.no_app, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Platform Activity API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_OPEN || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
            // Not every provider offers persistable access; the file still opens now.
        }
        openViewer(uri)
    }

    private fun openViewer(uri: Uri) {
        startActivity(Intent(this, ViewerActivity::class.java).setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    private inner class Adapter : BaseAdapter() {
        var items: List<RecentFiles.Entry> = emptyList()
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: layoutInflater.inflate(R.layout.item_recent, parent, false)
            val e = items[position]
            val kind = try { Kind.valueOf(e.kind) } catch (_: Exception) { null }
            val badge = v.findViewById<TextView>(R.id.badge)
            badge.text = kind?.badge ?: e.name.substringAfterLast('.', "?").uppercase().take(4)
            (badge.background.mutate() as? GradientDrawable)?.setColor(RecentFiles.color(kind))
            v.findViewById<TextView>(R.id.name).text = e.name
            val parts = ArrayList<String>()
            kind?.let { parts.add(it.label) }
            if (e.size >= 0) parts.add(Formatter.formatShortFileSize(this@MainActivity, e.size))
            parts.add(DateUtils.getRelativeTimeSpanString(e.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString())
            v.findViewById<TextView>(R.id.meta).text = parts.joinToString(" · ")
            return v
        }
    }

    companion object {
        private const val REQ_OPEN = 1
    }
}
