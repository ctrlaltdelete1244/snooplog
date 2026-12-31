package com.greywolf.snooplog.capture

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.greywolf.snooplog.Prefs
import com.greywolf.snooplog.R
import com.greywolf.snooplog.Session
import com.greywolf.snooplog.SessionStore
import com.greywolf.snooplog.cloud.Uploader
import com.greywolf.snooplog.core.LogFilter
import com.greywolf.snooplog.core.LogLine
import com.greywolf.snooplog.core.LogParser
import com.greywolf.snooplog.core.LogcatCommand
import com.greywolf.snooplog.ui.HomeActivity
import com.greywolf.snooplog.ui.TileUpdates
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

object Access {
    /** READ_LOGS granted with adb: other apps' logs too. Without it logcat only returns Snooplog's own lines. */
    fun hasReadLogs(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED

    const val GRANT_CMD = "adb shell pm grant com.greywolf.snooplog android.permission.READ_LOGS"
    const val GRANT_CMD_SHORT = "pm grant com.greywolf.snooplog android.permission.READ_LOGS"
    const val UPDATE_CMD = "adb shell appops set com.greywolf.snooplog REQUEST_INSTALL_PACKAGES allow"
}

/** Runs one logcat process and hands back each line. */
class LogcatProcess(private val cmd: List<String>) {
    @Volatile private var proc: Process? = null

    /** Blocking: reads until the process ends or [stop]. */
    fun run(onLine: (String) -> Boolean) {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        proc = p
        try {
            p.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    if (!onLine(line)) break
                }
            }
        } finally {
            runCatching { p.destroy() }
            proc = null
        }
    }

    fun stop() { runCatching { proc?.destroy() } }

    companion object {
        fun output(cmd: List<String>, timeoutMs: Long = 3000): String = runCatching {
            val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor(); out
        }.getOrDefault("")
    }
}

/** Keeps a package filter's pids fresh (apps restart and get new pids). */
class PidWatcher(private val filter: LogFilter) {
    @Volatile var pids: Set<Int> = emptySet(); private set
    private var last = 0L
    fun refresh(force: Boolean = false) {
        if (!filter.looksLikePackage) return
        val now = System.currentTimeMillis()
        if (!force && now - last < 5000) return
        last = now
        pids = LogcatCommand.parsePids(LogcatProcess.output(LogcatCommand.pidof(filter.query)))
    }
}

private fun stamp(ms: Long) = SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date(ms))

/** "Grab last N lines": one `logcat -d`, filtered, saved as a session. */
object Grabber {
    fun grab(ctx: Context, onDone: (Session?) -> Unit) {
        val app = ctx.applicationContext
        Thread {
            val s = runCatching { grabBlocking(app) }.onFailure { Log.w("Snooplog", "grab failed", it) }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(s) }
        }.start()
    }

    fun grabBlocking(ctx: Context): Session {
        val prefs = Prefs(ctx); val store = SessionStore(ctx)
        val filter = prefs.filter
        val n = prefs.grabLines
        val now = System.currentTimeMillis()
        var s = Session(title = "Grab $n \u00b7 ${stamp(now)}", kind = "snapshot", startedAt = now, filters = filter.summary())
        val pids = PidWatcher(filter).apply { refresh(true) }.pids
        var lines = 0; var bytes = 0L
        store.logFile(s.id).bufferedWriter(Charsets.UTF_8).use { w ->
            LogcatProcess(LogcatCommand.snapshot(filter, n)).run { raw ->
                val l = LogParser.parse(raw)
                if (filter.matches(l, pids)) { w.write(l.raw); w.write("\n"); lines++; bytes += l.raw.length + 1 }
                true
            }
        }
        s = s.copy(endedAt = System.currentTimeMillis(), lineCount = lines, bytes = store.logFile(s.id).length())
        store.save(s)
        prefs.lastGrab = "${stamp(now)} \u00b7 $lines lines"
        if (prefs.autoUpload) Uploader.enqueue(ctx, s.id)
        TileUpdates.request(ctx)
        return s
    }
}

/**
 * The running live capture (one at a time). The service owns the thread; the UI reads [recent] and listens.
 */
object Live {
    const val MAX_BYTES = 16L * 1024 * 1024   // the cloud's per-session cap
    const val RECENT = 3000

    @Volatile var sessionId: String? = null; private set
    @Volatile var lines = 0; private set
    @Volatile var bytes = 0L; private set
    @Volatile var lastError: String? = null
    private val recentBuf = ArrayDeque<LogLine>()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    val running: Boolean get() = sessionId != null

    fun recent(): List<LogLine> = synchronized(recentBuf) { recentBuf.toList() }
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    internal fun changed() = listeners.forEach { runCatching { it() } }

    internal fun begin(id: String) { sessionId = id; lines = 0; bytes = 0; lastError = null; synchronized(recentBuf) { recentBuf.clear() } }
    internal fun add(l: LogLine) {
        lines++; bytes += l.raw.length + 1
        synchronized(recentBuf) { recentBuf.addLast(l); while (recentBuf.size > RECENT) recentBuf.removeFirst() }
    }
    internal fun end() { sessionId = null; changed() }

    fun start(ctx: Context) {
        val i = Intent(ctx, LiveService::class.java).setAction(LiveService.ACTION_START)
        ctx.startForegroundService(i)
    }

    fun stop(ctx: Context) {
        ctx.startService(Intent(ctx, LiveService::class.java).setAction(LiveService.ACTION_STOP))
    }
}

class LiveService : Service() {
    companion object {
        const val ACTION_START = "com.greywolf.snooplog.START"
        const val ACTION_STOP = "com.greywolf.snooplog.STOP"
        private const val CHANNEL = "live"
        private const val NOTE_ID = 7
        private const val UPLOAD_EVERY_MS = 120_000L
    }

    private var thread: Thread? = null
    private var proc: LogcatProcess? = null
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var stopping = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { finish(); return START_NOT_STICKY }
            else -> if (thread == null) begin()
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Live capture", NotificationManager.IMPORTANCE_LOW))
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE_ID, note(0), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTE_ID, note(0))

        val prefs = Prefs(this); val store = SessionStore(this)
        val filter = prefs.filter
        val now = System.currentTimeMillis()
        val session = Session(title = "Live \u00b7 ${stamp(now)}", kind = "live", startedAt = now, filters = filter.summary())
        store.save(session)
        Live.begin(session.id)
        Live.changed()
        TileUpdates.request(this)
        stopping = false
        val p = LogcatProcess(LogcatCommand.live(filter)); proc = p
        thread = Thread({ capture(session, filter, p) }, "snooplog-live").apply { start() }
    }

    private fun capture(session: Session, filter: LogFilter, p: LogcatProcess) {
        val store = SessionStore(this); val prefs = Prefs(this)
        val pids = PidWatcher(filter).apply { refresh(true) }
        val file: File = store.logFile(session.id)
        var w: BufferedWriter? = file.bufferedWriter(Charsets.UTF_8)
        var lastUi = 0L; var lastFlush = 0L; var lastUpload = System.currentTimeMillis(); var truncated = false
        try {
            p.run { raw ->
                pids.refresh()
                val l = LogParser.parse(raw)
                if (filter.matches(l, pids.pids)) {
                    w!!.write(l.raw); w!!.write("\n")
                    Live.add(l)
                    if (Live.bytes >= Live.MAX_BYTES) { truncated = true; return@run false }
                }
                val t = System.currentTimeMillis()
                if (t - lastFlush > 1000) { w!!.flush(); lastFlush = t }
                if (t - lastUi > 250) { lastUi = t; Live.changed(); main.post { updateNote() } }
                if (prefs.autoUpload && t - lastUpload > UPLOAD_EVERY_MS) {
                    lastUpload = t
                    w!!.flush()
                    store.update(session.id) { it.copy(lineCount = Live.lines, bytes = file.length()) }
                    Uploader.enqueue(this, session.id)
                }
                !stopping
            }
        } catch (e: Exception) {
            Live.lastError = e.message
            Log.w("Snooplog", "live capture ended", e)
        } finally {
            runCatching { w?.flush(); w?.close() }; w = null
            val ended = store.update(session.id) {
                it.copy(endedAt = System.currentTimeMillis(), lineCount = Live.lines, bytes = file.length(), truncated = truncated)
            }
            Live.end()
            if (ended != null && prefs.autoUpload) Uploader.enqueue(this, ended.id)
            TileUpdates.request(this)
            main.post { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        }
    }

    private fun finish() {
        stopping = true
        proc?.stop()
        if (thread == null) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
    }

    override fun onDestroy() {
        stopping = true
        proc?.stop()
        super.onDestroy()
    }

    private fun updateNote() {
        if (!Live.running) return
        getSystemService(NotificationManager::class.java).notify(NOTE_ID, note(Live.lines))
    }

    private fun note(lines: Int): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, HomeActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, LiveService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Snooplog live")
            .setContentText("${"%,d".format(lines)} lines")
            .setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }
}
