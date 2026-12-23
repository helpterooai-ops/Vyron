package com.vyron.vyron.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.util.Base64
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class EncodedAudioClip(
    val bytes: ByteArray,
    val base64: String,
    val mimeType: String,
    val fileExtension: String
)

object OpusAudioEncoder {

    private const val SAMPLE_RATE = 16_000
    private const val CHANNELS = 1
    private const val OPUS_BITRATE = 24_000

    fun encode(context: Context, pcmSamples: ShortArray): EncodedAudioClip {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val opusBytes = encodeOpusOgg(context, pcmSamples)
            if (opusBytes != null && opusBytes.size > 64) {
                return EncodedAudioClip(
                    bytes = opusBytes,
                    base64 = Base64.encodeToString(opusBytes, Base64.NO_WRAP),
                    mimeType = "audio/ogg",
                    fileExtension = "ogg"
                )
            }
        }

        val wavBytes = encodeWav(pcmSamples)
        return EncodedAudioClip(
            bytes = wavBytes,
            base64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP),
            mimeType = "audio/wav",
            fileExtension = "wav"
        )
    }

    private fun encodeOpusOgg(context: Context, pcmSamples: ShortArray): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || pcmSamples.isEmpty()) return null

        val pcmBytes = shortsToLittleEndianBytes(pcmSamples)
        val tempFile = File.createTempFile("vyron_cmd_", ".ogg", context.cacheDir)
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        return try {
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_OPUS,
                SAMPLE_RATE,
                CHANNELS
            ).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, OPUS_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }

            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
            var trackIndex = -1
            val bufferInfo = MediaCodec.BufferInfo()

            var inputOffset = 0
            var inputDone = false
            var outputDone = false
            var totalSamplesFed = 0L

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val remaining = pcmBytes.size - inputOffset
                            if (remaining <= 0) {
                                val ptsUs = (totalSamplesFed * 1_000_000L) / SAMPLE_RATE
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    ptsUs,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                val chunk = remaining.coerceAtMost(inBuf.capacity())
                                inBuf.put(pcmBytes, inputOffset, chunk)
                                val ptsUs = (totalSamplesFed * 1_000_000L) / SAMPLE_RATE
                                inputOffset += chunk
                                totalSamplesFed += (chunk / 2)
                                val flags = if (inputOffset >= pcmBytes.size) {
                                    inputDone = true
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                } else {
                                    0
                                }
                                codec.queueInputBuffer(inIdx, 0, chunk, ptsUs, flags)
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(codec.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (outBuf != null && bufferInfo.size > 0 && !isConfig && muxerStarted && trackIndex >= 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(trackIndex, outBuf, bufferInfo)
                        }
                        val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(outIdx, false)
                        if (isEos) outputDone = true
                    }
                }
            }

            if (muxerStarted) {
                muxer.stop()
                muxerStarted = false
            }
            tempFile.readBytes()
        } catch (_: Exception) {
            null
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                if (muxerStarted) muxer?.stop()
            } catch (_: Exception) {
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
            try {
                tempFile.delete()
            } catch (_: Exception) {
            }
        }
    }

    private fun shortsToLittleEndianBytes(samples: ShortArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val s = samples[i].toInt()
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun encodeWav(samples: ShortArray): ByteArray {
        val pcmData = shortsToLittleEndianBytes(samples)
        val totalDataLen = pcmData.size + 36
        val byteRate = SAMPLE_RATE * CHANNELS * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(CHANNELS.toShort())
            putInt(SAMPLE_RATE)
            putInt(byteRate)
            putShort((CHANNELS * 2).toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmData.size)
        }.array()

        val result = ByteArray(44 + pcmData.size)
        System.arraycopy(header, 0, result, 0, 44)
        System.arraycopy(pcmData, 0, result, 44, pcmData.size)
        return result
    }
}
