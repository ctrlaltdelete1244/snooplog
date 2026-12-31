package com.greywolf.snooplog

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** A tiny HTTP server for POST /rpc/<fn> (the unit-test classpath has no com.sun.net.httpserver). */
class RpcServer(private val handle: (fn: String, headers: Map<String, String>, body: String) -> Pair<Int, String>) {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${socket.localPort}/rpc/"

    private fun readLine(i: InputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = i.read(); if (c < 0) return if (b.size() == 0) null else b.toString("ISO-8859-1")
            if (c == '\n'.code) return b.toString("ISO-8859-1").trimEnd('\r')
            b.write(c)
        }
    }

    fun start(): RpcServer {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val c = try { socket.accept() } catch (_: Exception) { break }
                c.use { conn ->
                    val i = conn.getInputStream()
                    val req = readLine(i) ?: return@use
                    val headers = HashMap<String, String>()
                    while (true) { val l = readLine(i) ?: break; if (l.isEmpty()) break; headers[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim() }
                    val n = headers["content-length"]?.toInt() ?: 0
                    val body = ByteArray(n); var got = 0
                    while (got < n) { val r = i.read(body, got, n - got); if (r < 0) break; got += r }
                    val fn = req.split(' ')[1].substringAfterLast('/')
                    val (code, resp) = handle(fn, headers, String(body, Charsets.UTF_8))
                    val rb = resp.toByteArray()
                    val out = conn.getOutputStream()
                    out.write("HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${rb.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(rb); out.flush()
                }
            }
        }
        return this
    }

    fun stop() = socket.close()
}
