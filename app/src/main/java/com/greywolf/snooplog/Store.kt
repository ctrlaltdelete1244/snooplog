package com.greywolf.snooplog

import android.content.Context
import android.content.SharedPreferences
import com.greywolf.snooplog.core.Level
import com.greywolf.snooplog.core.LogFilter
import com.greywolf.snooplog.core.SyncCode
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Where a session stands with the cloud. */
enum class CloudState { LOCAL, PENDING, UPLOADING, DONE, ERROR }

/** A saved capture: its log text is in sessions/<id>.log, this is sessions/<id>.json. */
data class Session(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val kind: String,                 // "live" | "snapshot"
    val startedAt: Long,
    val endedAt: Long? = null,
    val lineCount: Int = 0,
    val bytes: Long = 0,
    val filters: String = "",
    val uploadedChunks: Int = 0,
    val cloud: CloudState = CloudState.LOCAL,
    val cloudError: String = "",
    val attempts: Int = 0,
    val truncated: Boolean = false,
    /** The server refused it for a reason a retry won't fix (e.g. too big); only a manual send tries again. */
    val stuck: Boolean = false,
) {
    val ended: Boolean get() = endedAt != null

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("title", title).put("kind", kind).put("startedAt", startedAt)
        .put("endedAt", endedAt ?: JSONObject.NULL).put("lineCount", lineCount).put("bytes", bytes)
        .put("filters", filters).put("uploadedChunks", uploadedChunks).put("cloud", cloud.name)
        .put("cloudError", cloudError).put("attempts", attempts).put("truncated", truncated).put("stuck", stuck)

    companion object {
        fun fromJson(o: JSONObject) = Session(
            id = o.getString("id"), title = o.optString("title"), kind = o.optString("kind", "snapshot"),
            startedAt = o.optLong("startedAt"), endedAt = if (o.isNull("endedAt")) null else o.optLong("endedAt"),
            lineCount = o.optInt("lineCount"), bytes = o.optLong("bytes"), filters = o.optString("filters"),
            uploadedChunks = o.optInt("uploadedChunks"),
            cloud = runCatching { CloudState.valueOf(o.optString("cloud")) }.getOrDefault(CloudState.LOCAL),
            cloudError = o.optString("cloudError"), attempts = o.optInt("attempts"), truncated = o.optBoolean("truncated"),
            stuck = o.optBoolean("stuck"),
        )
    }
}

class SessionStore(context: Context) {
    val dir = File(context.filesDir, "sessions").apply { mkdirs() }
    private val lock = Any()

    fun logFile(id: String) = File(dir, "$id.log")
    private fun metaFile(id: String) = File(dir, "$id.json")

    fun save(s: Session) = synchronized(lock) {
        val tmp = File(dir, "${s.id}.json.tmp")
        tmp.writeText(s.toJson().toString())
        tmp.renameTo(metaFile(s.id))
        Unit
    }

    fun get(id: String): Session? = synchronized(lock) {
        val f = metaFile(id)
        if (!f.exists()) null else runCatching { Session.fromJson(JSONObject(f.readText())) }.getOrNull()
    }

    /** Read-modify-write under the lock. */
    fun update(id: String, fn: (Session) -> Session): Session? = synchronized(lock) {
        val cur = get(id) ?: return null
        fn(cur).also { save(it) }
    }

    fun all(): List<Session> = synchronized(lock) {
        (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
            .mapNotNull { runCatching { Session.fromJson(JSONObject(it.readText())) }.getOrNull() }
            .sortedByDescending { it.startedAt }
    }

    fun delete(id: String) = synchronized(lock) {
        logFile(id).delete(); metaFile(id).delete(); Unit
    }

    fun deleteAll() = synchronized(lock) { all().forEach { delete(it.id) } }

    fun needsUpload(): List<Session> = all().filter { (it.cloud == CloudState.PENDING || it.cloud == CloudState.ERROR) && !it.stuck }
}

class Prefs(context: Context) {
    private val sp: SharedPreferences = context.getSharedPreferences("snooplog", Context.MODE_PRIVATE)

    var minLevel: Level
        get() = Level.parse(sp.getString("min_level", "V"))
        set(v) = sp.edit().putString("min_level", v.letter.toString()).apply()
    var tagOrPackage: String
        get() = sp.getString("tag_or_package", "") ?: ""
        set(v) = sp.edit().putString("tag_or_package", v.trim()).apply()
    var text: String
        get() = sp.getString("text", "") ?: ""
        set(v) = sp.edit().putString("text", v).apply()
    var grabLines: Int
        get() = sp.getInt("grab_lines", 500)
        set(v) = sp.edit().putInt("grab_lines", v).apply()
    var autoUpload: Boolean
        get() = sp.getBoolean("auto_upload", true)
        set(v) = sp.edit().putBoolean("auto_upload", v).apply()
    var setupShown: Boolean
        get() = sp.getBoolean("setup_shown", false)
        set(v) = sp.edit().putBoolean("setup_shown", v).apply()
    var lastGrab: String
        get() = sp.getString("last_grab", "") ?: ""
        set(v) = sp.edit().putString("last_grab", v).apply()

    /** Made once on first launch; the user can make a new one or type one from another install. */
    var syncCode: String
        get() = sp.getString("sync_code", null) ?: SyncCode.generate().also { sp.edit().putString("sync_code", it).apply() }
        set(v) = sp.edit().putString("sync_code", SyncCode.normalize(v)).apply()

    val filter: LogFilter get() = LogFilter(minLevel, tagOrPackage, text)
    fun clearFilters() { minLevel = Level.V; tagOrPackage = ""; text = "" }
}
