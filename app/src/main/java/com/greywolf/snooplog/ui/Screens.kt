package com.greywolf.snooplog.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.greywolf.snooplog.App
import com.greywolf.snooplog.CloudState
import com.greywolf.snooplog.Prefs
import com.greywolf.snooplog.Session
import com.greywolf.snooplog.SessionStore
import com.greywolf.snooplog.capture.Access
import com.greywolf.snooplog.capture.Live
import com.greywolf.snooplog.cloud.Uploader
import com.greywolf.snooplog.core.Fmt
import com.greywolf.snooplog.core.Level
import com.greywolf.snooplog.core.LogcatCommand
import com.greywolf.snooplog.core.Qr
import com.greywolf.snooplog.core.SyncCode
import com.greywolf.uplink.Uplink
import com.greywolf.uplink.UplinkMachine
import com.greywolf.uplink.UplinkState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A screen that redraws (at most 4 times a second) when live capture or uploads change. */
abstract class LiveScreen : Screen() {
    private val h = Handler(Looper.getMainLooper())
    private var queued = false
    private val l: () -> Unit = { if (!queued) { queued = true; h.postDelayed({ queued = false; if (!isFinishing) rebuild() }, 250) } }
    override fun onStart() { super.onStart(); Live.addListener(l); Uploader.addListener(l); rebuild() }
    override fun onStop() { Live.removeListener(l); Uploader.removeListener(l); super.onStop() }
}

fun cloudLine(s: Session): String = when (s.cloud) {
    CloudState.LOCAL -> "On watch only"
    CloudState.PENDING -> "Waiting to upload"
    CloudState.UPLOADING -> "Uploading\u2026"
    CloudState.DONE -> if (s.ended) "In the cloud" else "Uploading as it runs"
    CloudState.ERROR -> s.cloudError.ifBlank { "Upload failed" }
}

class HomeActivity : LiveScreen() {
    private val prefs by lazy { Prefs(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Access.hasReadLogs(this) && !prefs.setupShown) {
            prefs.setupShown = true
            startActivity(Intent(this, SetupActivity::class.java))
        }
    }

    override fun build() {
        val granted = Access.hasReadLogs(this)
        title("Snooplog")
        // status pill
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(dp(10f), dp(5f), dp(12f), dp(5f))
            background = Kit.pressable(ctx, Kit.CARD, 14f)
            isClickable = true; setOnClickListener { startActivity(Intent(ctx, SetupActivity::class.java)) }
        }
        pill.addView(Dot(this, if (granted) Kit.ACCENT else Kit.WARN), LinearLayout.LayoutParams(dp(7f), dp(7f)).apply { rightMargin = dp(6f) })
        pill.addView(Kit.text(this, if (granted) "All apps\u2019 logs" else "Own logs only \u00b7 set up", 11.5f, if (granted) Kit.DIM else Kit.WARN))
        col.addView(pill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(6f) })

        if (Live.running) {
            button("Stop live", color = 0xFF3A1416.toInt(), textColor = Kit.DANGER, sub = "\u25CF ${Fmt.count(Live.lines.toLong())} lines \u00b7 ${Fmt.bytes(Live.bytes)}") { Live.stop(this) }
            button("View live log") { startActivity(Intent(this, LogActivity::class.java).putExtra(LogActivity.EXTRA_LIVE, true)) }
        } else {
            button("Start live", primary = true, sub = "Keeps recording in the background") { startLive() }
        }
        button("Grab last ${prefs.grabLines}", sub = prefs.lastGrab.ifBlank { "Snapshot of recent lines" }) {
            startActivity(Intent(this, LogActivity::class.java).putExtra(LogActivity.EXTRA_GRAB, true))
        }
        button("Filters", sub = prefs.filter.summary()) { startActivity(Intent(this, FiltersActivity::class.java)) }
        val all = SessionStore(this).all()
        val waiting = all.count { it.cloud == CloudState.PENDING || it.cloud == CloudState.ERROR }
        button("Sessions", sub = "${all.size} saved" + if (waiting > 0) " \u00b7 $waiting to upload" else "") {
            startActivity(Intent(this, SessionsActivity::class.java)) }
        button("Cloud", sub = SyncCode.format(prefs.syncCode) + if (prefs.autoUpload) " \u00b7 auto" else " \u00b7 manual") {
            startActivity(Intent(this, CloudActivity::class.java)) }
        if (!granted) button("Setup", sub = "Read every app\u2019s logs") { startActivity(Intent(this, SetupActivity::class.java)) }
        val upd = if (Uplink.isInitialized && Uplink.state.hasUpdate) "New version waiting" else "v${App.VERSION}"
        button("Updates", sub = upd) { startActivity(Intent(this, UpdatesActivity::class.java)) }
        if (Live.lastError != null && !Live.running) note("Last live capture stopped: ${Live.lastError}", Kit.WARN)
    }

    private fun startLive() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        Live.start(this)
        startActivity(Intent(this, LogActivity::class.java).putExtra(LogActivity.EXTRA_LIVE, true))
    }
}

class SessionsActivity : LiveScreen() {
    private var confirmDeleteAll = false
    override fun build() {
        val store = SessionStore(this)
        val all = store.all()
        title("Sessions", if (all.isEmpty()) "Nothing saved yet" else "${all.size} on this watch")
        val waiting = store.needsUpload().size + all.count { it.stuck }
        if (waiting > 0) button("Upload pending ($waiting)", primary = true) {
            all.filter { it.cloud == CloudState.ERROR || it.cloud == CloudState.PENDING }.forEach { Uploader.enqueue(this, it.id) }
        }
        val fmt = SimpleDateFormat("MMM d HH:mm", Locale.US)
        for (s in all) {
            val live = Live.sessionId == s.id
            val lines = if (live) Live.lines.toLong() else s.lineCount.toLong()
            button(s.title.substringBefore(" \u00b7 "), sub = "${fmt.format(Date(s.startedAt))} \u00b7 ${Fmt.count(lines)} lines\n" +
                    (if (live) "\u25CF Recording" else cloudLine(s)),
                textColor = if (s.cloud == CloudState.ERROR) Kit.WARN else Kit.TEXT) {
                startActivity(Intent(this, LogActivity::class.java).putExtra(LogActivity.EXTRA_SESSION, s.id))
            }
        }
        if (all.isNotEmpty()) {
            button(if (confirmDeleteAll) "Tap again to delete all" else "Delete all on watch", textColor = Kit.DANGER,
                sub = "Cloud copies stay (30 days)") {
                if (confirmDeleteAll) { all.filter { it.id != Live.sessionId }.forEach { store.delete(it.id) }; confirmDeleteAll = false }
                else confirmDeleteAll = true
                rebuild()
            }
        }
    }
}

class FiltersActivity : Screen() {
    private val prefs by lazy { Prefs(this) }
    override fun build() {
        title("Filters", "For the next live start or grab")
        label("Lowest level")
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        for (l in Level.values()) {
            val sel = l == prefs.minLevel
            val t = Kit.text(this, l.letter.toString(), 14f, if (sel) Kit.ACCENT_INK else Kit.levelColor(l), bold = true, center = true).apply {
                gravity = Gravity.CENTER
                background = Kit.pressable(ctx, if (sel) Kit.ACCENT else Kit.CARD, 16f)
                isClickable = true; setOnClickListener { prefs.minLevel = l; rebuild() }
            }
            row.addView(t, LinearLayout.LayoutParams(0, dp(32f), 1f).apply { leftMargin = dp(2f); rightMargin = dp(2f) })
        }
        col.addView(row, Kit.lp(top = dp(6f)))
        note("${prefs.minLevel.label} and above", size = 11f)

        label("Tag or app package")
        field(prefs.tagOrPackage, "e.g. ActivityManager or com.app") { prefs.tagOrPackage = it }
        label("Text contains")
        field(prefs.text, "e.g. Exception") { prefs.text = it }

        label("Grab size")
        val sizes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        for (n in LogcatCommand.GRAB_SIZES) {
            val sel = n == prefs.grabLines
            val t = Kit.text(this, if (n >= 1000) "${n / 1000}k" else "$n", 12.5f, if (sel) Kit.ACCENT_INK else Kit.TEXT, bold = true, center = true).apply {
                gravity = Gravity.CENTER
                background = Kit.pressable(ctx, if (sel) Kit.ACCENT else Kit.CARD, 16f)
                isClickable = true; setOnClickListener { prefs.grabLines = n; rebuild() }
            }
            sizes.addView(t, LinearLayout.LayoutParams(0, dp(32f), 1f).apply { leftMargin = dp(2f); rightMargin = dp(2f) })
        }
        col.addView(sizes, Kit.lp(top = dp(6f)))
        note("Lines read before filtering", size = 11f)
        if (!prefs.filter.isEmpty) button("Clear filters") { prefs.clearFilters(); rebuild() }
    }

    private fun field(value: String, hint: String, onChange: (String) -> Unit) {
        val e = EditText(this).apply {
            setText(value); this.hint = hint; setHintTextColor(Kit.FAINT); setTextColor(Kit.TEXT); textSize = 13f
            isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_DONE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            background = Kit.rounded(Kit.CARD, dp(14f).toFloat(), dp(1f), Kit.LINE)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { onChange(s?.toString() ?: "") }
            })
        }
        col.addView(e, Kit.lp(top = dp(6f)))
    }
}

class CloudActivity : LiveScreen() {
    private val prefs by lazy { Prefs(this) }
    private var confirmNew = false
    private var entering = false

    override fun build() {
        title("Cloud")
        toggle("Auto-upload", prefs.autoUpload, "Every session, as it\u2019s saved") { prefs.autoUpload = it; rebuild() }
        label("Sync code")
        col.addView(Kit.text(this, SyncCode.format(prefs.syncCode), 19f, Kit.ACCENT, mono = true, center = true).apply {
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(11, 19, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }, Kit.lp(top = dp(6f)))
        note("Type it at\n${App.VIEWER_URL.removePrefix("https://").trimEnd('/')}", size = 10.5f)
        button("Show QR", primary = true, sub = "Opens the viewer with your code") { startActivity(Intent(this, QrActivity::class.java)) }
        val store = SessionStore(this)
        val waiting = store.all().count { it.cloud == CloudState.PENDING || it.cloud == CloudState.ERROR }
        if (waiting > 0) button("Upload pending ($waiting)") {
            store.all().filter { it.cloud == CloudState.PENDING || it.cloud == CloudState.ERROR }.forEach { Uploader.enqueue(this, it.id) }
        }
        if (entering) {
            label("Use another code")
            val e = EditText(this).apply {
                hint = "XXXX-XXXX-XXXX"; setHintTextColor(Kit.FAINT); setTextColor(Kit.TEXT); textSize = 14f; typeface = Kit.MONO
                isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_DONE; gravity = Gravity.CENTER
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                background = Kit.rounded(Kit.CARD, dp(14f).toFloat(), dp(1f), Kit.LINE); setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            }
            col.addView(e, Kit.lp(top = dp(6f)))
            val msg = note("Same code on two watches = one cloud list", size = 11f)
            button("Save code", primary = true) {
                val c = e.text.toString()
                if (SyncCode.isValid(c)) { prefs.syncCode = c; entering = false; rebuild() }
                else { msg.text = "That isn\u2019t a 12-character code"; msg.setTextColor(Kit.WARN) }
            }
            button("Cancel") { entering = false; rebuild() }
        } else {
            button("Use another code", sub = "From another install") { entering = true; rebuild() }
        }
        button(if (confirmNew) "Tap again: new code" else "New code", textColor = Kit.DANGER,
            sub = "Deletes this code\u2019s cloud logs") {
            if (!confirmNew) { confirmNew = true; rebuild(); return@button }
            val old = prefs.syncCode
            Thread { runCatching { Uploader.api.deleteAll(old) } }.start()
            prefs.syncCode = SyncCode.generate()
            SessionStore(this).all().forEach { s -> SessionStore(this).update(s.id) { it.copy(cloud = CloudState.LOCAL, uploadedChunks = 0) } }
            confirmNew = false; rebuild()
        }
        note("Cloud logs are deleted 30 days after their last upload. Anyone with the code can read them.", Kit.FAINT, size = 10.5f)
    }
}

class QrActivity : android.app.Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val code = Prefs(this).syncCode
        setContentView(QrView(this, SyncCode.viewerLink(App.VIEWER_URL, code), SyncCode.format(code)).apply { setOnClickListener { finish() } })
    }
}

/** The viewer link as a QR code in a white rounded square that fits inside the round screen, code underneath. */
class QrView(ctx: android.content.Context, link: String, private val caption: String) : View(ctx) {
    val qr = Qr.encode(link)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    init { setBackgroundColor(Kit.BG) }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val side = minOf(w, h) * 0.60f
        val left = (w - side) / 2; val top = (h - side) / 2 - h * 0.04f
        p.color = 0xFFFFFFFF.toInt()
        c.drawRoundRect(RectF(left, top, left + side, top + side), side * 0.06f, side * 0.06f, p)
        val quiet = 2
        val cell = side / (qr.size + quiet * 2)
        p.color = 0xFF000000.toInt()
        for (y in 0 until qr.size) for (x in 0 until qr.size) if (qr[x, y]) {
            val l = left + (x + quiet) * cell; val t = top + (y + quiet) * cell
            c.drawRect(l, t, l + cell + 0.5f, t + cell + 0.5f, p)
        }
        p.color = Kit.DIM; p.textSize = Kit.dp(context, 11f).toFloat(); p.textAlign = Paint.Align.CENTER
        c.drawText("Scan to open your logs", w / 2, top - Kit.dp(context, 8f), p)
        p.color = Kit.ACCENT; p.typeface = Kit.MONO; p.textSize = Kit.dp(context, 13f).toFloat()
        c.drawText(caption, w / 2, top + side + Kit.dp(context, 20f), p)
        p.typeface = null
    }
}

class SetupActivity : Screen() {
    override fun onResume() { super.onResume(); rebuild() }
    override fun build() {
        val granted = Access.hasReadLogs(this)
        title("Setup", if (granted) "\u2713 Reading all apps\u2019 logs" else "Snooplog sees only its own logs")
        if (granted) {
            note("All set. When a capture starts, Android may ask \u201CAllow access to all device logs?\u201D \u2014 tap Allow.", Kit.TEXT)
        } else {
            note("Android lets an app read other apps\u2019 logs only after a one-time grant over ADB. In your sideloader\u2019s ADB shell or custom command box, run:", Kit.TEXT)
        }
        if (!granted) {
            codeBox(Access.GRANT_CMD)
            note("If the box already runs \u201Cadb shell\u201D for you, type just:", size = 11f)
            codeBox(Access.GRANT_CMD_SHORT, 10.5f)
            note("Then reopen Snooplog. No need to reinstall.", size = 11f)
            button("Check again", primary = true) { rebuild() }
        }
        label("Android 13 and newer")
        note("Each time a capture starts, the watch shows \u201CAllow Snooplog to access all device logs?\u201D Tap Allow. \u201CDon\u2019t allow\u201D gives only Snooplog\u2019s own lines until the next start.", size = 11.5f)
        label("In-app updates")
        note("Galaxy Watch has no \u201CInstall unknown apps\u201D screen. To let Snooplog update itself, run once:", size = 11.5f)
        codeBox(Access.UPDATE_CMD, 10.5f)
        label("Without the grant")
        note("Everything still works for Snooplog\u2019s own logs: handy to test the cloud and viewer.", size = 11.5f)
    }
}

class UpdatesActivity : Screen() {
    private val l: (UplinkState) -> Unit = { runOnUiThread { if (!isFinishing) rebuild() } }
    override fun onStart() { super.onStart(); if (Uplink.isInitialized) Uplink.addListener(l) }
    override fun onStop() { if (Uplink.isInitialized) Uplink.removeListener(l); super.onStop() }

    override fun build() {
        title("Updates", "Snooplog ${App.VERSION}")
        if (!Uplink.isInitialized) { note("Updates are off in this build."); return }
        val s = Uplink.state
        note(UplinkMachine.status(s, "Snooplog", System.currentTimeMillis()), if (s is UplinkState.Failed) Kit.WARN else Kit.TEXT)
        val action = UplinkMachine.primary(s)
        if (action != UplinkMachine.Action.NONE) button(UplinkMachine.label(s, action), primary = true) { Uplink.primary(this) }
        else note(UplinkMachine.label(s, action), Kit.ACCENT)
        s.releaseOrNull?.takeIf { it.notes.isNotEmpty() }?.let { r ->
            label("What\u2019s new in ${r.versionName}")
            note(r.notes.joinToString("\n") { "\u2022 $it" }, Kit.TEXT, center = false, size = 11.5f)
        }
        toggle("Check automatically", Uplink.autoCheck, "Once a day when you open Snooplog") { Uplink.autoCheck = it; rebuild() }
        if (!Uplink.canInstallPackages()) {
            label("Before the first update")
            note("Run once from your sideloader\u2019s ADB shell:", size = 11.5f)
            codeBox(Access.UPDATE_CMD, 10.5f)
        }
    }
}
