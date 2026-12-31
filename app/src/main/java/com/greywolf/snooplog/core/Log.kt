package com.greywolf.snooplog.core

/** Logcat priority letters, lowest to highest. */
enum class Level(val letter: Char, val label: String) {
    V('V', "Verbose"), D('D', "Debug"), I('I', "Info"), W('W', "Warn"), E('E', "Error"), F('F', "Fatal");

    companion object {
        fun of(c: Char): Level? = when (c) {
            'V' -> V; 'D' -> D; 'I' -> I; 'W' -> W; 'E' -> E; 'F', 'A' -> F
            else -> null
        }
        fun parse(s: String?): Level = s?.firstOrNull()?.let { of(it) } ?: V
    }
}

/**
 * One logcat line in `-v threadtime` form:
 * `12-30 18:50:01.123  1234  1250 I ActivityManager: Start proc ...`
 * Lines that don't look like that ("--------- beginning of main", wrapped text) keep [level] = null.
 */
data class LogLine(
    val raw: String,
    val level: Level?,
    val time: String = "",
    val pid: Int = -1,
    val tid: Int = -1,
    val tag: String = "",
    val msg: String = raw,
) {
    val isMeta: Boolean get() = level == null
}

object LogParser {
    private val THREADTIME = Regex("""^(\d\d-\d\d\s+\d\d:\d\d:\d\d\.\d+)\s+(\d+)\s+(\d+)\s+([VDIWEFA])\s+(.*?)\s*:\s(.*)$""")
    private val THREADTIME_NOMSG = Regex("""^(\d\d-\d\d\s+\d\d:\d\d:\d\d\.\d+)\s+(\d+)\s+(\d+)\s+([VDIWEFA])\s+(.*?)\s*:?$""")

    fun parse(raw: String): LogLine {
        val line = raw.trimEnd('\r', '\n')
        val m = THREADTIME.matchEntire(line) ?: THREADTIME_NOMSG.matchEntire(line)
            ?: return LogLine(line, null)
        val g = m.groupValues
        return LogLine(
            raw = line, level = Level.of(g[4][0]), time = g[1],
            pid = g[2].toIntOrNull() ?: -1, tid = g[3].toIntOrNull() ?: -1,
            tag = g[5].trim(), msg = g.getOrElse(6) { "" },
        )
    }
}

/**
 * What to keep. [tagOrPackage] matches a tag (contains, any case); when it looks like a package name
 * (has a dot) it also matches lines from that package's running processes ([pids], found with `pidof`).
 * [text] matches anywhere in the line (contains, any case). Meta lines are kept only when nothing filters text.
 */
data class LogFilter(
    val minLevel: Level = Level.V,
    val tagOrPackage: String = "",
    val text: String = "",
) {
    val query: String get() = tagOrPackage.trim()
    val looksLikePackage: Boolean get() = query.contains('.') && !query.contains(' ')
    val isEmpty: Boolean get() = minLevel == Level.V && query.isEmpty() && text.isBlank()

    fun matches(l: LogLine, pids: Set<Int> = emptySet()): Boolean {
        if (l.level == null) return query.isEmpty() && text.isBlank()
        if (l.level < minLevel) return false
        if (query.isNotEmpty()) {
            val byTag = l.tag.contains(query, ignoreCase = true)
            val byPid = looksLikePackage && l.pid in pids
            if (!byTag && !byPid) return false
        }
        val t = text.trim()
        if (t.isNotEmpty() && !l.raw.contains(t, ignoreCase = true)) return false
        return true
    }

    /** logcat's own priority filter, so the watch reads fewer lines. */
    fun logcatSpec(): String = "*:${minLevel.letter}"

    /** Short, for the home screen and the cloud ("I+ · tag ActivityManager · "crash""). */
    fun summary(): String {
        val parts = mutableListOf<String>()
        parts += if (minLevel == Level.V) "All levels" else "${minLevel.letter}+"
        if (query.isNotEmpty()) parts += (if (looksLikePackage) "app " else "tag ") + query
        if (text.isNotBlank()) parts += "\u201C${text.trim()}\u201D"
        return parts.joinToString(" \u00b7 ")
    }
}

/** The logcat command lines Snooplog runs. Pure, so they're unit-tested. */
object LogcatCommand {
    fun live(filter: LogFilter): List<String> =
        listOf("logcat", "-v", "threadtime", "-b", "main,system,crash", "-T", "1", filter.logcatSpec())

    fun snapshot(filter: LogFilter, lines: Int): List<String> =
        listOf("logcat", "-d", "-v", "threadtime", "-b", "main,system,crash", "-t", lines.coerceIn(1, 100_000).toString(), filter.logcatSpec())

    fun pidof(pkg: String): List<String> = listOf("pidof", pkg)

    /** `pidof` prints space-separated pids. */
    fun parsePids(out: String): Set<Int> = out.trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }.toSet()

    val GRAB_SIZES = intArrayOf(200, 500, 1000, 2000, 5000)
    fun nextGrabSize(cur: Int): Int = GRAB_SIZES.firstOrNull { it > cur } ?: GRAB_SIZES[0]
}
