package com.greywolf.snooplog.cloud

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log
import com.greywolf.snooplog.CloudState
import com.greywolf.snooplog.Prefs
import com.greywolf.snooplog.Session
import com.greywolf.snooplog.SessionStore
import com.greywolf.snooplog.core.Backoff
import com.greywolf.snooplog.core.Chunker
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/** Supabase RPC client. Every call carries the sync code; the server only knows sha256 of it. */
class CloudApi(private val baseUrl: String = URL_BASE, private val key: String = KEY) {
    companion object {
        const val URL_BASE = "https://ysybxhlsmilfhhdjgtbo.supabase.co/rest/v1/rpc/"
        // Publishable ("anon") key: safe to ship; the snooplog_* functions are the only thing it can reach.
        const val KEY = "sb_publishable_egyZtdlzZmDFADY34ob0qw_giJ7cjFC"

        fun iso(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))
    }

    class CloudException(message: String, val retryable: Boolean) : IOException(message)

    fun call(fn: String, body: JSONObject): String {
        val c = URL(baseUrl + fn).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 20_000; c.readTimeout = 60_000
            c.doOutput = true
            c.setRequestProperty("apikey", key)
            c.setRequestProperty("Authorization", "Bearer $key")
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setRequestProperty("User-Agent", "Snooplog/1")
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            c.setFixedLengthStreamingMode(bytes.size)
            c.outputStream.use { it.write(bytes) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).optString("message") }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: "HTTP $code"
                // 4xx from our own checks (size caps, bad code) won't fix themselves; 5xx/429 might.
                throw CloudException(msg.removePrefix("snooplog: "), retryable = code >= 500 || code == 429 || code == 408)
            }
            return text
        } finally {
            c.disconnect()
        }
    }

    fun saveSession(code: String, s: Session, device: String, chunkCount: Int, complete: Boolean) {
        call("snooplog_save_session", JSONObject()
            .put("p_code", code).put("p_id", s.id).put("p_title", s.title).put("p_device", device)
            .put("p_kind", s.kind).put("p_filters", s.filters).put("p_started_at", iso(s.startedAt))
            .put("p_ended_at", s.endedAt?.let { iso(it) } ?: JSONObject.NULL)
            .put("p_line_count", s.lineCount).put("p_chunk_count", chunkCount).put("p_complete", complete))
    }

    fun putChunk(code: String, id: String, seq: Int, body: String) {
        call("snooplog_put_chunk", JSONObject().put("p_code", code).put("p_id", id).put("p_seq", seq).put("p_body", body))
    }

    fun delete(code: String, id: String) {
        call("snooplog_delete", JSONObject().put("p_code", code).put("p_id", id))
    }

    fun deleteAll(code: String) {
        call("snooplog_delete_all", JSONObject().put("p_code", code))
    }
}

/**
 * Sends sessions to the cloud, chunk by chunk, remembering how far it got so a retry continues where it stopped.
 * Runs on one background thread; listeners hear about every state change (on that thread).
 */
object Uploader {
    private const val TAG = "SnooplogUpload"
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "snooplog-upload").apply { isDaemon = true } }
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    var api = CloudApi()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.forEach { runCatching { it() } }

    val device: String get() = (Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL).trim()

    /** Mark for upload and try now; if that fails, the retry job takes over. */
    fun enqueue(ctx: Context, id: String) {
        val app = ctx.applicationContext
        val store = SessionStore(app)
        store.update(id) { if (it.cloud == CloudState.DONE && it.ended) it else it.copy(cloud = CloudState.PENDING, cloudError = "", stuck = false) }
        changed()
        exec.execute { uploadOne(app, id); UploadJob.scheduleIfNeeded(app) }
    }

    fun enqueueAllPending(ctx: Context) {
        val app = ctx.applicationContext
        exec.execute { uploadAll(app); UploadJob.scheduleIfNeeded(app) }
    }

    /** Blocking. Returns true when nothing pending failed. */
    fun uploadAll(ctx: Context): Boolean {
        var ok = true
        for (s in SessionStore(ctx).needsUpload()) if (!uploadOne(ctx, s.id)) ok = false
        return ok
    }

    /** Blocking upload of one session. Returns true on success (or nothing to do). */
    fun uploadOne(ctx: Context, id: String): Boolean {
        val store = SessionStore(ctx)
        val prefs = Prefs(ctx)
        val code = prefs.syncCode
        var s = store.get(id) ?: return true
        if (s.cloud == CloudState.DONE && s.ended) return true
        s = store.update(id) { it.copy(cloud = CloudState.UPLOADING) } ?: return true
        changed()
        return try {
            val file = store.logFile(id)
            val spans = Chunker.spans(file, includePartial = s.ended)
            val plan = Chunker.plan(spans.size, s.uploadedChunks, s.ended)
            api.saveSession(code, s, device, spans.size, complete = false)
            for ((i, final) in plan) {
                api.putChunk(code, id, i, Chunker.read(file, spans[i]))
                if (final) s = store.update(id) { it.copy(uploadedChunks = i + 1) } ?: return true
                changed()
            }
            val fresh = store.get(id) ?: return true
            val done = fresh.ended && fresh.uploadedChunks >= spans.size
            api.saveSession(code, fresh, device, spans.size, complete = done)
            store.update(id) {
                it.copy(cloud = if (done) CloudState.DONE else if (it.ended) CloudState.PENDING else CloudState.DONE,
                    cloudError = "", attempts = 0)
            }
            changed()
            true
        } catch (e: Exception) {
            Log.w(TAG, "upload $id failed", e)
            val retryable = (e as? CloudApi.CloudException)?.retryable ?: true
            store.update(id) {
                it.copy(cloud = CloudState.ERROR, attempts = it.attempts + 1, stuck = !retryable,
                    cloudError = if (retryable) "Offline? Will retry" else (e.message ?: "Upload failed"))
            }
            changed()
            false
        }
    }

    /** Best effort; local copy is deleted by the caller either way. */
    fun deleteRemote(ctx: Context, id: String) {
        val code = Prefs(ctx).syncCode
        exec.execute { runCatching { api.delete(code, id) }.onFailure { Log.w(TAG, "remote delete failed", it) } }
    }
}

/** Retries pending uploads when the watch has a network, with growing waits. */
class UploadJob : JobService() {
    companion object {
        private const val JOB_ID = 4201
        fun scheduleIfNeeded(ctx: Context) {
            val pending = SessionStore(ctx).needsUpload()
            val js = ctx.getSystemService(JobScheduler::class.java) ?: return
            if (pending.isEmpty()) { js.cancel(JOB_ID); return }
            if (js.getPendingJob(JOB_ID) != null) return
            val attempts = pending.maxOf { it.attempts }
            val info = JobInfo.Builder(JOB_ID, ComponentName(ctx, UploadJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(Backoff.delayMs(attempts - 1).coerceAtMost(1_800_000))
                .setPersisted(true)
                .build()
            runCatching { js.schedule(info) }
        }
    }

    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            val ok = runCatching { Uploader.uploadAll(applicationContext) }.getOrDefault(false)
            jobFinished(params, false)
            if (!ok || SessionStore(applicationContext).needsUpload().isNotEmpty()) scheduleIfNeeded(applicationContext)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true
}
