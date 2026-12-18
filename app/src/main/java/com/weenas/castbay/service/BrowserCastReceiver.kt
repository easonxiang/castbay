package com.weenas.castbay.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.webrtc.AudioTrack
import org.webrtc.audio.AudioDeviceModule
import org.webrtc.audio.JavaAudioDeviceModule
import org.webrtc.DataChannel
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaStream
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.util.concurrent.TimeUnit
import com.weenas.castbay.util.Log

/**
 * Receives one desktop-browser screen share. The Cloudflare Durable Object only forwards SDP and
 * ICE; encoded screen and audio tracks travel over WebRTC directly between the browser and TV.
 */
class BrowserCastReceiver(
    context: Context,
    private val canStart: () -> Boolean,
    private val isBusy: () -> Boolean = { !canStart() },
    private val allowTakeover: () -> Boolean = { false },
    private val onStarted: (VideoTrack) -> Unit,
    private val onStopped: () -> Unit,
    private val onFailure: (String) -> Unit,
    private val onSignalingReady: () -> Unit,
    private val onPairingState: (BrowserCastPairingState) -> Unit,
    private val onVideoSizeChanged: (Int, Int) -> Unit,
    private val onApprovalRequested: (BrowserCastRequester?) -> Unit,
    private val onConnectedRequesterChanged: (BrowserCastRequesterProfile?) -> Unit,
    private val onPhotoTransferState: (BrowserPhotoTransferState) -> Unit
) {
    private val appContext = context.applicationContext
    private val requesterProfileStore = BrowserCastRequesterProfileStore.forContext(appContext)
    private val remoteCastBase = appContext.getString(com.weenas.castbay.R.string.remote_cast_url).trimEnd('/')
    private val remoteCastWsBase = remoteCastBase
        .replaceFirst(Regex("^https:"), "wss:")
        .replaceFirst(Regex("^http:"), "ws:")
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val photoExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Browser-file-transfer")
    }
    private var pdfDescriptor: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var pdfFile: java.io.File? = null
    private var pdfDisplayState: BrowserPhotoTransferState? = null
    @Volatile private var requesterName = ""
    @Volatile private var pendingRequester: BrowserCastRequester? = null
    @Volatile private var photoDataChannel: DataChannel? = null
    @Volatile private var spaceChannel: DataChannel? = null
    @Volatile private var spaceOwner: String? = null
    @Volatile private var spaceDisplayOwner: String? = null
    private val fileSpace = BrowserFileSpace.get(appContext)
    private val spaceProtocol = BrowserFileSpaceProtocol(appContext, { spaceOwner?.takeIf {
        tvTrustStore.find(it) != null && appContext.getSharedPreferences("browser_file_space_settings", Context.MODE_PRIVATE).getBoolean("enabled", true)
    } },
        { bytes, binary -> spaceChannel?.takeIf { it.state() == DataChannel.State.OPEN }
            ?.send(DataChannel.Buffer(java.nio.ByteBuffer.wrap(bytes), binary)) == true },
        { send(JSONObject().put("type", "file.changed")) })
    private val spaceCleanup = object : Runnable {
        override fun run() {
            if (closed) return
            photoExecutor.execute {
                runCatching { fileSpace.cleanup() }.getOrNull()?.let { owners ->
                    if (spaceOwner?.let { it in owners } == true) send(JSONObject().put("type", "file.changed"))
                }
            }
            mainHandler.postDelayed(this, 60_000)
        }
    }
    private val photoTransfer = BrowserPhotoTransfer(appContext.cacheDir, { requesterName }, { state ->
        if (state.phase == BrowserPhotoTransferState.Phase.RECEIVING) closePdfDisplay()
        if (state.completedFile == null) mainHandler.post { if (!closed) onPhotoTransferState(state) }
        state.completedFile?.let { file ->
            photoExecutor.execute {
                if (state.contentType == "application/pdf") {
                    val firstPage = runCatching { openPdfAndRenderFirstPage(file) }.getOrNull()
                    if (firstPage != null && !closed) {
                        val displayState = state.copy(
                            completedFile = null, bitmap = firstPage.bitmap, pdfPageIndex = 0,
                            pdfPageCount = firstPage.pageCount
                        )
                        val canDisplay = synchronized(this) {
                            if (pdfRenderer == null) false else {
                                pdfDisplayState = displayState
                                true
                            }
                        }
                        if (canDisplay) {
                            mainHandler.post {
                                if (!closed) onPhotoTransferState(displayState)
                            }
                        } else {
                            file.delete()
                        }
                    } else {
                        closePdfDisplay()
                        file.delete()
                        mainHandler.post { if (!closed) onPhotoTransferState(BrowserPhotoTransferState()) }
                    }
                } else {
                    val bitmap = runCatching { decodePhoto(file) }.getOrNull()
                    file.delete()
                    if (bitmap != null && !closed) {
                        mainHandler.post {
                            if (!closed) onPhotoTransferState(state.copy(completedFile = null, bitmap = bitmap))
                        }
                    } else if (!closed) {
                        mainHandler.post { if (!closed) onPhotoTransferState(BrowserPhotoTransferState()) }
                    }
                }
            }
        }
    }, { file, mime -> if (mime == "application/pdf") hasPdfDocument(file) else isDecodablePhoto(file, mime) })
    private val _pairingState = MutableStateFlow<BrowserCastPairingState>(BrowserCastPairingState.Empty)
    val pairingState: StateFlow<BrowserCastPairingState> = _pairingState
    private val pairingStateMachine = BrowserCastPairingStateMachine()
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private val tvIdentity = BrowserCastTvIdentity(appContext, remoteCastBase, client)
    private val tvTrustStore = BrowserCastTvTrustStore(appContext)
    private val trustExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Browser-cast-trust").apply { isDaemon = true }
    }

    @Volatile private var activeCall: okhttp3.Call? = null
    @Volatile private var tvSessionToken: String? = null
    @Volatile private var pendingGrantRequester: BrowserCastRequester? = null
    private val callbackGenerations = BrowserCastReceiverGenerations()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var directSocket: WebSocket? = null
    @Volatile private var terminalSocket: WebSocket? = null
    @Volatile private var terminalGeneration = 0L
    @Volatile private var peer: PeerConnection? = null
    /** Track owned by the current remote sender transceiver, retained across cast-stopped. */
    @Volatile private var receiverVideoTrack: VideoTrack? = null
    /** Track exposed to the playback UI; cleared when the sender stops sharing. */
    @Volatile private var videoTrack: VideoTrack? = null
    @Volatile private var sink: VideoSink? = null
    @Volatile private var renderer: SurfaceViewRenderer? = null
    private val playbackGate = BrowserCastPlaybackGate()
    @Volatile private var remoteScreenRotation = 0
    @Volatile private var lastVideoSize = 0 to 0
    private val trackSink = VideoSink { frame ->
        val track = receiverVideoTrack ?: return@VideoSink
        val currentSink = sink
        val rotation = normalizedRotation(frame.rotation + effectiveScreenRotation(frame))
        val width = if (rotation % 180 == 0) frame.buffer.width else frame.buffer.height
        val height = if (rotation % 180 == 0) frame.buffer.height else frame.buffer.width
        if (lastVideoSize != (width to height)) {
            lastVideoSize = width to height
            Log.i(TAG, "Browser video geometry: buffer=${frame.buffer.width}x${frame.buffer.height}, frameRotation=${frame.rotation}, screenRotation=${remoteScreenRotation}, rendered=${width}x${height}")
            mainHandler.post { onVideoSizeChanged(width, height) }
            applyAutoScaling(width, height)
        }
        // The probe is attached as soon as onTrack fires, before the playback
        // UI creates its SurfaceViewRenderer. Otherwise waiting for the first
        // frame to show that UI would deadlock: no renderer means no sink, and
        // no sink means no first-frame callback.
        playbackGate.onFrame()?.let { generation ->
            Log.i(TAG, "First browser video frame received; starting playback")
            postStarted(track, generation)
        }
        if (currentSink != null) {
            if (rotation == frame.rotation) {
                currentSink.onFrame(frame)
            } else {
                frame.retain()
                val rotatedFrame = org.webrtc.VideoFrame(frame.buffer, rotation, frame.timestampNs)
                try { currentSink.onFrame(rotatedFrame) } finally { rotatedFrame.release() }
            }
        }
    }
    @Volatile private var webRtcPlaybackStats: PlaybackStats? = null
    @Volatile private var previousVideoBytesReceived: Long? = null
    @Volatile private var previousVideoBytesAtMs: Long = 0L
    @Volatile private var closed = false
    private var remoteDescriptionReady = false
    private val pendingCandidates = mutableListOf<IceCandidate>()
    private val lock = Any()
    private val keepalive = object : Runnable {
        override fun run() {
            if (closed) return
            val targets = listOfNotNull(
                socket?.let { "pairing" to it },
                directSocket?.let { "trusted invitation" to it }
            ).distinctBy { it.second }
            if (targets.isEmpty()) return
            for ((kind, target) in targets) {
                if (!target.send(KEEPALIVE_MESSAGE)) {
                    Log.w(TAG, "Could not send browser-cast $kind signaling keepalive")
                }
            }
            mainHandler.postDelayed(this, KEEPALIVE_INTERVAL_MS)
        }
    }
    private val terminalKeepalive = object : Runnable {
        override fun run() {
            val active = terminalSocket ?: return
            if (closed || active !== terminalSocket) return
            sendTerminalPresence(active)
            mainHandler.postDelayed(this, TERMINAL_KEEPALIVE_INTERVAL_MS)
        }
    }
    private var reconnectAttempt = 0
    private val reconnectSignaling = Runnable {
        if (!closed) {
            val peerState = synchronized(lock) { peer?.connectionState() }
            if (BrowserCastSignalingRecovery.preservePeerDuringPairingReconnect(peerState)) {
                Log.w(TAG, "Restarting pairing signaling while keeping connected WebRTC media peer")
            } else {
                Log.i(TAG, "Restarting browser-cast signaling with an unconnected media peer: $peerState")
                endSession()
            }
            socket?.cancel()
            socket = null
            start()
        }
    }
    private val restartAfterReject = Runnable {
        if (!closed) {
            Log.i(TAG, "Rotating browser-cast pairing code after rejection")
            socket?.close(1000, "rejected")
            socket = null
            start()
        }
    }
    private val approvalGate = BrowserCastApprovalGate(
        scheduleTimeout = { delayMs, action ->
            val runnable = Runnable { action() }
            mainHandler.postDelayed(runnable, delayMs)
            val cancel: () -> Unit = { mainHandler.removeCallbacks(runnable) }
            cancel
        },
        sendSignal = { type, alwaysAllow ->
            val message = JSONObject().put("type", type)
            if (type == "approve" && alwaysAllow) message.put("alwaysAllow", true)
            val sent = send(message)
            Log.i(TAG, "Sent browser-cast approval signal type=$type, alwaysAllow=$alwaysAllow, sent=$sent")
        },
        onPendingChanged = { requester ->
            pendingRequester = requester
            if (requester != null) requesterName = requester.displayName.orEmpty().takeBrowserCastCodePoints(80)
            mainHandler.post { if (!closed) onApprovalRequested(requester) }
        },
        onRejected = {
            mainHandler.removeCallbacks(restartAfterReject)
            mainHandler.postDelayed(restartAfterReject, REJECT_RESTART_DELAY_MS)
        }
    )
    private var factory: PeerConnectionFactory? = null
    private var audioDeviceModule: AudioDeviceModule? = null
    private var eglBase: EglBase? = null

    fun start() {
        mainHandler.removeCallbacks(spaceCleanup)
        mainHandler.post(spaceCleanup)
        val (requestGeneration, pendingState) = pairingStateMachine.beginRefresh()
        val previousCode = pendingState.displayedCode
        closed = false
        activeCall?.cancel()
        activeCall = null
        socket?.close(1000, "pairing refreshed")
        socket = null
        mainHandler.removeCallbacks(reconnectSignaling)
        mainHandler.removeCallbacks(restartAfterReject)
        remoteScreenRotation = 0
        lastVideoSize = 0 to 0
        webRtcPlaybackStats = null
        previousVideoBytesReceived = null
        previousVideoBytesAtMs = 0L
        mainHandler.post {
            if (isCurrent(requestGeneration)) publishPairingState(pendingState)
        }
        Log.i(TAG, "Registering browser-cast pairing")
        trustExecutor.execute {
            if (!isCurrent(requestGeneration)) return@execute
            tvSessionToken = runCatching { tvIdentity.authenticate() }.getOrNull()
            tvSessionToken?.let { token ->
                tvIdentity.grants(token)?.let { remote ->
                    val before = tvTrustStore.load().map { it.pairwiseId }.toSet()
                    tvTrustStore.reconcile(remote)
                    val after = tvTrustStore.load().map { it.pairwiseId }.toSet()
                    (before - after).forEach { fileSpace.clear(it) }
                }
            }
            if (!isCurrent(requestGeneration)) return@execute
            tvSessionToken?.let { connectTerminalControl(it) }
            registerPairing(requestGeneration, previousCode, tvSessionToken)
        }
    }

    private fun registerPairing(requestGeneration: Long, previousCode: String?, identityToken: String?) {
        val builder = Request.Builder()
            .url("$remoteCastBase/api/remote-cast/pairing")
            .post("{}".toRequestBody(JSON_MEDIA_TYPE))
        identityToken?.let { builder.header("Authorization", "Bearer $it") }
        val request = builder.build()
        client.newCall(request).also { activeCall = it }.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                if (activeCall === call) activeCall = null
                if (!isCurrent(requestGeneration) || call.isCanceled()) return
                Log.w(TAG, "Could not register browser-cast pairing: ${e.javaClass.simpleName}: ${e.message}")
                postPairingState(BrowserCastPairingState.Failed(previousCode), requestGeneration)
                reportPairingFailureUnlessMediaIsActive()
                scheduleSignalingReconnect()
            }

            override fun onResponse(call: okhttp3.Call, response: Response) {
                if (activeCall === call) activeCall = null
                response.use {
                    if (!isCurrent(requestGeneration) || call.isCanceled()) return
                    val payload = if (it.isSuccessful) runCatching { JSONObject(it.body?.string().orEmpty()) }.getOrNull() else null
                    val code = payload?.optString("code")?.takeIf { value -> value.matches(Regex("\\d{6}")) }
                    val token = payload?.optString("receiverToken")?.takeIf { value -> value.matches(Regex("[a-f0-9]{64}")) }
                    if (code == null || token == null) {
                        Log.w(TAG, "Browser-cast pairing registration failed with HTTP ${it.code}")
                        postPairingState(BrowserCastPairingState.Failed(previousCode), requestGeneration)
                        reportPairingFailureUnlessMediaIsActive()
                        scheduleSignalingReconnect()
                        return
                    }
                    Log.i(TAG, "Browser-cast pairing registered successfully")
                    connectSignaling(code, token, requestGeneration, previousCode, identityToken)
                }
            }
        })
    }

    private fun connectSignaling(pairingCode: String, token: String, requestGeneration: Long, previousCode: String?, identityToken: String?) {
        if (!isCurrent(requestGeneration)) return
        var signalingOpened = false
        val requestBuilder = Request.Builder()
            .url("$remoteCastWsBase/api/remote-cast/socket?code=$pairingCode&role=receiver&token=$token&approval=1")
        identityToken?.let { requestBuilder.header("Authorization", "Bearer $it") }
        val request = requestBuilder.build()
        val newSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!isCurrent(requestGeneration)) return
                signalingOpened = true
                reconnectAttempt = 0
                mainHandler.removeCallbacks(keepalive)
                mainHandler.postDelayed(keepalive, KEEPALIVE_INTERVAL_MS)
                Log.i(TAG, "Browser-cast signaling connected; pairing code is active")
                postPairingState(BrowserCastPairingState.Ready(pairingCode), requestGeneration)
                postSignalingReady()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!isCurrent(requestGeneration)) return
                if (directSocket != null) {
                    val incomingType = runCatching { JSONObject(text).optString("type") }.getOrNull()
                    if (incomingType == "peer-joined") webSocket.send(JSONObject().put("type", "reject").toString())
                    return
                }
                handleMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!isCurrent(requestGeneration)) return
                stopPairingKeepaliveIfNoDirectSession()
                Log.w(TAG, "Browser-cast signaling failed: ${t.javaClass.simpleName}: ${t.message}; http=${response?.code}")
                postPairingState(BrowserCastPairingState.Failed(if (signalingOpened) pairingCode else previousCode), requestGeneration)
                reportPairingFailureUnlessMediaIsActive()
                scheduleSignalingReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!isCurrent(requestGeneration)) return
                stopPairingKeepaliveIfNoDirectSession()
                postPairingState(BrowserCastPairingState.Failed(if (signalingOpened) pairingCode else previousCode), requestGeneration)
                reportPairingFailureUnlessMediaIsActive()
                scheduleSignalingReconnect()
            }
        })
        synchronized(lock) {
            if (isCurrent(requestGeneration)) socket = newSocket else newSocket.cancel()
        }
    }

    fun setVideoSink(value: VideoSink?) {
        synchronized(lock) {
            sink = value
        }
    }

    private fun effectiveScreenRotation(frame: org.webrtc.VideoFrame): Int {
        // Some mobile browsers keep encoded frames in portrait-native dimensions after the
        // display rotates instead of carrying orientation in the WebRTC video frame.
        return if (frame.rotation % 180 == 0 && frame.buffer.height > frame.buffer.width && remoteScreenRotation % 180 != 0) {
            remoteScreenRotation
        } else if (frame.rotation == 0 && remoteScreenRotation == 180) {
            180
        } else 0
    }

    private fun normalizedRotation(rotation: Int) = ((rotation % 360) + 360) % 360

    private fun applyAutoScaling(width: Int, height: Int) {
        val target = renderer ?: return
        if (width <= 0 || height <= 0) return
        val mode = BrowserCastScaleMode.forFrame(width, height)
        val scaling = when (mode) {
            BrowserCastScaleMode.FILL -> org.webrtc.RendererCommon.ScalingType.SCALE_ASPECT_FILL
            BrowserCastScaleMode.FIT -> org.webrtc.RendererCommon.ScalingType.SCALE_ASPECT_FIT
        }
        Log.i(TAG, "Browser auto scaling selected: $mode for ${width}x$height")
        mainHandler.post { target.setScalingType(scaling) }
    }

    fun attachRenderer(renderer: SurfaceViewRenderer) {
        val context = eglBase?.eglBaseContext ?: return
        renderer.init(context, null)
        // Fixed-size Surface scaling derives a landscape buffer from the TV layout even when
        // a phone sends portrait frames (for example 496x1080 -> 496x279 on a 16:9 TV).
        // Keep the Surface at its layout size and let WebRTC's renderer apply FIT scaling.
        renderer.setEnableHardwareScaler(false)
        renderer.setScalingType(org.webrtc.RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        this.renderer = renderer
        setVideoSink(renderer)
        // The first decoded frame can arrive before this renderer exists. Apply
        // the remembered geometry now so the initial mode is not stuck at FIT.
        lastVideoSize.takeIf { it.first > 0 && it.second > 0 }?.let { (width, height) ->
            applyAutoScaling(width, height)
        }
    }

    fun detachRenderer(renderer: SurfaceViewRenderer) {
        if (this.renderer === renderer) this.renderer = null
        if (sink === renderer) setVideoSink(null)
        renderer.release()
    }

    /** WebRTC exposes its decoder and receive pipeline separately from CastBay's AirPlay renderer. */
    fun playbackStats(): PlaybackStats? {
        val connection = peer ?: return webRtcPlaybackStats
        connection.getStats { report ->
            if (peer !== connection) return@getStats
            val stats = report.statsMap.values
            val video = stats.firstOrNull {
                it.type == "inbound-rtp" &&
                    (it.getString("kind") == "video" || it.getString("mediaType") == "video")
            } ?: return@getStats
            val codec = stats.firstOrNull { it.id == video.getString("codecId") }
            val audio = stats.firstOrNull {
                it.type == "inbound-rtp" &&
                    (it.getString("kind") == "audio" || it.getString("mediaType") == "audio")
            }
            val audioCodec = audio?.let { inbound -> stats.firstOrNull { it.id == inbound.getString("codecId") } }
            val now = android.os.SystemClock.elapsedRealtime()
            val bytes = video.getLong("bytesReceived")
            val previousBytes = previousVideoBytesReceived
            val previousAt = previousVideoBytesAtMs
            val bitrate = if (bytes != null && previousBytes != null && now > previousAt) {
                ((bytes - previousBytes).coerceAtLeast(0L) * 8_000L / (now - previousAt)).takeIf { it > 0 }
            } else null
            if (bytes != null) {
                previousVideoBytesReceived = bytes
                previousVideoBytesAtMs = now
            }
            val candidatePair = stats.firstOrNull {
                it.type == "candidate-pair" && it.getString("state") == "succeeded" &&
                    (it.getBoolean("selected") == true || it.getBoolean("nominated") == true)
            }
            val extra = buildList {
                candidatePair?.getDouble("currentRoundTripTime")?.let { add("RTT" to "${(it * 1000).toInt()} ms") }
                video.getLong("packetsLost")?.let { add("Lost packets" to it.coerceAtLeast(0L).toString()) }
                audio?.getLong("packetsReceived")?.let { add("Audio packets" to it.toString()) }
            }
            val decoder = video.getString("decoderImplementation")
            webRtcPlaybackStats = PlaybackStats(
                source = "Browser screen mirroring · WebRTC",
                video = VideoStats(
                    codec = StatsFormat.codecName(codec?.getString("mimeType")),
                    width = video.getLong("frameWidth")?.toInt() ?: 0,
                    height = video.getLong("frameHeight")?.toInt() ?: 0,
                    fps = video.getDouble("framesPerSecond"),
                    bitrateBps = bitrate,
                    decoder = decoder,
                    droppedFrames = video.getLong("framesDropped") ?: 0L
                ),
                audio = audio?.let {
                    AudioStats(
                        codec = StatsFormat.codecName(audioCodec?.getString("mimeType")),
                        decoder = it.getString("decoderImplementation")
                    )
                },
                extra = extra
            )
        }
        return webRtcPlaybackStats
    }

    fun endSession() {
        callbackGenerations.invalidatePeerRequests()
        photoTransfer.clear()
        spaceProtocol.close()
        BrowserSpacePlayback.close()
        spaceOwner = null
        spaceDisplayOwner = null
        spaceChannel = null
        mainHandler.removeCallbacks(spaceCleanup)
        if (!closed) mainHandler.post(spaceCleanup)
        closePdfDisplay()
        requesterName = ""
        pendingRequester = null
        onConnectedRequesterChanged(null)
        photoDataChannel = null
        send(JSONObject().put("type", "leave").put("reason", "receiver-ended"))
        remoteScreenRotation = 0
        lastVideoSize = 0 to 0
        webRtcPlaybackStats = null
        previousVideoBytesReceived = null
        previousVideoBytesAtMs = 0L
        synchronized(lock) { releasePeerLocked() }
        if (!closed) postStopped()
    }

    fun dismissPhoto() {
        spaceDisplayOwner = null
        photoTransfer.clear()
        BrowserSpacePlayback.close()
        closePdfDisplay()
        onPhotoTransferState(BrowserPhotoTransferState())
    }

    fun showPdfPage(index: Int) {
        photoExecutor.execute {
            val nextState = renderPdfPage(index) ?: return@execute
            mainHandler.post {
                if (!closed) onPhotoTransferState(nextState)
            }
        }
    }

    fun cancelPhotoTransfer() {
        val message = photoTransfer.cancelCurrent() ?: return
        photoDataChannel?.takeIf { it.state() == DataChannel.State.OPEN }?.send(
            DataChannel.Buffer(java.nio.ByteBuffer.wrap(message.toByteArray(Charsets.UTF_8)), false)
        )
    }

    fun hasVideoTrack(): Boolean = videoTrack != null

    fun answerApproval(allow: Boolean) {
        answerApproval(allow, false)
    }

    fun answerApproval(allow: Boolean, alwaysAllow: Boolean) {
        if (!approvalGate.isPending()) return
        if (allow) {
            val requester = pendingRequester ?: BrowserCastRequester()
            pendingGrantRequester = requester.takeIf { it.pairwiseId != null }
            val profile = requesterProfileStore.refresh(requester)
            onConnectedRequesterChanged(profile)
        }
        // A new account must receive a persistent grant before it can connect.
        val canGrant = pendingRequester?.pairwiseId != null
        approvalGate.answer(allow && canGrant, allow && canGrant)
    }

    fun trustedBrowserAccounts(): List<BrowserCastTrustedAccount> = tvTrustStore.load()

    fun revokeTrustedBrowserAccount(pairwiseId: String) {
        tvTrustStore.remove(pairwiseId)
        fileSpace.clear(pairwiseId)
        if (spaceOwner == pairwiseId) endSession()
        trustExecutor.execute {
            val token = tvSessionToken ?: tvIdentity.authenticate()?.also { tvSessionToken = it }
            if (token != null && !tvIdentity.revoke(pairwiseId, token)) {
                Log.w(TAG, "Could not synchronize a TV-side trusted account revocation")
            }
        }
    }

    fun stop() {
        closed = true
        callbackGenerations.invalidatePeerRequests()
        callbackGenerations.invalidateDirectSockets()
        photoTransfer.clear()
        spaceProtocol.close()
        BrowserSpacePlayback.close()
        spaceOwner = null
        spaceDisplayOwner = null
        spaceChannel = null
        mainHandler.removeCallbacks(spaceCleanup)
        closePdfDisplay()
        requesterName = ""
        pendingRequester = null
        onConnectedRequesterChanged(null)
        pairingStateMachine.stop()
        activeCall?.cancel()
        activeCall = null
        mainHandler.removeCallbacks(reconnectSignaling)
        mainHandler.removeCallbacks(restartAfterReject)
        mainHandler.removeCallbacks(keepalive)
        mainHandler.removeCallbacks(terminalKeepalive)
        approvalGate.reset()
        publishPairingState(BrowserCastPairingState.Empty)
        socket?.close(1000, "receiver stopped")
        socket = null
        directSocket?.close(1000, "receiver stopped")
        directSocket = null
        terminalSocket?.close(1000, "receiver stopped")
        terminalSocket = null
        terminalGeneration++
        synchronized(lock) { releasePeerLocked() }
        audioDeviceModule?.release()
        audioDeviceModule = null
        factory?.dispose()
        factory = null
        eglBase?.release()
        eglBase = null
        photoExecutor.shutdownNow()
        trustExecutor.shutdown()
        client.dispatcher.executorService.execute { client.connectionPool.evictAll() }
    }

    private fun isCurrent(requestGeneration: Long): Boolean = !closed && pairingStateMachine.isCurrent(requestGeneration)

    private fun postPairingState(state: BrowserCastPairingState, requestGeneration: Long) {
        mainHandler.post {
            if (!closed && pairingStateMachine.publish(requestGeneration, state)) publishPairingState(state)
        }
    }

    private fun publishPairingState(state: BrowserCastPairingState) {
        _pairingState.value = state
        onPairingState(state)
    }

    private fun releasePeerLocked() {
        playbackGate.stop()
        receiverVideoTrack?.let { track ->
            track.removeSink(trackSink)
            track.setEnabled(false)
        }
        receiverVideoTrack = null
        videoTrack = null
        remoteDescriptionReady = false
        peer?.close()
        peer?.dispose()
        peer = null
        pendingCandidates.clear()
    }

    private fun handleMessage(raw: String) {
        if (raw.length > MAX_SIGNALING_MESSAGE_CHARS) {
            Log.w(TAG, "Ignoring oversized signaling message (${raw.length} chars)")
            return
        }
        val message = runCatching { JSONObject(raw) }.getOrNull() ?: return
        when (message.optString("type")) {
            "file.list", "file.quota", "file.show", "file.delete", "file.setExpiry", "file.control", "file.download" -> {
                val owner = spaceOwner
                if (owner != null && tvTrustStore.find(owner) != null) {
                    photoExecutor.execute { handleSpaceCommand(owner, message) }
                }
            }
            "joined" -> Log.d(TAG, "Browser-cast receiver joined signaling room")
            "keepalive" -> Unit
            "direct-invite" -> handleDirectInvite(message)
            "peer-joined" -> {
                spaceOwner = null
                spaceDisplayOwner = null
                spaceProtocol.close()
                Log.i(TAG, "A browser requested to cast to this TV")
                val requester = parseRequester(message, appContext.getString(com.weenas.castbay.R.string.avatar_origin))
                val pairwiseId = requester.pairwiseId
                val version = requester.grantVersion
                pendingGrantRequester = null
                val generation = callbackGenerations.nextPeerRequest()
                val localGrant = pairwiseId?.let(tvTrustStore::find)
                val token = tvSessionToken
                if (localGrant == null || token == null || version == null) {
                    approvalGate.onPeerJoined(canStart(), requester)
                } else {
                    trustExecutor.execute {
                        val remoteGrants = tvIdentity.grants(token)
                        val trusted = remoteGrants?.let { remote ->
                            val before = tvTrustStore.load().map { it.pairwiseId }.toSet()
                            tvTrustStore.reconcile(remote)
                            val after = tvTrustStore.load().map { it.pairwiseId }.toSet()
                            (before - after).forEach { fileSpace.clear(it) }
                            BrowserCastTrustPolicy.isAllowed(pairwiseId, version, tvTrustStore.load(), remote)
                        } == true
                        if (closed || !callbackGenerations.isCurrentPeerRequest(generation)) return@execute
                        if (trusted) {
                            spaceOwner = pairwiseId
                            requesterProfileStore.refresh(requester)
                            onConnectedRequesterChanged(requesterProfileStore.load())
                            Log.i(TAG, "A previously trusted browser reconnected")
                        } else if (remoteGrants == null) {
                            Log.w(TAG, "Could not verify browser trust; asking for TV approval")
                        }
                        approvalGate.onPeerJoined(canStart(), requester, autoApprove = trusted)
                    }
                }
            }
            "trust-grant-result" -> {
                val status = message.optString("status")
                val pairwiseId = message.optString("pairwiseId").takeIf { it.matches(PAIRWISE_ID) }
                val version = message.optInt("version", 0)
                val requester = pendingGrantRequester
                if (status == "saved" && pairwiseId != null && version > 0 && requester != null) {
                    tvTrustStore.allow(pairwiseId, version, requester)
                    spaceOwner = pairwiseId
                    Log.i(TAG, "A browser account was saved in the TV trusted list")
                } else if (requester != null) {
                    spaceOwner = null
                    Log.w(TAG, "The TV could not save the trust grant")
                }
                pendingGrantRequester = null
            }
            "offer" -> {
                if (approvalGate.isPending()) {
                    Log.w(TAG, "Ignoring browser-cast offer before user approval")
                    return
                }
                val sdp = message.optString("sdp").takeIf(String::isNotBlank) ?: return
                Log.i(TAG, "Received browser-cast offer (${sdp.length} chars)")
                if (!canStart()) {
                    send(JSONObject().put("type", "leave").put("reason", "busy"))
                    postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_busy))
                    return
                }
                acceptOffer(sdp)
            }
            "candidate" -> {
                val candidate = message.optString("candidate").takeIf(String::isNotBlank) ?: return
                val ice = IceCandidate(
                    message.optString("sdpMid").takeIf { it != "null" },
                    message.optInt("sdpMLineIndex", 0), candidate
                )
                val (connection, queued) = synchronized(lock) {
                    val current = peer
                    if (current == null || !remoteDescriptionReady) {
                        if (pendingCandidates.size < MAX_PENDING_CANDIDATES) pendingCandidates += ice
                        current to true
                    } else current to false
                }
                if (queued) {
                    Log.d(TAG, "Queued remote ICE candidate; pending=${synchronized(lock) { pendingCandidates.size }}")
                } else {
                    // PeerConnection calls may wait for WebRTC's signaling thread. Never invoke
                    // them while holding this lock: setRemoteDescription's callback needs it too.
                    Log.d(TAG, "Applied remote ICE candidate: ${connection?.addIceCandidate(ice)}")
                }
            }
            "cast-stopped" -> {
                // The sender stopped the current cast but keeps the pairing,
                // peer and data channels. Leave the playback UI without
                // ending the session or rotating the pairing code.
                Log.i(TAG, "Browser cast stopped; keeping pairing and PeerConnection")
                playbackGate.stop()
                lastVideoSize = 0 to 0
                synchronized(lock) {
                    // Keep the transceiver's receiver track and probe sink:
                    // this PeerConnection is reused for later shares, and
                    // onTrack is not guaranteed to fire again when its sender
                    // replaces a track. The renderer is removed with the UI.
                    videoTrack = null
                }
                postStopped()
            }
            "peer-left", "leave" -> {
                callbackGenerations.invalidatePeerRequests()
                val hadPeer = synchronized(lock) { peer != null }
                approvalGate.onPeerLeft()
                endSession()
                if (hadPeer && !closed) {
                    mainHandler.removeCallbacks(restartAfterReject)
                    mainHandler.postDelayed(restartAfterReject, REJECT_RESTART_DELAY_MS)
                }
            }
            "expired" -> {
                endSession()
                // The old code is already invalid, but keep it visible as a dimmed placeholder
                // while the replacement code and signaling socket are being established.
                start()
            }
        }
    }

    private fun connectTerminalControl(identityToken: String) {
        val generation = ++terminalGeneration
        val request = Request.Builder()
            .url("$remoteCastWsBase/api/remote-cast/terminal/socket")
            .header("Authorization", "Bearer $identityToken")
            .build()
        val newSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (closed || generation != terminalGeneration) { webSocket.close(1000, "stale terminal session"); return }
                terminalSocket = webSocket
                sendTerminalPresence(webSocket)
                mainHandler.removeCallbacks(terminalKeepalive)
                mainHandler.postDelayed(terminalKeepalive, TERMINAL_KEEPALIVE_INTERVAL_MS)
                Log.i(TAG, "Trusted-terminal control channel connected")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (closed || generation != terminalGeneration || text.length > MAX_SIGNALING_MESSAGE_CHARS) return
                val event = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (event.optString("type")) {
                    "direct-invite" -> handleDirectInvite(event)
                    "grant-revoked" -> {
                        val pairwiseId = event.optString("pairwiseId").takeIf { it.matches(PAIRWISE_ID) }
                        if (pairwiseId != null) {
                            tvTrustStore.remove(pairwiseId)
                            fileSpace.clear(pairwiseId)
                            if (spaceOwner == pairwiseId) endSession()
                            Log.i(TAG, "A browser account trust grant was revoked remotely")
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (generation != terminalGeneration || closed) return
                mainHandler.removeCallbacks(terminalKeepalive)
                terminalSocket = null
                Log.w(TAG, "Trusted-terminal control channel failed: ${t.javaClass.simpleName}; http=${response?.code}")
                scheduleTerminalReconnect(identityToken, generation)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (generation != terminalGeneration || closed) return
                mainHandler.removeCallbacks(terminalKeepalive)
                terminalSocket = null
                scheduleTerminalReconnect(identityToken, generation)
            }
        })
        if (generation == terminalGeneration && !closed) terminalSocket = newSocket else newSocket.cancel()
    }

    private fun scheduleTerminalReconnect(identityToken: String, generation: Long) {
        mainHandler.postDelayed({
            if (!closed && terminalGeneration == generation && terminalSocket == null) trustExecutor.execute {
                if (closed || terminalGeneration != generation || terminalSocket != null) return@execute
                val refreshed = runCatching { tvIdentity.authenticate() }.getOrNull() ?: identityToken
                tvSessionToken = refreshed
                connectTerminalControl(refreshed)
            }
        }, TERMINAL_RECONNECT_DELAY_MS)
    }

    private fun handleSpaceCommand(owner: String, message: JSONObject) {
        if (spaceOwner != owner || tvTrustStore.find(owner) == null ||
            !appContext.getSharedPreferences("browser_file_space_settings", Context.MODE_PRIVATE).getBoolean("enabled", true)) return
        val requestId = message.optString("requestId").takeIf { BrowserFileSpace.isId(it) } ?: return
        val type = message.optString("type")
        val id = message.optString("fileId")
        val result = JSONObject().put("type", "file.result").put("requestId", requestId).put("operation", type)
        try {
            when (type) {
                "file.list" -> {
                    val all = fileSpace.list(owner)
                    val offset = message.optInt("offset", 0).coerceIn(0, all.size)
                    val entries = all.drop(offset).take(50)
                    result.put("nextOffset", if (offset + entries.size < all.size) offset + entries.size else JSONObject.NULL)
                    result.put("files", org.json.JSONArray().apply { entries.forEach { put(it.json()) } })
                    result.put("quota", fileSpace.quota(owner))
                }
                "file.download" -> {
                    val transfer = message.optString("transferId")
                    if (!BrowserFileSpace.isId(transfer)) error("invalid_action")
                    spaceProtocol.text(JSONObject().put("type", "file.download").put("transferId", transfer).put("fileId", id).toString())
                    return
                }
                "file.quota" -> result.put("quota", fileSpace.quota(owner))
                "file.delete" -> check(fileSpace.delete(owner, id)) { "not_found" }
                "file.setExpiry" -> check(fileSpace.setExpiry(owner, id, message.optLong("expiresAt", 0))) { "invalid_expiry" }
                "file.show" -> {
                    val entry = fileSpace.get(owner, id) ?: error("not_found")
                    mainHandler.post {
                        val reason = when {
                            closed || spaceOwner != owner || tvTrustStore.find(owner) == null -> "not_found"
                            !canStart() -> "receiver_busy"
                            !runCatching { showSpaceEntry(entry) }.getOrDefault(false) -> "unsupported_codec"
                            else -> null
                        }
                        result.put("ok", reason == null)
                        if (reason != null) result.put("reason", reason)
                        send(result)
                    }
                    return
                }
                "file.control" -> {
                    val action = message.optString("action")
                    require(action in setOf("pause", "resume", "stop", "next", "previous")) { "invalid_action" }
                    require(spaceDisplayOwner == owner) { "not_found" }
                    mainHandler.post {
                        if (!closed && spaceOwner == owner) when (action) {
                            "next", "previous" -> renderPdfPageForSpace(action == "next")
                            "stop" -> dismissPhoto()
                            else -> BrowserSpacePlayback.control(action)
                        }
                    }
                }
                else -> error("invalid_action")
            }
            result.put("ok", true)
            if (type == "file.delete" || type == "file.setExpiry") send(JSONObject().put("type", "file.changed"))
        } catch (e: Exception) {
            result.put("ok", false).put("reason", e.message?.takeIf { it in setOf("not_found", "invalid_expiry", "invalid_action") } ?: "storage_unavailable")
        }
        send(result)
    }

    private fun showSpaceEntry(entry: BrowserFileSpace.Entry): Boolean {
        if (!canStart() || !entry.file.isFile) return false
        closePdfDisplay()
        val state = BrowserPhotoTransferState(phase = BrowserPhotoTransferState.Phase.COMPLETE,
            fileName = entry.name, senderName = requesterName, receivedBytes = entry.size, totalBytes = entry.size,
            contentType = entry.mime, localFile = entry.file)
        when {
            entry.mime == "application/pdf" -> {
                val page = runCatching { openPdfAndRenderFirstPage(entry.file) }.getOrNull() ?: return false
                val display = state.copy(bitmap = page.bitmap, pdfPageCount = page.pageCount)
                pdfDisplayState = display
                onPhotoTransferState(display)
            }
            entry.mime.startsWith("image/") -> {
                val bitmap = runCatching { decodePhoto(entry.file) }.getOrNull() ?: return false
                onPhotoTransferState(state.copy(bitmap = bitmap))
            }
            else -> onPhotoTransferState(state)
        }
        spaceDisplayOwner = spaceOwner
        return true
    }

    private fun renderPdfPageForSpace(next: Boolean) {
        val current = pdfDisplayState ?: return
        renderPdfPage(current.pdfPageIndex + if (next) 1 else -1)?.let(onPhotoTransferState)
    }

    fun setFileSpaceEnabled(enabled: Boolean) {
        appContext.getSharedPreferences("browser_file_space_settings", Context.MODE_PRIVATE)
            .edit().putBoolean("enabled", enabled).apply()
        if (!enabled) {
            fileSpace.clear()
            if (spaceOwner != null) endSession()
        }
    }

    fun clearFileSpace(owner: String?) {
        fileSpace.clear(owner)
        val activeOwner = spaceOwner
        if (activeOwner != null && (owner == null || owner == activeOwner)) {
            send(JSONObject().put("type", "file.changed"))
        }
    }

    private fun handleDirectInvite(message: JSONObject) {
        val inviteId = message.optString("inviteId").takeIf { it.matches(INVITE_ID) } ?: return
        val roomId = message.optString("roomId").takeIf { it.matches(ROOM_ID) } ?: return rejectInvite(inviteId)
        val receiverToken = message.optString("receiverToken").takeIf { it.matches(ROOM_ID) } ?: return rejectInvite(inviteId)
        val pairwiseId = message.optString("pairwiseId").takeIf { it.matches(PAIRWISE_ID) } ?: return rejectInvite(inviteId)
        val version = message.optInt("grantVersion", 0).takeIf { it > 0 } ?: return rejectInvite(inviteId)
        val expiresAt = message.optLong("expiresAt", 0L)
        if (expiresAt <= System.currentTimeMillis() || !canStart()) return rejectInvite(inviteId)
        val token = tvSessionToken ?: return rejectInvite(inviteId)
        if (tvTrustStore.find(pairwiseId)?.version != version) return rejectInvite(inviteId)
        spaceOwner = pairwiseId
        val requester = message.optJSONObject("requester")?.let { parseRequester(JSONObject().put("requester", it), appContext.getString(com.weenas.castbay.R.string.avatar_origin)) }
        val directGeneration = callbackGenerations.nextDirectSocket()
        val request = Request.Builder()
            .url("$remoteCastWsBase/api/remote-cast/direct-receiver?room=$roomId")
            .header("Authorization", "Bearer $token")
            .header("X-Cast-Receiver-Token", receiverToken)
            .build()
        directSocket?.close(1000, "replaced direct invite")
        val newSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (closed || !callbackGenerations.isCurrentDirectSocket(directGeneration) || !canStart()) {
                    webSocket.close(1000, "terminal unavailable")
                    rejectInvite(inviteId)
                    return
                }
                directSocket = webSocket
                mainHandler.removeCallbacks(keepalive)
                mainHandler.postDelayed(keepalive, KEEPALIVE_INTERVAL_MS)
                Log.i(TAG, "Joined signaling room from trusted-terminal invitation")
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!closed && callbackGenerations.isCurrentDirectSocket(directGeneration)) handleMessage(text)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!callbackGenerations.isCurrentDirectSocket(directGeneration) || closed) return
                if (directSocket === webSocket) directSocket = null
                Log.w(TAG, "Trusted-terminal invitation signaling failed: ${t.javaClass.simpleName}; http=${response?.code}")
                endSession()
                rejectInvite(inviteId)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (directSocket === webSocket) directSocket = null
                if (callbackGenerations.isCurrentDirectSocket(directGeneration) && !closed) {
                    approvalGate.onPeerLeft()
                    endSession()
                }
            }
        })
        if (!closed && callbackGenerations.isCurrentDirectSocket(directGeneration)) directSocket = newSocket else newSocket.cancel()
        requester?.let { requesterName = it.displayName.orEmpty().takeBrowserCastCodePoints(80) }
        Log.i(TAG, "Accepted trusted-terminal invitation locally; grantVersion=$version")
    }

    private fun rejectInvite(inviteId: String) {
        terminalSocket?.send(JSONObject().put("type", "invite-rejected").put("inviteId", inviteId).toString())
    }

    private fun acceptOffer(sdp: String) {
        val connection = synchronized(lock) { peer ?: createPeerLocked() ?: return }
        synchronized(lock) { remoteDescriptionReady = false }
        Log.i(TAG, "Applying offer: audio=${Regex("(?m)^m=audio ").findAll(sdp).count()}, video=${Regex("(?m)^m=video ").findAll(sdp).count()}, candidates=${Regex("(?m)^a=candidate:").findAll(sdp).count()}")
        Log.i(TAG, "Calling setRemoteDescription; signaling=${connection.signalingState()}, ice=${connection.iceConnectionState()}")
        mainHandler.postDelayed({
            if (peer === connection && connection.connectionState() != PeerConnection.PeerConnectionState.CONNECTED) {
                Log.w(TAG, "Negotiation still pending after 15s; signaling=${connection.signalingState()}, ice=${connection.iceConnectionState()}, remoteDescription=${connection.remoteDescription?.type}")
            }
        }, 15_000L)
        connection.setRemoteDescription(object : SdpObserver {
            override fun onSetSuccess() {
                Log.i(TAG, "Remote offer applied; signaling=${connection.signalingState()}")
                Log.d(TAG, "Taking ICE queue lock after remote offer")
                val queuedCandidates = synchronized(lock) {
                    remoteDescriptionReady = true
                    pendingCandidates.toList().also { pendingCandidates.clear() }
                }
                Log.i(TAG, "Remote ICE queue drained; queued=${queuedCandidates.size}")
                queuedCandidates.forEach { candidate ->
                    Log.i(TAG, "Applied queued remote ICE candidate: ${connection.addIceCandidate(candidate)}")
                }
                if (peer !== connection) {
                    Log.w(TAG, "Skipping answer creation because the peer connection was replaced")
                    return
                }
                Log.i(TAG, "Requesting WebRTC answer; signaling=${connection.signalingState()}, thread=${Thread.currentThread().name}")
                try {
                    connection.createAnswer(object : SdpObserver {
                        override fun onCreateSuccess(answer: SessionDescription) {
                            Log.i(TAG, "Created answer (${answer.description.length} chars)")
                            connection.setLocalDescription(object : SdpObserver {
                                override fun onSetSuccess() {
                                    val sent = send(JSONObject().put("type", "answer").put("sdp", answer.description))
                                    Log.i(TAG, "Local answer applied; signalingSend=$sent")
                                }
                                override fun onCreateSuccess(description: SessionDescription) = Unit
                                override fun onCreateFailure(error: String) { Log.e(TAG, "Setting local answer failed: $error"); postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed)) }
                                override fun onSetFailure(error: String) { Log.e(TAG, "Setting local answer failed: $error"); postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed)) }
                            }, answer)
                        }
                        override fun onCreateFailure(error: String) { Log.e(TAG, "Creating answer failed: $error"); postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed)) }
                        override fun onSetSuccess() = Unit
                        override fun onSetFailure(error: String) { Log.e(TAG, "Creating answer failed: $error"); postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed)) }
                    }, MediaConstraints())
                    Log.i(TAG, "WebRTC answer request returned; signaling=${connection.signalingState()}")
                } catch (error: Exception) {
                    Log.e(TAG, "Requesting WebRTC answer threw ${error.javaClass.simpleName}: ${error.message}", error)
                    postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed))
                }
            }
            override fun onCreateSuccess(description: SessionDescription) = Unit
            override fun onCreateFailure(error: String) { Log.e(TAG, "Applying remote offer failed: $error"); postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed)) }
            override fun onSetFailure(error: String) { Log.e(TAG, "Applying remote offer failed: $error"); postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed)) }
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    private fun createPeerLocked(): PeerConnection? {
        val peerFactory = factory ?: runCatching {
            if (!factoryInitialized) synchronized(FACTORY_LOCK) {
                if (!factoryInitialized) {
                    PeerConnectionFactory.initialize(
                        PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions()
                    )
                    factoryInitialized = true
                }
            }
            eglBase = EglBase.create()
            val module = JavaAudioDeviceModule.builder(appContext).createAudioDeviceModule()
            audioDeviceModule = module
            PeerConnectionFactory.builder()
                .setAudioDeviceModule(module)
                .setVideoDecoderFactory(org.webrtc.DefaultVideoDecoderFactory(eglBase!!.eglBaseContext))
                .createPeerConnectionFactory()
        }.onFailure { error ->
            Log.e(TAG, "Could not initialize WebRTC", error)
            postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed))
        }.getOrNull()?.also { factory = it } ?: return null

        // STUN provides server-reflexive candidates so a browser outside the TV's LAN can try
        // a direct WebRTC path. Signaling is relayed by cast.weenas.com; media is not.
        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer()
        )
        val config = PeerConnection.RTCConfiguration(iceServers)
            .apply { sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN }
        return peerFactory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) {
                Log.i(TAG, "Signaling state: $state")
            }
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                Log.i(TAG, "ICE connection state: $state")
                if (state == PeerConnection.IceConnectionState.FAILED) {
                    postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_direct_failed))
                    endSession()
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                Log.i(TAG, "ICE gathering state: $state")
            }
            override fun onIceCandidate(candidate: IceCandidate) {
                val sent = send(JSONObject().put("type", "candidate").put("candidate", candidate.sdp)
                    .put("sdpMid", candidate.sdpMid).put("sdpMLineIndex", candidate.sdpMLineIndex))
                Log.d(TAG, "Sent local ICE candidate; signalingSend=$sent")
            }
            override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) = Unit
            override fun onAddStream(stream: MediaStream) = Unit
            override fun onRemoveStream(stream: MediaStream) = Unit
            override fun onDataChannel(channel: DataChannel) {
                when (channel.label()) {
                    SCREEN_METADATA_CHANNEL -> {
                        Log.i(TAG, "Screen orientation data channel opened")
                        channel.registerObserver(object : DataChannel.Observer {
                            override fun onBufferedAmountChange(previousAmount: Long) = Unit
                            override fun onStateChange() = Unit
                            override fun onMessage(buffer: DataChannel.Buffer) {
                                if (buffer.binary || buffer.data.remaining() > 256) return
                                val text = Charsets.UTF_8.decode(buffer.data.duplicate()).toString()
                                val angle = runCatching { JSONObject(text).optInt("angle", -1) }.getOrDefault(-1)
                                if (angle !in listOf(0, 90, 180, 270)) return
                                if (remoteScreenRotation != angle) {
                                    remoteScreenRotation = angle
                                    lastVideoSize = 0 to 0
                                    Log.i(TAG, "Browser reported screen orientation: ${angle}deg")
                                }
                            }
                        })
                    }
                    SPACE_CHANNEL -> {
                        spaceChannel = channel
                        channel.registerObserver(object : DataChannel.Observer {
                            override fun onBufferedAmountChange(previousAmount: Long) = Unit
                            override fun onStateChange() {
                                if (channel.state() == DataChannel.State.CLOSED && spaceChannel === channel) {
                                    spaceChannel = null
                                    photoExecutor.execute { spaceProtocol.close() }
                                }
                            }
                            override fun onMessage(buffer: DataChannel.Buffer) {
                                if (closed || buffer.data.remaining() > 16 * 1024 + 4) return
                                val bytes = ByteArray(buffer.data.remaining())
                                buffer.data.duplicate().get(bytes)
                                val binary = buffer.binary
                                photoExecutor.execute {
                                    if (closed) return@execute
                                    if (binary) spaceProtocol.binary(bytes)
                                    else runCatching { Charsets.UTF_8.newDecoder()
                                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                                        .decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull()?.let(spaceProtocol::text)
                                }
                            }
                        })
                    }
                    PHOTO_CHANNEL -> {
                        photoDataChannel = channel
                        Log.i(TAG, "Browser photo DataChannel opened")
                        channel.registerObserver(object : DataChannel.Observer {
                            override fun onBufferedAmountChange(previousAmount: Long) = Unit
                            override fun onStateChange() {
                                Log.i(TAG, "Browser photo DataChannel state=${channel.state()}")
                            }
                            override fun onMessage(buffer: DataChannel.Buffer) {
                                if (closed) return
                                val frameBytes = buffer.data.remaining()
                                if (frameBytes > MAX_PHOTO_FRAME_BYTES) {
                                    Log.w(TAG, "Browser photo DataChannel frame dropped: bytes=$frameBytes, max=$MAX_PHOTO_FRAME_BYTES")
                                    return
                                }
                                val bytes = ByteArray(frameBytes)
                                buffer.data.duplicate().get(bytes)
                                photoExecutor.execute {
                                    if (closed) return@execute
                                    val reply = if (buffer.binary) photoTransfer.handleBinary(bytes)
                                    else photoTransfer.handleText(runCatching { Charsets.UTF_8.newDecoder()
                                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                                        .decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull().orEmpty())
                                    if (reply != null) {
                                        val response = runCatching { JSONObject(reply) }.getOrNull()
                                        val responseType = response?.optString("type").orEmpty()
                                        if (responseType == "file-error") {
                                            Log.w(TAG, "Browser photo transfer error: reason=${response?.optString("reason")}")
                                        }
                                        if (channel.state() == DataChannel.State.OPEN) {
                                            val sent = channel.send(DataChannel.Buffer(java.nio.ByteBuffer.wrap(reply.toByteArray(Charsets.UTF_8)), false))
                                            if (!sent) Log.w(TAG, "Browser photo response send failed: type=$responseType")
                                        } else {
                                            Log.w(TAG, "Browser photo response dropped: type=$responseType, channel=${channel.state()}")
                                        }
                                    }
                                }
                            }
                        })
                    }
                    else -> Log.w(TAG, "Ignoring unknown browser DataChannel label")
                }
            }
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<MediaStream>) {
                (receiver.track() as? AudioTrack)?.setEnabled(true)
            }
            override fun onTrack(transceiver: org.webrtc.RtpTransceiver) {
                when (val track = transceiver.receiver.track()) {
                    is VideoTrack -> {
                        Log.i(TAG, "Received video track: id=${track.id()}, enabled=${track.enabled()}")
                        val previous = receiverVideoTrack
                        if (previous !== track) {
                            previous?.let { old ->
                                old.removeSink(trackSink)
                                old.setEnabled(false)
                            }
                            receiverVideoTrack = track
                            // Keep a lightweight probe attached independently
                            // of the renderer so first-frame detection can
                            // start the playback UI.
                            track.addSink(trackSink)
                        }
                        videoTrack = track.apply { setEnabled(true) }
                    }
                    is AudioTrack -> { Log.i(TAG, "Received audio track: id=${track.id()}"); track.setEnabled(true) }
                }
            }
            override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
                Log.i(TAG, "Peer connection state: $state")
                if (state == PeerConnection.PeerConnectionState.CONNECTED) {
                    peer?.setAudioPlayout(true)
                    peer?.setAudioRecording(false)
                    send(JSONObject().put("type", "connected"))
                }
                if (state == PeerConnection.PeerConnectionState.FAILED) {
                    postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_direct_failed))
                    endSession()
                } else if (state == PeerConnection.PeerConnectionState.CLOSED) {
                    postStopped()
                }
            }
        })?.also {
            peer = it
            remoteDescriptionReady = false
        } ?: run {
            postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_init_failed))
            null
        }
    }

    private fun send(message: JSONObject): Boolean {
        return (directSocket ?: socket)?.send(message.toString()) == true
    }

    private fun sendTerminalPresence(target: WebSocket) {
        target.send(JSONObject().put("type", "keepalive").toString())
        target.send(JSONObject().put("type", "presence")
            .put("busy", isBusy())
            .put("webCastEnabled", true)
            .put("allowTakeover", allowTakeover()).toString())
    }

    private fun decodePhoto(file: java.io.File): android.graphics.Bitmap? {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > MAX_PHOTO_PIXELS * 10) return null
        val maxDimension = appContext.resources.displayMetrics.run { maxOf(widthPixels, heightPixels).coerceAtLeast(1280) }
        var sample = 1
        while (bounds.outWidth / sample > maxDimension || bounds.outHeight / sample > maxDimension ||
            (bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > MAX_PHOTO_PIXELS) sample *= 2
        return android.graphics.BitmapFactory.decodeFile(file.absolutePath, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun isDecodablePhoto(file: java.io.File, mime: String): Boolean {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
        return bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outMimeType == mime &&
            bounds.outWidth.toLong() * bounds.outHeight <= MAX_PHOTO_PIXELS * 10
    }

    private fun hasPdfDocument(file: java.io.File): Boolean = runCatching {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { it.pageCount > 0 }
        }
    }.getOrDefault(false)

    private data class PdfPage(val bitmap: Bitmap, val pageCount: Int)

    @Synchronized
    private fun openPdfAndRenderFirstPage(file: java.io.File): PdfPage? {
        closePdfDisplay()
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = runCatching { PdfRenderer(descriptor) }.getOrElse {
            descriptor.close()
            throw it
        }
        if (renderer.pageCount <= 0) {
            renderer.close()
            descriptor.close()
            return null
        }
        pdfDescriptor = descriptor
        pdfRenderer = renderer
        pdfFile = file
        val bitmap = renderPdfPageBitmap(0) ?: run {
            closePdfDisplay()
            return null
        }
        return PdfPage(bitmap, renderer.pageCount)
    }

    @Synchronized
    private fun renderPdfPage(index: Int): BrowserPhotoTransferState? {
        val renderer = pdfRenderer ?: return null
        if (renderer.pageCount <= 0) return null
        val pageIndex = index.coerceIn(0, renderer.pageCount - 1)
        val bitmap = runCatching { renderPdfPageBitmap(pageIndex) }.getOrNull() ?: return null
        val current = pdfDisplayState ?: return null
        return current.copy(bitmap = bitmap, pdfPageIndex = pageIndex).also { pdfDisplayState = it }
    }

    @Synchronized
    private fun renderPdfPageBitmap(index: Int): Bitmap? {
        val renderer = pdfRenderer ?: return null
        if (index !in 0 until renderer.pageCount) return null
        val page = renderer.openPage(index)
        try {
            val maxDimension = appContext.resources.displayMetrics.run { maxOf(widthPixels, heightPixels).coerceAtLeast(1280) }
            val scale = minOf(maxDimension.toFloat() / page.width, maxDimension.toFloat() / page.height)
            val width = (page.width * scale).toInt().coerceAtLeast(1)
            val height = (page.height * scale).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bitmap
        } finally {
            page.close()
        }
    }

    @Synchronized
    private fun closePdfDisplay() {
        runCatching { pdfRenderer?.close() }
        pdfRenderer = null
        pdfDisplayState = null
        runCatching { pdfDescriptor?.close() }
        pdfDescriptor = null
        runCatching { pdfFile?.takeUnless { it.absolutePath.startsWith(java.io.File(appContext.filesDir, "browser-file-space").absolutePath + java.io.File.separator) }?.delete() }
        pdfFile = null
    }

    private fun org.webrtc.RTCStats.getString(key: String): String? = getMembers()[key] as? String
    private fun org.webrtc.RTCStats.getLong(key: String): Long? = (getMembers()[key] as? Number)?.toLong()
    private fun org.webrtc.RTCStats.getDouble(key: String): Double? = (getMembers()[key] as? Number)?.toDouble()
    private fun org.webrtc.RTCStats.getBoolean(key: String): Boolean? = getMembers()[key] as? Boolean

    private fun scheduleSignalingReconnect() {
        val delayMs = (1_000L shl reconnectAttempt.coerceAtMost(5)).coerceAtMost(30_000L)
        reconnectAttempt++
        mainHandler.removeCallbacks(reconnectSignaling)
        mainHandler.postDelayed(reconnectSignaling, delayMs)
    }

    private fun reportPairingFailureUnlessMediaIsActive() {
        val peerState = synchronized(lock) { peer?.connectionState() }
        if (BrowserCastSignalingRecovery.preservePeerDuringPairingReconnect(peerState)) {
            Log.w(TAG, "Pairing signaling was lost; retaining connected WebRTC media peer")
        } else {
            postFailure(appContext.getString(com.weenas.castbay.R.string.web_cast_signal_failed))
        }
    }

    private fun stopPairingKeepaliveIfNoDirectSession() {
        if (directSocket == null) mainHandler.removeCallbacks(keepalive)
    }

    private fun postStarted(track: VideoTrack, generation: Long) = mainHandler.post {
        if (!closed && receiverVideoTrack === track && playbackGate.isCurrent(generation)) onStarted(track)
    }
    private fun postStopped() = mainHandler.post { if (!closed) onStopped() }
    private fun postFailure(message: String) = mainHandler.post { if (!closed) onFailure(message) }
    private fun postSignalingReady() = mainHandler.post { if (!closed) onSignalingReady() }

    companion object {
        private const val TAG = "BrowserCast"
        const val SCREEN_METADATA_CHANNEL = "castbay-screen-metadata"
        const val PHOTO_CHANNEL = "castbay-photo-v1"
        const val SPACE_CHANNEL = "castbay-file-space-v1"
        private const val MAX_PHOTO_FRAME_BYTES = 16 * 1024 + 4
        private const val MAX_PHOTO_PIXELS = 10_000_000L
        private const val KEEPALIVE_INTERVAL_MS = 25_000L
        private const val TERMINAL_KEEPALIVE_INTERVAL_MS = 10_000L
        private const val TERMINAL_RECONNECT_DELAY_MS = 5_000L
        private const val REJECT_RESTART_DELAY_MS = 250L
        private const val MAX_SIGNALING_MESSAGE_CHARS = 65_536
        private const val MAX_PENDING_CANDIDATES = 64
        private val KEEPALIVE_MESSAGE = JSONObject().put("type", "keepalive").toString()
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val FACTORY_LOCK = Any()
        @Volatile private var factoryInitialized = false

        private const val DEFAULT_AVATAR_ORIGIN = "https://id.weenas.com"
        private val PAIRWISE_ID = Regex("[A-Za-z0-9_-]{40,64}")
        private val ROOM_ID = Regex("[A-Za-z0-9_-]{40,64}")
        private val INVITE_ID = Regex("[A-Za-z0-9_-]{16,64}")

        internal fun isValidAvatarUrl(rawUrl: String, allowedOrigin: String = DEFAULT_AVATAR_ORIGIN): Boolean {
            val uri = runCatching { java.net.URI(rawUrl) }.getOrNull() ?: return false
            val expected = runCatching { java.net.URI(allowedOrigin) }.getOrNull() ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            if (!expected.scheme.equals("https", ignoreCase = true)) return false
            if (uri.userInfo != null || uri.rawUserInfo != null) return false
            val host = uri.host ?: return false
            val expectedHost = expected.host ?: return false
            if (!host.equals(expectedHost, ignoreCase = true)) return false
            if (uri.port != expected.port) return false
            val path = uri.rawPath ?: return false
            return path.startsWith("/avatars/") && path.length > "/avatars/".length
        }

        internal fun parseRequester(
            message: JSONObject,
            allowedOrigin: String = DEFAULT_AVATAR_ORIGIN
        ): BrowserCastRequester {
            val requester = message.optJSONObject("requester") ?: JSONObject()
            val displayName = (requester.opt("displayName") as? String)
                ?.trim()
                ?.takeIf(String::isNotEmpty)
            val avatarUrl = (requester.opt("avatarUrl") as? String)
                ?.trim()
                ?.takeIf { isValidAvatarUrl(it, allowedOrigin) }
            val trust = message.optJSONObject("trust")
            val pairwiseId = trust?.optString("pairwiseId")?.takeIf { it.matches(PAIRWISE_ID) }
            val grantVersion = trust?.optInt("grantVersion", 0)?.takeIf { it > 0 }
            return BrowserCastRequester(displayName = displayName, avatarUrl = avatarUrl, pairwiseId = pairwiseId, grantVersion = grantVersion)
        }
    }
}
