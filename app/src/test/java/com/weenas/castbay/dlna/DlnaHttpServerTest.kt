package com.weenas.castbay.dlna

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.net.Socket
import java.net.SocketTimeoutException

class DlnaHttpServerTest {

    private class NoopTarget : DlnaRenderer.Target {
        override fun authorize(address: String, sender: String, opening: Boolean) {}
        override fun open(url: String, media: DlnaMedia) {}
        override fun play() {}
        override fun pause() {}
        override fun stop() {}
        override fun seek(positionSec: Double) {}
        override fun setVolume(percent: Int) {}
        override fun setMuted(muted: Boolean) {}
        override fun status() = DlnaRenderer.Status(DlnaState.STOPPED)
    }

    @Test
    fun readTimeoutClosesConnectionAndNextRequestReturnsDescription() {
        val renderer = DlnaRenderer(NoopTarget())
        val server = DlnaHttpServer(renderer, DlnaEvents(renderer)) { "<root>test renderer</root>" }
        val port = server.start(0)
        try {
            val timedOut = object : Socket() {
                override fun getInputStream() = object : InputStream() {
                    override fun read(): Int = throw SocketTimeoutException()
                }
            }
            server.serve(timedOut)
            assertTrue(timedOut.isClosed)

            Socket("127.0.0.1", port).use { client ->
                client.soTimeout = 5_000
                client.getOutputStream().write("GET /description.xml HTTP/1.0\r\n\r\n".toByteArray())
                val response = client.getInputStream().bufferedReader().readText()
                assertTrue(response.startsWith("HTTP/1.1 200 OK"))
                assertTrue(response.endsWith("<root>test renderer</root>"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun oversizedChunkedBodyGetsPayloadTooLargeResponse() {
        val renderer = DlnaRenderer(NoopTarget())
        val server = DlnaHttpServer(renderer, DlnaEvents(renderer)) { "<root/>" }
        val port = server.start(0)
        try {
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 5_000
                val out = socket.getOutputStream()
                out.write(
                    ("POST /AVTransport/control HTTP/1.1\r\n" +
                        "Host: 127.0.0.1:$port\r\n" +
                        "Transfer-Encoding: chunked\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                )
                val chunk = "A".repeat(32 * 1024)
                val chunkHeader = "${Integer.toHexString(chunk.length)}\r\n".toByteArray(Charsets.ISO_8859_1)
                val chunkBody = "$chunk\r\n".toByteArray(Charsets.ISO_8859_1)
                // Fill the 256 KB limit, then declare one more chunk without sending
                // its body. This lets the server reject the request before either side
                // has unread payload queued when the connection closes.
                repeat(8) {
                    out.write(chunkHeader)
                    out.write(chunkBody)
                }
                out.write(chunkHeader)
                out.flush()
                val response = socket.getInputStream().bufferedReader().readText()
                assertTrue("Expected HTTP 413 Payload Too Large, got: $response", response.startsWith("HTTP/1.1 413"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun normalSoapControlRequestStillGetsAResponse() {
        val renderer = DlnaRenderer(NoopTarget())
        val server = DlnaHttpServer(renderer, DlnaEvents(renderer)) { "<root/>" }
        val port = server.start(0)
        try {
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 5_000
                val body = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
                    <s:Body><u:GetTransportInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                    <InstanceID>0</InstanceID></u:GetTransportInfo></s:Body></s:Envelope>""".trimIndent()
                val bodyBytes = body.toByteArray(Charsets.UTF_8)
                socket.getOutputStream().apply {
                    write(
                        ("POST /AVTransport/control HTTP/1.1\r\n" +
                            "Host: 127.0.0.1:$port\r\n" +
                            "Content-Length: ${bodyBytes.size}\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                    )
                    write(bodyBytes)
                    flush()
                }
                val response = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1).readText()
                assertTrue("Expected HTTP 200 OK, got: $response", response.startsWith("HTTP/1.1 200"))
                assertTrue("Expected a GetTransportInfo response body, got: $response", response.contains("GetTransportInfoResponse"))
            }
        } finally {
            server.stop()
        }
    }
}
