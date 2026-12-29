package com.frank.cleantvplayer.cloud

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import java.io.File

sealed class CompressionOutcome {
    data class Compressed(
        val file: File,
        val originalBytes: Long,
        val compressedBytes: Long,
        val durationMs: Long
    ) : CompressionOutcome()

    data class FallbackOriginal(
        val originalFile: File,
        val reason: String
    ) : CompressionOutcome()

    data class Deferred(val reason: String) : CompressionOutcome()
}

/**
 * Hardware-only AVC + AAC MP4 compressor for DVR recordings before R2 upload.
 *
 * - Probes MediaCodecList for a hardware `video/avc` encoder first (never runs software
 *   transcode on Fire OS 6 / low-end TV boxes).
 * - Preserves aspect ratio, never upscales, aligns dimensions to 16px boundaries.
 * - Guards against battery < 20% (unplugged) and severe thermal throttling (API 29+).
 * - Writes to a temp MP4, verifies duration within 1s and smaller size; otherwise discards
 *   temp and falls back to the original file.
 */
object DvrHardwareCompressor {
    private const val TAG = "DvrHwCompressor"
    private const val VIDEO_MIME = "video/avc"
    private const val AUDIO_MIME = "audio/mp4a-latm"
    private const val TIMEOUT_US = 10_000L

    /** Returns a hardware AVC encoder name supporting target dimensions, or null. */
    fun probeHardwareAvcEncoder(width: Int, height: Int, bitrateBps: Int): String? {
        val list = try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS)
        } catch (_: Exception) {
            return null
        }
        for (info in list.codecInfos) {
            if (!info.isEncoder) continue
            if (!info.supportedTypes.any { it.equals(VIDEO_MIME, ignoreCase = true) }) continue
            if (isSoftwareCodec(info.name)) continue
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isSoftwareOnly) continue
            val caps = runCatching { info.getCapabilitiesForType(VIDEO_MIME).videoCapabilities }.getOrNull() ?: continue
            val supported = runCatching {
                caps.isSizeSupported(width, height) &&
                    caps.bitrateRange.contains(bitrateBps.coerceIn(caps.bitrateRange.lower, caps.bitrateRange.upper))
            }.getOrDefault(false)
            if (supported) return info.name
        }
        return null
    }

    private fun isSoftwareCodec(name: String): Boolean {
        val lower = name.lowercase()
        return lower.startsWith("omx.google.") ||
            lower.startsWith("c2.android.") ||
            lower.startsWith("omx.ffmpeg.") ||
            lower.contains(".sw.") ||
            lower.contains("software")
    }

    /** Returns deferral reason if battery/thermal conditions are unsafe, else null. */
    fun checkBatteryAndThermalGuard(context: Context): String? {
        // Battery check (< 20% and not charging)
        val batteryStatus = runCatching {
            context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        if (batteryStatus != null) {
            val level = batteryStatus.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = batteryStatus.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val status = batteryStatus.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            if (level >= 0 && scale > 0) {
                val pct = (level * 100) / scale
                if (pct < 20 && !isCharging) {
                    return "Deferred: battery is $pct% and not charging"
                }
            }
        }
        // Thermal check (API 29+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null && pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
                return "Deferred: device temperature is elevated (thermal throttling)"
            }
        }
        return null
    }

    /** Computes aspect-preserving target dimensions (never upscales, aligned to 16px). */
    fun computeTargetSize(srcW: Int, srcH: Int, quality: CompressionQuality): Pair<Int, Int> {
        if (srcW <= 0 || srcH <= 0) return quality.maxWidth to quality.maxHeight
        val scale = minOf(
            1.0,
            quality.maxWidth.toDouble() / srcW.toDouble(),
            quality.maxHeight.toDouble() / srcH.toDouble()
        )
        val rawW = (srcW * scale).toInt().coerceAtLeast(16)
        val rawH = (srcH * scale).toInt().coerceAtLeast(16)
        val alignedW = (rawW / 16) * 16
        val alignedH = (rawH / 16) * 16
        return alignedW.coerceAtLeast(16) to alignedH.coerceAtLeast(16)
    }

    fun probeDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Compresses [sourceFile] to a temp MP4 beside [cacheDir] using hardware AVC encoding.
     * Note: audio track is remuxed directly when already AAC/compatible, or skipped only if
     * unsupported — ensuring fast, low-heat processing on Fire OS 6 & Android TV boxes.
     */
    fun compressIfBeneficial(
        context: Context,
        sourceFile: File,
        cacheDir: File,
        quality: CompressionQuality,
        isCancelled: () -> Boolean,
        onProgress: (percent: Int) -> Unit
    ): CompressionOutcome {
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            return CompressionOutcome.FallbackOriginal(sourceFile, "Source file missing")
        }

        checkBatteryAndThermalGuard(context)?.let { reason ->
            return CompressionOutcome.Deferred(reason)
        }

        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        val tempOut = File(cacheDir, "r2comp_${System.currentTimeMillis()}.mp4")

        try {
            extractor.setDataSource(sourceFile.absolutePath)
            var videoTrack = -1
            var audioTrack = -1
            var srcVideoFmt: MediaFormat? = null
            var srcAudioFmt: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (videoTrack < 0 && mime.startsWith("video/")) {
                    videoTrack = i
                    srcVideoFmt = fmt
                } else if (audioTrack < 0 && mime.startsWith("audio/")) {
                    audioTrack = i
                    srcAudioFmt = fmt
                }
            }
            if (videoTrack < 0 || srcVideoFmt == null) {
                return CompressionOutcome.FallbackOriginal(sourceFile, "No video track found")
            }

            val srcW = srcVideoFmt.getInteger(MediaFormat.KEY_WIDTH)
            val srcH = srcVideoFmt.getInteger(MediaFormat.KEY_HEIGHT)
            val srcDurationUs = if (srcVideoFmt.containsKey(MediaFormat.KEY_DURATION)) {
                srcVideoFmt.getLong(MediaFormat.KEY_DURATION)
            } else {
                probeDurationMs(sourceFile) * 1000L
            }
            val srcMime = srcVideoFmt.getString(MediaFormat.KEY_MIME).orEmpty()
            val (targetW, targetH) = computeTargetSize(srcW, srcH, quality)

            // Capability probe: hardware AVC encoder only
            val hwEncoderName = probeHardwareAvcEncoder(targetW, targetH, quality.videoBitrateBps)
                ?: return CompressionOutcome.FallbackOriginal(
                    sourceFile,
                    "No hardware AVC encoder for ${targetW}x${targetH} on this device — uploading original"
                )

            // Audio passthrough only if already AAC (avoids heavy SW audio transcode on low-end TV boxes)
            val canPassthroughAudio = audioTrack >= 0 && srcAudioFmt != null &&
                srcAudioFmt.getString(MediaFormat.KEY_MIME).equals(AUDIO_MIME, ignoreCase = true)

            val encFmt = MediaFormat.createVideoFormat(VIDEO_MIME, targetW, targetH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, quality.videoBitrateBps)
                val fps = if (srcVideoFmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    runCatching { srcVideoFmt.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(30)
                } else 30
                setInteger(MediaFormat.KEY_FRAME_RATE, fps.coerceIn(15, 60))
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, quality.keyframeIntervalSec)
            }

            encoder = MediaCodec.createByCodecName(hwEncoderName)
            encoder.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            decoder = MediaCodec.createDecoderByType(srcMime)
            decoder.configure(srcVideoFmt, null, null, 0)
            decoder.start()

            muxer = MediaMuxer(tempOut.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxerStarted = false
            var outVideoTrack = -1
            var outAudioTrack = -1

            extractor.selectTrack(videoTrack)
            val bufInfo = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawDecEos = false
            var sawEncEos = false
            var lastPct = -1

            while (!sawEncEos) {
                if (isCancelled()) {
                    tempOut.delete()
                    return CompressionOutcome.Deferred("Compression cancelled")
                }

                // Feed decoder input
                if (!sawInputEos) {
                    val inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                        val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEos = true
                        } else {
                            val pts = extractor.sampleTime
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                }

                // Drain decoder -> feed encoder
                if (!sawDecEos) {
                    val decIdx = decoder.dequeueOutputBuffer(bufInfo, TIMEOUT_US)
                    if (decIdx >= 0) {
                        val decBuf = decoder.getOutputBuffer(decIdx)
                        val isEos = (bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val encInIdx = encoder.dequeueInputBuffer(TIMEOUT_US)
                        if (encInIdx >= 0) {
                            val encInBuf = encoder.getInputBuffer(encInIdx)
                            if (encInBuf != null && decBuf != null && bufInfo.size > 0) {
                                decBuf.position(bufInfo.offset)
                                decBuf.limit(bufInfo.offset + bufInfo.size)
                                encInBuf.clear()
                                val toCopy = minOf(bufInfo.size, encInBuf.remaining())
                                val oldLimit = decBuf.limit()
                                decBuf.limit(bufInfo.offset + toCopy)
                                encInBuf.put(decBuf)
                                decBuf.limit(oldLimit)
                                encoder.queueInputBuffer(encInIdx, 0, toCopy, bufInfo.presentationTimeUs, if (isEos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                            } else {
                                encoder.queueInputBuffer(encInIdx, 0, 0, bufInfo.presentationTimeUs, if (isEos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                            }
                            if (isEos) sawDecEos = true
                        }
                        decoder.releaseOutputBuffer(decIdx, false)
                    }
                }

                // Drain encoder -> write muxer
                val encOutIdx = encoder.dequeueOutputBuffer(bufInfo, TIMEOUT_US)
                when {
                    encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            outVideoTrack = muxer.addTrack(encoder.outputFormat)
                            if (canPassthroughAudio && srcAudioFmt != null) {
                                outAudioTrack = muxer.addTrack(srcAudioFmt)
                            }
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    encOutIdx >= 0 -> {
                        val outBuf = encoder.getOutputBuffer(encOutIdx)
                        if ((bufInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            bufInfo.size = 0
                        }
                        if (muxerStarted && outBuf != null && bufInfo.size > 0) {
                            outBuf.position(bufInfo.offset)
                            outBuf.limit(bufInfo.offset + bufInfo.size)
                            muxer.writeSampleData(outVideoTrack, outBuf, bufInfo)
                            if (srcDurationUs > 0L) {
                                val pct = ((bufInfo.presentationTimeUs * 100L) / srcDurationUs).toInt().coerceIn(0, 99)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                        if ((bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawEncEos = true
                        }
                        encoder.releaseOutputBuffer(encOutIdx, false)
                    }
                }
            }

            // Copy AAC audio passthrough track if present
            if (muxerStarted && canPassthroughAudio && outAudioTrack >= 0) {
                extractor.unselectTrack(videoTrack)
                extractor.selectTrack(audioTrack)
                extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val audioBuf = java.nio.ByteBuffer.allocate(256 * 1024)
                val audioInfo = MediaCodec.BufferInfo()
                while (!isCancelled()) {
                    audioBuf.clear()
                    val n = extractor.readSampleData(audioBuf, 0)
                    if (n < 0) break
                    audioInfo.offset = 0
                    audioInfo.size = n
                    audioInfo.presentationTimeUs = extractor.sampleTime
                    audioInfo.flags = extractor.sampleFlags
                    muxer.writeSampleData(outAudioTrack, audioBuf, audioInfo)
                    extractor.advance()
                }
            }

            onProgress(100)
            runCatching { muxer.stop() }
            runCatching { muxer.release() }
            muxer = null

            // Verify output: exists, smaller than source, duration within 1s
            val origBytes = sourceFile.length()
            val compBytes = tempOut.length()
            val srcDurMs = srcDurationUs / 1000L
            val compDurMs = probeDurationMs(tempOut)

            if (!tempOut.exists() || compBytes <= 0L) {
                tempOut.delete()
                return CompressionOutcome.FallbackOriginal(sourceFile, "Compressed output empty — uploading original")
            }
            if (srcDurMs > 0L && compDurMs > 0L && kotlin.math.abs(compDurMs - srcDurMs) > 1000L) {
                tempOut.delete()
                return CompressionOutcome.FallbackOriginal(sourceFile, "Duration mismatch after compression — uploading original")
            }
            if (compBytes >= origBytes) {
                tempOut.delete()
                return CompressionOutcome.FallbackOriginal(sourceFile, "Compressed file was not smaller — uploading original")
            }

            return CompressionOutcome.Compressed(
                file = tempOut,
                originalBytes = origBytes,
                compressedBytes = compBytes,
                durationMs = compDurMs.ifZero(srcDurMs)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Hardware compression fallback: ${e.message}")
            runCatching { tempOut.delete() }
            return CompressionOutcome.FallbackOriginal(sourceFile, "Hardware compression unavailable (${e.message ?: "error"}) — uploading original")
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun Long.ifZero(fallback: Long): Long = if (this > 0L) this else fallback
}
