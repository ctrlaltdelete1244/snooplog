package com.greywolf.snooplog.core

import java.io.File
import java.io.InputStream
import java.security.SecureRandom

/**
 * The sync code: 12 characters from an alphabet without look-alikes (no 0/O, 1/I/L), about 59 bits.
 * Shown as ABCD-EFGH-JKMN. The server only ever stores sha256 of it.
 */
object SyncCode {
    const val ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
    const val LENGTH = 12

    fun generate(rnd: java.util.Random = SecureRandom()): String =
        String(CharArray(LENGTH) { ALPHABET[rnd.nextInt(ALPHABET.length)] })

    /** Upper-case, drop spaces and dashes: the same rule the server and the viewer use. */
    fun normalize(input: String): String = input.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }

    fun isValid(input: String): Boolean {
        val n = normalize(input)
        return n.length == LENGTH && n.all { it in ALPHABET }
    }

    fun format(code: String): String = normalize(code).chunked(4).joinToString("-")

    fun viewerLink(base: String, code: String): String = base.trimEnd('/') + "/#code=" + format(code)
}

/**
 * Splits a log file into upload chunks at line ends (each at most [maxBytes], ~192 KiB).
 * Greedy from the start, so for a file that only grows the boundaries of full chunks never move:
 * chunk k can be uploaded once and never again, and only the last (growing) chunk is re-sent.
 * A trailing line with no newline yet (still being written) is left out unless [includePartial].
 */
object Chunker {
    const val MAX_BYTES = 192 * 1024

    data class Span(val start: Long, val end: Long) { val length get() = end - start }

    fun spans(input: InputStream, maxBytes: Int = MAX_BYTES, includePartial: Boolean = false): List<Span> {
        val out = ArrayList<Span>()
        val buf = ByteArray(64 * 1024)
        var pos = 0L            // absolute position of the next byte read
        var chunkStart = 0L
        var lastNl = -1L        // absolute position just after the last newline in the current chunk
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            for (i in 0 until n) {
                val p = pos + i
                if (p - chunkStart >= maxBytes) {
                    // cut at the last line end; a single line longer than maxBytes is cut hard
                    val cut = if (lastNl > chunkStart) lastNl else p
                    out += Span(chunkStart, cut)
                    chunkStart = cut
                    lastNl = -1L
                }
                if (buf[i] == '\n'.code.toByte()) lastNl = p + 1
            }
            pos += n
        }
        val end = if (includePartial) pos else maxOf(lastNl, chunkStart)
        if (end > chunkStart) out += Span(chunkStart, end)
        return out
    }

    fun spans(file: File, maxBytes: Int = MAX_BYTES, includePartial: Boolean = false): List<Span> =
        if (!file.exists()) emptyList() else file.inputStream().buffered().use { spans(it, maxBytes, includePartial) }

    fun read(file: File, span: Span): String {
        java.io.RandomAccessFile(file, "r").use { f ->
            val b = ByteArray(span.length.toInt())
            f.seek(span.start); f.readFully(b)
            return String(b, Charsets.UTF_8)
        }
    }

    /**
     * Which chunks still need sending: everything from [uploaded] on. A chunk becomes "done" (counted in the new
     * uploaded value) when it's not the last one, or when the session has ended.
     */
    fun plan(total: Int, uploaded: Int, ended: Boolean): List<Pair<Int, Boolean>> =
        (uploaded.coerceIn(0, total) until total).map { i -> i to (i < total - 1 || ended) }
}

/** Retry waits for uploads: 30 s, 1, 2, 5, 10, 15 min, then every 30 min. */
object Backoff {
    private val STEPS = longArrayOf(30_000, 60_000, 120_000, 300_000, 600_000, 900_000)
    fun delayMs(attempt: Int): Long = if (attempt < STEPS.size) STEPS[attempt.coerceAtLeast(0)] else 1_800_000
}

object Fmt {
    fun count(n: Long): String = String.format(java.util.Locale.US, "%,d", n)
    fun bytes(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> String.format(java.util.Locale.US, "%.0f KB", b / 1024.0)
        else -> String.format(java.util.Locale.US, "%.1f MB", b / 1048576.0)
    }
}
