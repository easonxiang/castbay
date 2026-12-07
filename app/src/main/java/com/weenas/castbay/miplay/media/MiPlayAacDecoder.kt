package com.weenas.castbay.miplay.media

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import com.weenas.castbay.util.Log
import java.nio.ByteBuffer
import java.util.ArrayDeque

/** AAC-LC decoder. Input is raw AAC with AudioSpecificConfig; output uses CastBay's shared path. */
internal class MiPlayAacDecoder(private val onPcm: (ByteArray, Int) -> Unit) {
    private val thread = HandlerThread("CastBay-MiPlay-AAC").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = Any()
    private val pending = ArrayDeque<ByteArray>()
    private val freeInputs = ArrayDeque<Int>()
    private var codec: MediaCodec? = null
    private var released = false

    fun queue(adts: ByteArray) {
        synchronized(lock) {
            if (released) return
            if (codec == null && !startLocked()) return
            if (pending.size >= MAX_PENDING) pending.removeFirst()
            pending.addLast(adts)
            feedLocked()
        }
    }

    fun close() {
        synchronized(lock) {
            if (released) return
            released = true
            pending.clear()
            freeInputs.clear()
            codec?.let { decoder ->
                codec = null
                runCatching { decoder.stop() }
                runCatching { decoder.release() }
            }
        }
        thread.quitSafely()
    }

    private fun startLocked(): Boolean {
        val decoder = try { MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC) }
        catch (error: Exception) {
            Log.e(TAG, "MiPlay AAC decoder unavailable", error)
            return false
        }
        return try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_IS_ADTS, 0)
                setByteBuffer("csd-0", ByteBuffer.wrap(AAC_LC_48K_STEREO_CONFIG))
            }
            decoder.setCallback(Callback(decoder), handler)
            decoder.configure(format, null, null, 0)
            decoder.start()
            codec = decoder
            Log.i(TAG, "MiPlay AAC-LC decoder started: ${decoder.name}")
            true
        } catch (error: Exception) {
            Log.e(TAG, "Could not start MiPlay AAC decoder", error)
            runCatching { decoder.release() }
            false
        }
    }

    private fun feedLocked() {
        val decoder = codec ?: return
        while (freeInputs.isNotEmpty() && pending.isNotEmpty()) {
            val index = freeInputs.removeFirst()
            val frame = pending.removeFirst()
            try {
                val buffer = decoder.getInputBuffer(index) ?: continue
                if (frame.size > buffer.capacity()) {
                    decoder.queueInputBuffer(index, 0, 0, 0, 0)
                    Log.w(TAG, "MiPlay AAC frame exceeds decoder input buffer")
                    continue
                }
                buffer.clear()
                buffer.put(frame)
                decoder.queueInputBuffer(index, 0, frame.size, 0, 0)
            } catch (error: Exception) {
                Log.e(TAG, "MiPlay AAC input failed", error)
                releaseCodecLocked()
                return
            }
        }
    }

    private fun releaseCodecLocked() {
        codec?.let {
            codec = null
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        freeInputs.clear()
        pending.clear()
    }

    private inner class Callback(private val owner: MediaCodec) : MediaCodec.Callback() {
        override fun onInputBufferAvailable(mc: MediaCodec, index: Int) {
            synchronized(lock) {
                if (codec !== owner) return
                freeInputs.addLast(index)
                feedLocked()
            }
        }

        override fun onOutputBufferAvailable(mc: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            val pcm: ByteArray
            val format: MediaFormat
            synchronized(lock) {
                if (codec !== owner) return
                try {
                    val output = mc.getOutputBuffer(index)
                    pcm = if (output != null && info.size > 0) {
                        output.position(info.offset)
                        output.limit(info.offset + info.size)
                        ByteArray(info.size).also(output::get)
                    } else ByteArray(0)
                    format = mc.outputFormat
                    mc.releaseOutputBuffer(index, false)
                } catch (error: Exception) {
                    Log.e(TAG, "Could not read MiPlay AAC output", error)
                    return
                }
            }
            if (pcm.isNotEmpty()) {
                val rate = runCatching { format.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(SAMPLE_RATE)
                val channels = runCatching { format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(CHANNELS)
                val stereo = when (channels) {
                    1 -> duplicateMono(pcm)
                    2 -> pcm
                    else -> {
                        Log.w(TAG, "MiPlay decoder returned $channels channels; dropping output")
                        return
                    }
                }
                onPcm(stereo, rate)
            }
        }

        override fun onOutputFormatChanged(mc: MediaCodec, format: MediaFormat) {
            Log.i(TAG, "MiPlay AAC output format: $format")
        }

        override fun onError(mc: MediaCodec, error: MediaCodec.CodecException) {
            synchronized(lock) {
                if (codec !== owner) return
                Log.e(TAG, "MiPlay AAC decoder error (transient=${error.isTransient})", error)
                if (!error.isTransient) releaseCodecLocked()
            }
        }
    }

    /** Converts interleaved mono S16 PCM to interleaved stereo S16 without changing gain. */
    private fun duplicateMono(pcm: ByteArray): ByteArray = ByteArray(pcm.size * 2).also { stereo ->
        var source = 0
        var target = 0
        while (source + 1 < pcm.size) {
            stereo[target++] = pcm[source]
            stereo[target++] = pcm[source + 1]
            stereo[target++] = pcm[source]
            stereo[target++] = pcm[source + 1]
            source += 2
        }
    }

    private companion object {
        const val TAG = "CastBayMiPlay"
        const val SAMPLE_RATE = 48000
        const val CHANNELS = 2
        const val MAX_PENDING = 128
        // AAC-LC, 48 kHz (sampling_frequency_index=3), stereo (channel_config=2).
        val AAC_LC_48K_STEREO_CONFIG = byteArrayOf(0x11, 0x90.toByte())
    }
}
