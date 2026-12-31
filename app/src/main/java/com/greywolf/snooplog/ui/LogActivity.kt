package com.greywolf.snooplog.ui

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.TextView
import com.greywolf.snooplog.CloudState
import com.greywolf.snooplog.Session
import com.greywolf.snooplog.SessionStore
import com.greywolf.snooplog.capture.Grabber
import com.greywolf.snooplog.capture.Live
import com.greywolf.snooplog.cloud.Uploader
import com.greywolf.snooplog.core.Fmt
import com.greywolf.snooplog.core.LogLine
import com.greywolf.snooplog.core.LogParser
import java.io.RandomAccessFile

/**
 * Shows a log: the live capture, a saved session, or a fresh grab. Rows are coloured by level; tap a row to see
 * all of it. The crown/bezel scrolls.
 */
class LogActivity : Activity() {
    companion object {
        const val EXTRA_SESSION = "session"
        const val EXTRA_LIVE = "live"
        const val EXTRA_GRAB = "grab"
        const val SHOW_MAX = 5000

        /** "18:50:01.123 I Tag: message" with the time faint and the tag bold. */
        fun format(l: LogLine): CharSequence {
            if (l.level == null) return l.raw
            val b = SpannableStringBuilder()
            val time = l.time.substringAfter(' ').trim()
            b.append(time, ForegroundColorSpan(Kit.FAINT), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            b.append(' ').append(l.level.letter).append(' ')
            val s = b.length
            b.append(l.tag); b.setSpan(StyleSpan(Typeface.BOLD), s, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            b.append(": ").append(l.msg)
            return b
        }

        /** The last [max] lines of a file, read from the end so big logs open fast. */
        fun tail(file: java.io.File, max: Int): List<String> {
            if (!file.exists()) return emptyList()
            RandomAccessFile(file, "r").use { f ->
                var pos = f.length(); val block = 64 * 1024
                var newlines = 0; var start = 0L
                val buf = ByteArray(block)
                outer@ while (pos > 0) {
                    val n = minOf(block.toLong(), pos).toInt(); pos -= n
                    f.seek(pos); f.readFully(buf, 0, n)
                    for (i in n - 1 downTo 0) if (buf[i] == '\n'.code.toByte()) {
                        newlines++
                        if (newlines > max) { start = pos + i + 1; break@outer }
                    }
                }
                val bytes = ByteArray((f.length() - start).toInt())
                f.seek(start); f.readFully(bytes)
                return String(bytes, Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }
            }
        }
    }

    private lateinit var list: WList
    private lateinit var header: LinearLayout
    private lateinit var footer: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var subView: TextView
    private val rows = Rows()
    private var sessionId: String? = null
    private var live = false
    private var follow = true
    private var confirmDelete = false
    private var wasLive = false
    private val h = Handler(Looper.getMainLooper())
    private var queued = false
    private val listener: () -> Unit = { if (!queued) { queued = true; h.postDelayed({ queued = false; refresh() }, 250) } }

    private fun dp(v: Float) = Kit.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.setBackgroundColor(Kit.BG)
        val w = resources.displayMetrics.widthPixels
        list = WList(this).apply {
            setPadding((w * 0.10f).toInt(), 0, (w * 0.10f).toInt(), 0); clipToPadding = false
            setOnItemClickListener { _, _, pos, _ -> rows.toggle(pos - headerViewsCount) }
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(v: AbsListView?, state: Int) { if (state != 0) updateFollow() }
                override fun onScroll(v: AbsListView?, first: Int, visible: Int, total: Int) {}
            })
            onRotary = { updateFollow() }
        }
        header = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, (w * 0.12f).toInt(), 0, dp(8f)) }
        titleView = Kit.text(this, "", 15f, Kit.TEXT, bold = true, center = true)
        subView = Kit.text(this, "", 11.5f, Kit.DIM, center = true)
        header.addView(titleView, Kit.lp()); header.addView(subView, Kit.lp(top = dp(3f)))
        footer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((w * 0.05f).toInt(), dp(10f), (w * 0.05f).toInt(), (w * 0.22f).toInt()) }
        list.addHeaderView(header, null, false)
        list.addFooterView(footer, null, false)
        list.adapter = rows
        setContentView(list)

        live = intent.getBooleanExtra(EXTRA_LIVE, false)
        sessionId = intent.getStringExtra(EXTRA_SESSION)
        when {
            intent.getBooleanExtra(EXTRA_GRAB, false) -> {
                titleView.text = "Grabbing\u2026"; subView.text = "Reading logcat"
                Grabber.grab(this) { s ->
                    if (isFinishing) return@grab
                    if (s == null) { titleView.text = "Grab failed"; subView.text = "logcat didn\u2019t answer" }
                    else { sessionId = s.id; load() }
                }
            }
            live -> { sessionId = Live.sessionId; refresh() }
            else -> load()
        }
    }

    override fun onStart() { super.onStart(); Live.addListener(listener); Uploader.addListener(listener) }
    override fun onStop() { Live.removeListener(listener); Uploader.removeListener(listener); super.onStop() }
    override fun onResume() { super.onResume(); list.requestFocus() }

    private fun updateFollow() {
        follow = list.lastVisiblePosition >= list.count - 2
    }

    private fun load() {
        val id = sessionId ?: return
        val store = SessionStore(this)
        Thread {
            val lines = tail(store.logFile(id), SHOW_MAX).map { LogParser.parse(it) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                rows.set(lines)
                refresh()
                if (live || Live.sessionId == id) list.setSelection(list.count - 1)
            }
        }.start()
    }

    private fun refresh() {
        if (isFinishing) return
        val id = sessionId
        val isLive = id != null && Live.sessionId == id || (live && Live.running)
        if (live && !Live.running && wasLive) { wasLive = false; load() }
        if (live && Live.running) {
            wasLive = true
            if (sessionId == null) sessionId = Live.sessionId
            rows.set(Live.recent())
            if (follow) list.post { list.setSelection(list.count - 1) }
        }
        val s: Session? = id?.let { SessionStore(this).get(it) }
        titleView.text = when {
            isLive -> "\u25CF Live"
            s != null -> s.title.substringBefore(" \u00b7 ")
            live -> "Live stopped"
            else -> titleView.text
        }
        val count = if (isLive) Live.lines.toLong() else s?.lineCount?.toLong() ?: rows.count.toLong()
        val shown = if (count > rows.count) " \u00b7 last ${Fmt.count(rows.count.toLong())}" else ""
        subView.text = buildString {
            append("${Fmt.count(count)} lines$shown")
            if (s != null && s.filters.isNotBlank()) append("\n").append(s.filters)
            if (count == 0L && !isLive && s != null) append("\nNothing matched the filters")
        }
        buildFooter(s, isLive)
    }

    private fun buildFooter(s: Session?, isLive: Boolean) {
        footer.removeAllViews()
        fun add(v: View) = footer.addView(v, Kit.lp(top = dp(8f)))
        if (isLive) {
            add(pillButton(this, "Stop live", color = 0xFF3A1416.toInt(), textColor = Kit.DANGER) { Live.stop(this) })
            add(pillButton(this, if (follow) "Following newest" else "Jump to newest") { follow = true; list.setSelection(list.count - 1); refresh() })
            return
        }
        if (s == null) return
        val busy = s.cloud == CloudState.UPLOADING
        add(pillButton(this, when (s.cloud) {
            CloudState.DONE -> "Send again"
            CloudState.UPLOADING -> "Sending\u2026"
            else -> "Send to cloud"
        }, primary = s.cloud != CloudState.DONE && !busy, sub = cloudLine(s)) {
            if (!busy) {
                if (s.cloud == CloudState.DONE) SessionStore(this).update(s.id) { it.copy(uploadedChunks = 0, cloud = CloudState.PENDING) }
                Uploader.enqueue(this, s.id)
            }
        })
        add(pillButton(this, if (confirmDelete) "Tap again to delete" else "Delete", textColor = Kit.DANGER,
            sub = if (confirmDelete) "From the watch and the cloud" else null) {
            if (!confirmDelete) { confirmDelete = true; refresh(); return@pillButton }
            if (s.cloud != CloudState.LOCAL) Uploader.deleteRemote(this, s.id)
            SessionStore(this).delete(s.id); finish()
        })
    }

    private inner class Rows : BaseAdapter() {
        private var items: List<LogLine> = emptyList()
        private val expanded = HashSet<Int>()
        fun set(l: List<LogLine>) { if (l.size < items.size) expanded.clear(); items = l; notifyDataSetChanged() }
        fun toggle(i: Int) { if (i !in items.indices) return; if (!expanded.add(i)) expanded.remove(i); notifyDataSetChanged() }
        override fun getCount() = items.size
        override fun getItem(i: Int) = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, convert: View?, parent: ViewGroup?): View {
            val t = (convert as? TextView) ?: TextView(this@LogActivity).apply {
                typeface = Kit.MONO; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); includeFontPadding = false
                setLineSpacing(0f, 1.08f); setPadding(dp(4f), dp(3f), dp(4f), dp(3f))
                background = Kit.pressable(context, 0x00000000, 8f)
            }
            val l = items[i]
            t.setTextColor(Kit.levelColor(l.level))
            t.text = format(l)
            t.maxLines = if (i in expanded) 60 else 3
            t.ellipsize = if (i in expanded) null else android.text.TextUtils.TruncateAt.END
            t.gravity = Gravity.START
            return t
        }
    }
}
