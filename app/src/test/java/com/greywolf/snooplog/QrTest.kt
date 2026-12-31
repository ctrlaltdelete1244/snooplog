package com.greywolf.snooplog

import com.greywolf.snooplog.core.Qr
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Writes QR codes as text; tools/qr_decode_check.py decodes them with zxing-cpp to prove they scan.
 * The structural checks here (finders, timing, size) run on their own.
 */
class QrTest {
    private val samples = listOf(
        "https://ctrlaltdelete1244.github.io/snooplog/#code=ABCD-EFGH-JKMN",
        "hi",
        "https://ctrlaltdelete1244.github.io/snooplog/#code=" + "X".repeat(150),   // version 7+ (version bits)
        "x".repeat(400),                                                               // multi-block, version 10+
    )

    @Test fun structure() {
        for (s in samples) {
            val q = Qr.encode(s)
            assertEquals(q.version * 4 + 17, q.size)
            // finder corners dark, timing pattern alternates
            for ((x, y) in listOf(0 to 0, q.size - 1 to 0, 0 to q.size - 1)) assertEquals(true, q[x, y])
            for (i in 8 until q.size - 8) assertEquals(i % 2 == 0, q[i, 6])
        }
        assertEquals(5, Qr.encode(samples[0]).version)
    }

    @Test fun writeForDecoder() {
        val out = File(System.getProperty("snooplog.out") ?: "build/test-out", "qr").apply { mkdirs() }
        samples.forEachIndexed { i, s ->
            File(out, "qr$i.txt").writeText(Qr.encode(s).toText())
            File(out, "qr$i.expected").writeText(s)
        }
    }
}
