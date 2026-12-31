package com.greywolf.snooplog

import com.greywolf.snooplog.core.Backoff
import com.greywolf.snooplog.core.Chunker
import com.greywolf.snooplog.core.Level
import com.greywolf.snooplog.core.LogFilter
import com.greywolf.snooplog.core.LogParser
import com.greywolf.snooplog.core.LogcatCommand
import com.greywolf.snooplog.core.SyncCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Random

class CoreTest {
    @Test fun parsesThreadtime() {
        val l = LogParser.parse("12-30 18:50:01.123  1234  1250 I ActivityManager: Start proc 4321:com.foo/u0a12 for activity")
        assertEquals(Level.I, l.level); assertEquals(1234, l.pid); assertEquals(1250, l.tid)
        assertEquals("ActivityManager", l.tag); assertEquals("Start proc 4321:com.foo/u0a12 for activity", l.msg)
        assertEquals("12-30 18:50:01.123", l.time)
    }

    @Test fun parsesOddLines() {
        assertNull(LogParser.parse("--------- beginning of main").level)
        val padded = LogParser.parse("01-02 03:04:05.678   99   99 E chatty  : uid=1000 expire 3 lines")
        assertEquals(Level.E, padded.level); assertEquals("chatty", padded.tag); assertEquals("uid=1000 expire 3 lines", padded.msg)
        val colonInMsg = LogParser.parse("01-02 03:04:05.678   99  100 W Foo: a: b: c")
        assertEquals("Foo", colonInMsg.tag); assertEquals("a: b: c", colonInMsg.msg)
        val empty = LogParser.parse("01-02 03:04:05.678   99  100 D Bar:")
        assertEquals(Level.D, empty.level); assertEquals("Bar", empty.tag)
        assertEquals(Level.F, LogParser.parse("01-02 03:04:05.678   9  9 F DEBUG: *** *** ***").level)
    }

    @Test fun filters() {
        val i = LogParser.parse("12-30 18:50:01.123  1234  1250 I ActivityManager: Start proc com.foo")
        val d = LogParser.parse("12-30 18:50:01.123  777  777 D Foo: NullPointerException here")
        assertTrue(LogFilter().matches(i)); assertTrue(LogFilter().matches(d))
        assertFalse(LogFilter(Level.I).matches(d)); assertTrue(LogFilter(Level.I).matches(i))
        assertTrue(LogFilter(tagOrPackage = "activity").matches(i)); assertFalse(LogFilter(tagOrPackage = "activity").matches(d))
        val pkg = LogFilter(tagOrPackage = "com.foo.app")
        assertTrue(pkg.looksLikePackage)
        assertTrue(pkg.matches(d, setOf(777))); assertFalse(pkg.matches(d, setOf(1)))
        assertTrue(LogFilter(text = "nullpointer").matches(d)); assertFalse(LogFilter(text = "nullpointer").matches(i))
        val meta = LogParser.parse("--------- beginning of crash")
        assertTrue(LogFilter(Level.E).matches(meta)); assertFalse(LogFilter(text = "x").matches(meta))
        assertEquals("W+ \u00b7 app com.foo.app \u00b7 \u201Ccrash\u201D", LogFilter(Level.W, "com.foo.app", "crash").summary())
        assertEquals("All levels", LogFilter().summary())
    }

    @Test fun commands() {
        assertEquals(listOf("logcat", "-v", "threadtime", "-b", "main,system,crash", "-T", "1", "*:W"), LogcatCommand.live(LogFilter(Level.W)))
        assertEquals(listOf("logcat", "-d", "-v", "threadtime", "-b", "main,system,crash", "-t", "500", "*:V"), LogcatCommand.snapshot(LogFilter(), 500))
        assertEquals(setOf(12, 345), LogcatCommand.parsePids("12 345\n"))
        assertEquals(emptySet<Int>(), LogcatCommand.parsePids(""))
        assertEquals(1000, LogcatCommand.nextGrabSize(500)); assertEquals(200, LogcatCommand.nextGrabSize(5000))
    }

    @Test fun syncCodes() {
        val rnd = Random(1)
        repeat(200) {
            val c = SyncCode.generate(rnd)
            assertEquals(12, c.length); assertTrue(SyncCode.isValid(c)); assertTrue(c.none { it in "01ILO" })
        }
        assertEquals("ABCD-EFGH-JKMN", SyncCode.format("abcdefghjkmn"))
        assertEquals("ABCDEFGHJKMN", SyncCode.normalize(" abcd-efgh jkmn "))
        assertTrue(SyncCode.isValid("abcd efgh jkmn")); assertFalse(SyncCode.isValid("ABCD-EFGH-JKM")); assertFalse(SyncCode.isValid("ABCD-EFGH-JKM0"))
        assertEquals("https://x.io/snooplog/#code=ABCD-EFGH-JKMN", SyncCode.viewerLink("https://x.io/snooplog/", "ABCDEFGHJKMN"))
    }

    private fun spans(s: String, max: Int, partial: Boolean = false) =
        Chunker.spans(ByteArrayInputStream(s.toByteArray()), max, partial).map { s.substring(it.start.toInt(), it.end.toInt()) }

    @Test fun chunksAtLineEnds() {
        assertEquals(listOf("aa\nbb\n", "cc\n"), spans("aa\nbb\ncc\n", 6))
        assertEquals(listOf("aa\n", "bbbb\n", "c\n"), spans("aa\nbbbb\nc\n", 6))
        // a single line longer than the limit is cut hard
        assertEquals(listOf("abcdef", "gh\n"), spans("abcdefgh\n", 6))
        // a line still being written is left out, unless the session ended
        assertEquals(listOf("aa\n"), spans("aa\nbb", 6)); assertEquals(listOf("aa\nbb"), spans("aa\nbb", 6, partial = true))
        assertEquals(emptyList<String>(), spans("", 6))
    }

    @Test fun chunkBoundariesNeverMoveAsTheFileGrows() {
        val rnd = Random(7)
        val sb = StringBuilder()
        var prev = emptyList<Chunker.Span>()
        repeat(400) {
            repeat(rnd.nextInt(5) + 1) { sb.append("x".repeat(rnd.nextInt(90) + 1)).append('\n') }
            val now = Chunker.spans(ByteArrayInputStream(sb.toString().toByteArray()), 512)
            // every chunk that was full before is identical now
            for (k in 0 until prev.size - 1) assertEquals(prev[k], now[k])
            assertTrue(now.all { it.length <= 512 })
            assertEquals(sb.length.toLong(), now.last().end)
            prev = now
        }
    }

    @Test fun chunkReadAndPlan() {
        val f = File.createTempFile("snoop", ".log"); f.writeText("héllo\nwörld\n")
        val sp = Chunker.spans(f, 8)
        assertEquals("héllo\nwörld\n", sp.joinToString("") { Chunker.read(f, it) })
        assertEquals(listOf(2 to true, 3 to false), Chunker.plan(4, 2, ended = false))
        assertEquals(listOf(2 to true, 3 to true), Chunker.plan(4, 2, ended = true))
        assertEquals(emptyList<Pair<Int, Boolean>>(), Chunker.plan(4, 4, ended = true))
        f.delete()
    }

    @Test fun backoffGrows() {
        assertEquals(30_000, Backoff.delayMs(0)); assertEquals(60_000, Backoff.delayMs(1)); assertEquals(1_800_000, Backoff.delayMs(50))
    }
}
