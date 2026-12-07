package com.weenas.castbay.miplay.wfd

import com.weenas.castbay.miplay.media.MiPlayAacDecoder
import com.weenas.castbay.miplay.media.MpegTsAacDemuxer
import com.weenas.castbay.util.Diagnostics
import com.weenas.castbay.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/** Reverse WFD legs opened by the phone after MiPlay OPEN; this profile carries audio only. */
internal class MiPlayWfdSession(
    private val peer: InetAddress,
    private val peerPort: Int,
    private val onReady: () -> Unit,
    private val onFirstAudio: () -> Unit,
    private val onActivity: () -> Unit,
    private val onPcm: (ByteArray, Int) -> Unit,
    private val onEnded: (String?) -> Unit
) {
    private val stopped = AtomicBoolean()
    private val firstDecodedFrame = AtomicBoolean()
    @Volatile private var lastMediaAtMs = android.os.SystemClock.elapsedRealtime()
    @Volatile private var lastGapNoteAtMs = 0L
    @Volatile private var rtsp: Socket? = null
    @Volatile private var keepalive: Socket? = null
    @Volatile private var media: Socket? = null
    @Volatile private var rtspSession: String? = null
    private val wfdUri: String get() = "rtsp://${peer.hostAddress}/wfd1.0"
    private val decoder = MiPlayAacDecoder { pcm, sampleRate ->
        if (firstDecodedFrame.compareAndSet(false, true)) onFirstAudio()
        onPcm(pcm, sampleRate)
    }

    fun start() {
        Thread({ runSession() }, "CastBay-MiPlay-WFD").apply { isDaemon = true; start() }
    }

    fun close(reason: String? = null) {
        if (!stopped.compareAndSet(false, true)) return
        listOf(rtsp, keepalive, media).forEach { runCatching { it?.close() } }
        decoder.close()
        if (reason != null) Log.i(TAG, "WFD session ending: $reason")
    }

    private fun runSession() {
        var failure: String? = null
        try {
            // The OPEN target must be the same phone that owns this control socket (validated upstream).
            rtsp = connect()
            keepalive = connect().apply { soTimeout = 0; keepAlive = true }
            media = connect().apply { soTimeout = 0 }
            rtsp!!.soTimeout = RTSP_TIMEOUT_MS
            rtspHandshake(rtsp!!)
            if (stopped.get()) return
            onReady()
            Thread({ keepRtspAlive(rtsp!!) }, "CastBay-MiPlay-RTSP").apply { isDaemon = true; start() }
            Thread(::watchMediaGaps, "CastBay-MiPlay-gap-watch").apply { isDaemon = true; start() }
            readMedia(media!!)
        } catch (error: Exception) {
            if (!stopped.get()) {
                failure = error.message ?: error.javaClass.simpleName
                Log.w(TAG, "MiPlay WFD failed: $failure")
            }
        } finally {
            val wasStopped = stopped.get()
            close(failure)
            if (!wasStopped) onEnded(failure)
        }
    }

    private fun connect(): Socket = Socket().apply {
        tcpNoDelay = true
        connect(InetSocketAddress(peer, peerPort), CONNECT_TIMEOUT_MS)
    }

    private fun rtspHandshake(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream())
        val output = BufferedOutputStream(socket.getOutputStream())
        val first = readRtsp(input)
        require(first.method == "OPTIONS" && first.cseq == 1) { "Expected phone OPTIONS CSeq 1" }
        writeResponse(output, first.cseq, "")

        writeRequest(output, "OPTIONS *", 1, "Require: org.wfa.wfd1.0\r\nlib_version: $LIB_VERSION\r\n")
        val options = readRtsp(input)
        require(options.status == 200 && options.cseq == 1) { "Phone rejected receiver OPTIONS" }

        val get = readRtsp(input)
        require(get.method == "GET_PARAMETER" && get.cseq == 2) { "Expected GET_PARAMETER CSeq 2" }
        val parameters = "wfd_video_formats: none\r\nwfd_audio_codecs: AAC 00000001 00\r\nwfd_client_rtp_ports: RTP/AVP/TCP;interleaved mode=play\r\nwfd_tcp_enable: 1\r\n"
        writeResponse(output, get.cseq, parameters)

        val audio = readRtsp(input)
        require(audio.method == "SET_PARAMETER" && audio.cseq == 3 && audio.body.contains("wfd_audio_codecs: AAC 00000001 00") && audio.body.contains("RTP/AVP/TCP")) {
            "Phone did not select the advertised AAC/TCP profile"
        }
        writeResponse(output, audio.cseq, "")

        val trigger = readRtsp(input)
        require(trigger.method == "SET_PARAMETER" && trigger.cseq == 4 && trigger.body.contains("wfd_trigger_method: SETUP")) {
            "Expected WFD SETUP trigger"
        }
        writeResponse(output, trigger.cseq, "")

        writeRequest(output, "SETUP $wfdUri/streamid=0", 2, "Transport: RTP/AVP/TCP;interleaved=0-1\r\n")
        val setup = readRtsp(input)
        require(setup.status == 200 && setup.cseq == 2) { "Phone rejected WFD SETUP" }
        val session = setup.headers["session"]?.substringBefore(';')?.trim()
            ?: error("WFD SETUP response has no Session")
        require(session.isNotBlank() && session.all(Char::isDigit)) { "Invalid WFD session id" }
        rtspSession = session

        writeRequest(output, "PLAY $wfdUri/streamid=0", 3, "Session: $session\r\n")
        var playResponseReceived = false
        var timeOffsetReceived = false
        while (!playResponseReceived || !timeOffsetReceived) {
            val message = readRtsp(input)
            if (message.status != 0) {
                require(!playResponseReceived && message.status == 200 && message.cseq == 3) {
                    "Phone rejected WFD PLAY (status=${message.status}, cseq=${message.cseq})"
                }
                playResponseReceived = true
                continue
            }

            when (message.method) {
                "TIME_OFFSET" -> {
                    require(!timeOffsetReceived && message.cseq == 5) { "Unexpected TIME_OFFSET CSeq ${message.cseq}" }
                    if (!playResponseReceived) {
                        Log.i(TAG, "MiPlay TIME_OFFSET arrived before PLAY response; acknowledging in order")
                    }
                    writeResponse(output, message.cseq, "", session)
                    timeOffsetReceived = true
                }
                "OPTIONS", "GET_PARAMETER", "SET_PARAMETER" -> {
                    Log.d(TAG, "MiPlay RTSP request interleaved with PLAY setup: ${message.method} CSeq ${message.cseq}")
                    writeResponse(output, message.cseq, "", session)
                }
                else -> error("Unexpected RTSP request during WFD PLAY: ${message.method} CSeq ${message.cseq}")
            }
        }
        Log.i(TAG, "MiPlay reverse RTSP ready; auxiliary keepalive and media sockets connected")
    }

    private fun readMedia(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream())
        val demuxer = MpegTsAacDemuxer(decoder::queue)
        while (!stopped.get()) {
            val marker = input.read()
            if (marker < 0) error("MiPlay media socket closed")
            require(marker == MEDIA_MAGIC) { "Invalid MiPlay media frame marker" }
            val lengthBytes = readExact(input, 3)
            val length = ((lengthBytes[0].toInt() and 0xff) shl 16) or
                ((lengthBytes[1].toInt() and 0xff) shl 8) or (lengthBytes[2].toInt() and 0xff)
            require(length in 12..MAX_MEDIA_FRAME) { "Invalid MiPlay media frame size: $length" }
            val rtp = readExact(input, length)
            require(rtp[0] == 0x80.toByte() && (rtp[1].toInt() and 0x7f) == RTP_MPEG_TS) {
                "Unsupported RTP profile in MiPlay media frame"
            }
            val payloadOffset = 12
            val payload = rtp.size - payloadOffset
            require(payload > 0 && payload % MpegTsAacDemuxer.TS_PACKET_SIZE == 0 && payload <= MAX_TS_PAYLOAD) {
                "Invalid MPEG-TS payload length: $payload"
            }
            onActivity()
            lastMediaAtMs = android.os.SystemClock.elapsedRealtime()
            var offset = payloadOffset
            while (offset < rtp.size) {
                demuxer.consume(rtp.copyOfRange(offset, offset + MpegTsAacDemuxer.TS_PACKET_SIZE))
                offset += MpegTsAacDemuxer.TS_PACKET_SIZE
            }
        }
    }

    /** Logs a quiet media leg without timing out or reconnecting it; Pause commonly stops packets. */
    private fun watchMediaGaps() {
        while (!stopped.get()) {
            Thread.sleep(GAP_WATCH_INTERVAL_MS)
            val now = android.os.SystemClock.elapsedRealtime()
            val quiet = now - lastMediaAtMs
            if (quiet >= GAP_NOTE_MS && now - lastGapNoteAtMs >= GAP_NOTE_MS) {
                lastGapNoteAtMs = now
                val message = "MiPlay media gap: no RTP packet for $quiet ms"
                Log.w(TAG, message)
                Diagnostics.record("miplay", message)
            }
        }
    }

    /** Phone keepalive requests continue on the RTSP leg while RTP/TS flows on the media leg. */
    private fun keepRtspAlive(socket: Socket) {
        try {
            socket.soTimeout = 0
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            while (!stopped.get()) {
                val request = readRtsp(input)
                when (request.method) {
                    "OPTIONS", "GET_PARAMETER", "SET_PARAMETER" -> writeResponse(output, request.cseq, "", rtspSession)
                    "VIDEO_LATENCY" -> Log.d(TAG, "MiPlay VIDEO_LATENCY received")
                    else -> error("Unexpected RTSP keepalive method ${request.method}")
                }
            }
        } catch (error: Exception) {
            if (!stopped.get()) {
                val reason = error.message ?: error.javaClass.simpleName
                Log.w(TAG, "MiPlay RTSP keepalive ended: $reason")
                close(reason)
                onEnded(reason)
            }
        }
    }

    private data class Rtsp(val method: String, val cseq: Int, val headers: Map<String, String>, val body: String, val status: Int = 0)

    private fun readRtsp(input: BufferedInputStream): Rtsp {
        val head = ByteArrayOutputStream()
        var matched = 0
        while (head.size() <= MAX_RTSP_BYTES && matched < 4) {
            val next = input.read()
            if (next < 0) error("RTSP connection closed")
            head.write(next)
            matched = when {
                matched == 0 && next == '\r'.code -> 1
                matched == 1 && next == '\n'.code -> 2
                matched == 2 && next == '\r'.code -> 3
                matched == 3 && next == '\n'.code -> 4
                next == '\r'.code -> 1
                else -> 0
            }
        }
        require(matched == 4 && head.size() <= MAX_RTSP_BYTES) { "RTSP headers exceeded limit" }
        val headerText = head.toByteArray().toString(Charsets.US_ASCII)
        val lines = headerText.split("\r\n")
        val first = lines.firstOrNull().orEmpty()
        val cseq = lines.drop(1).firstNotNullOfOrNull { line ->
            if (line.substringBefore(':').trim().equals("CSeq", true)) line.substringAfter(':').trim().toIntOrNull() else null
        } ?: error("RTSP request missing CSeq")
        val headers = lines.drop(1).mapNotNull { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) null else line.substring(0, colon).trim().lowercase() to line.substring(colon + 1).trim()
        }.toMap()
        val bodyLength = headers["content-length"]?.toIntOrNull() ?: 0
        require(bodyLength in 0..MAX_RTSP_BYTES) { "Invalid RTSP Content-Length" }
        val bodyBytes = readExact(input, bodyLength)
        val body = bodyBytes.toString(Charsets.US_ASCII)
        if (first.startsWith("RTSP/")) {
            val status = first.split(' ').getOrNull(1)?.toIntOrNull() ?: error("Invalid RTSP status")
            return Rtsp("", cseq, headers, body, status)
        }
        val method = first.substringBefore(' ')
        require(first.endsWith("RTSP/1.0")) { "Invalid RTSP request line" }
        return Rtsp(method, cseq, headers, body)
    }

    private fun writeRequest(output: BufferedOutputStream, request: String, cseq: Int, extra: String) {
        output.write("$request RTSP/1.0\r\nCSeq: $cseq\r\n$extra\r\n".toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun writeResponse(output: BufferedOutputStream, cseq: Int, body: String, session: String? = rtspSession) {
        val extra = buildString {
            if (session != null && cseq !in 1..2) append("Session: $session\r\n")
            if (body.isNotEmpty()) append("Content-Type: text/parameters\r\n")
            if (body.isNotEmpty()) append("Content-Length: ${body.toByteArray(Charsets.US_ASCII).size}\r\n")
        }
        output.write("RTSP/1.0 200 OK\r\nCSeq: $cseq\r\n$extra\r\n$body".toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun readExact(input: BufferedInputStream, size: Int): ByteArray {
        val bytes = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = input.read(bytes, offset, size - offset)
            if (read < 0) throw java.io.EOFException("Truncated MiPlay media/RTSP frame")
            offset += read
        }
        return bytes
    }

    private companion object {
        const val TAG = "CastBayMiPlay"
        const val CONNECT_TIMEOUT_MS = 5000
        const val RTSP_TIMEOUT_MS = 8000
        const val GAP_NOTE_MS = 1000
        const val GAP_WATCH_INTERVAL_MS = 250L
        const val MAX_RTSP_BYTES = 256 * 1024
        const val MAX_MEDIA_FRAME = 0xffffff
        const val MAX_TS_PAYLOAD = 1316
        const val MEDIA_MAGIC = 0x24
        const val RTP_MPEG_TS = 33
        const val LIB_VERSION = "audio-speaker-mico-cloud 2.1.5091615"
    }
}
