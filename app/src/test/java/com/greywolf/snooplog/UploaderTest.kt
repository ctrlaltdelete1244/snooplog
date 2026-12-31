package com.greywolf.snooplog

import org.robolectric.RuntimeEnvironment
import com.greywolf.snooplog.cloud.CloudApi
import com.greywolf.snooplog.cloud.Uploader
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Uploads against a fake Supabase RPC server: chunking, resume after a failure, live sessions growing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UploaderTest {
    private lateinit var server: RpcServer
    private val chunks = sortedMapOf<Int, String>()
    private val saves = mutableListOf<JSONObject>()
    private var failChunkAt = -1
    private var keyHeader = ""

    @Before fun start() {
        server = RpcServer { fn, headers, raw ->
            keyHeader = headers["apikey"] ?: ""
            val body = JSONObject(raw)
            var code = 200; var resp = "{}"
            when (fn) {
                "snooplog_save_session" -> synchronized(saves) { saves += body }
                "snooplog_put_chunk" -> {
                    val seq = body.getInt("p_seq")
                    if (seq == failChunkAt) { code = 503; resp = """{"message":"down"}"""; failChunkAt = -1 }
                    else synchronized(chunks) { chunks[seq] = body.getString("p_body") }
                }
            }
            code to resp
        }.start()
        Uploader.api = CloudApi(server.base, "test-key")
    }

    @After fun stop() { server.stop(); Uploader.api = CloudApi() }

    @Test fun uploadsInChunksAndResumes() {
        val ctx = RuntimeEnvironment.getApplication()
        val store = SessionStore(ctx)
        val text = (1..9000).joinToString("") { "12-30 18:50:01.123  1234  1250 I Tag: line number $it padding padding\n" }
        val s = Session(title = "Grab", kind = "snapshot", startedAt = 1L, endedAt = 2L, lineCount = 9000, cloud = CloudState.PENDING)
        store.logFile(s.id).writeText(text); store.save(s)

        failChunkAt = 2
        assertEquals(false, Uploader.uploadOne(ctx, s.id))
        val mid = store.get(s.id)!!
        assertEquals(CloudState.ERROR, mid.cloud); assertEquals(2, mid.uploadedChunks); assertTrue(mid in store.needsUpload())

        chunks.remove(0)   // prove a resume doesn't resend finished chunks
        assertEquals(true, Uploader.uploadOne(ctx, s.id))
        val done = store.get(s.id)!!
        assertEquals(CloudState.DONE, done.cloud)
        assertTrue(chunks.size >= 3)
        assertEquals(false, 0 in chunks)
        assertEquals(text.substring(text.length - chunks.values.sumOf { it.toByteArray().size }), chunks.values.joinToString(""))
        assertEquals(true, saves.last().getBoolean("p_complete")); assertEquals(chunks.size + 1, saves.last().getInt("p_chunk_count"))
        assertEquals("test-key", keyHeader)
    }

    @Test fun liveSessionResendsOnlyTheGrowingChunk() {
        val ctx = RuntimeEnvironment.getApplication()
        val store = SessionStore(ctx)
        val s = Session(title = "Live", kind = "live", startedAt = 1L, cloud = CloudState.PENDING)
        val f = store.logFile(s.id); f.writeText("a\nb\npartial"); store.save(s)
        assertEquals(true, Uploader.uploadOne(ctx, s.id))
        assertEquals("a\nb\n", chunks[0]); assertEquals(0, store.get(s.id)!!.uploadedChunks)
        assertEquals(false, saves.last().getBoolean("p_complete"))
        f.appendText(" line\n"); store.update(s.id) { it.copy(endedAt = 5L, cloud = CloudState.PENDING) }
        assertEquals(true, Uploader.uploadOne(ctx, s.id))
        assertEquals("a\nb\npartial line\n", chunks[0]); assertEquals(1, store.get(s.id)!!.uploadedChunks)
        assertEquals(true, saves.last().getBoolean("p_complete"))
    }
}
