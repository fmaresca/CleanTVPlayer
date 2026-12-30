package com.frank.cleantvplayer.cloud

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.util.Log
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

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
 * Hardware-only Surface-to-Surface (EGL14 + GLES20 SurfaceTexture) AVC MP4 compressor.
 *
 * - Zero native .so libraries.
 * - Eliminates ByteBuffer stride/slice-height/color-format corruption by blitting decoded
 *   frames through an external OES texture directly into `encoder.createInputSurface()`.
 * - Refuses to silently strip non-AAC audio (falls back to uploading original if audio is
 *   AC-3 / E-AC-3 / MP2 / non-AAC).
 * - Skips double-transcoding when source is already an MP4 below target bitrate.
 * - Uses widened duration tolerance: max(2000 ms, 2% of source duration).
 */
object DvrHardwareCompressor {
    private const val TAG = "DvrHwCompressor"
    private const val VIDEO_MIME = "video/avc"
    private const val AUDIO_MIME = "audio/mp4a-latm"
    private const val TIMEOUT_US = 10_000L
    private const val EGL_RECORDABLE_ANDROID = 0x3142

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

    /** Widened duration mismatch tolerance: max(2000 ms, 2% of source duration). */
    internal fun durationToleranceMs(srcDurationMs: Long): Long =
        maxOf(2_000L, srcDurationMs / 50L)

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

        // Prevent double-transcoding already compressed MP4s
        if (sourceFile.name.startsWith("r2comp_")) {
            return CompressionOutcome.FallbackOriginal(sourceFile, "Already compressed — uploading as-is")
        }

        checkBatteryAndThermalGuard(context)?.let { reason ->
            return CompressionOutcome.Deferred(reason)
        }

        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var encoderInputSurface: Surface? = null
        var eglBlit: SurfaceToSurfaceEglBlit? = null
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

            // Mandatory non-AAC audio safety: NEVER silently drop audio tracks
            if (audioTrack >= 0 && srcAudioFmt != null) {
                val audioMime = srcAudioFmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (!audioMime.equals(AUDIO_MIME, ignoreCase = true)) {
                    return CompressionOutcome.FallbackOriginal(
                        sourceFile,
                        "Non-AAC audio ($audioMime) — uploading original to preserve audio"
                    )
                }
            }

            val srcW = srcVideoFmt.getInteger(MediaFormat.KEY_WIDTH)
            val srcH = srcVideoFmt.getInteger(MediaFormat.KEY_HEIGHT)
            val srcDurationUs = if (srcVideoFmt.containsKey(MediaFormat.KEY_DURATION)) {
                srcVideoFmt.getLong(MediaFormat.KEY_DURATION)
            } else {
                probeDurationMs(sourceFile) * 1000L
            }
            val srcDurationMs = srcDurationUs / 1000L

            // Prevent double-transcoding MP4s already below target bitrate
            if (sourceFile.extension.equals("mp4", ignoreCase = true) && srcDurationMs > 0L) {
                val srcBitrateBps = (sourceFile.length() * 8L * 1000L) / srcDurationMs
                if (srcBitrateBps <= (quality.videoBitrateBps + quality.audioBitrateBps) * 115L / 100L) {
                    return CompressionOutcome.FallbackOriginal(
                        sourceFile,
                        "MP4 already at or below target bitrate — uploading original"
                    )
                }
            }

            val srcMime = srcVideoFmt.getString(MediaFormat.KEY_MIME).orEmpty()
            val (targetW, targetH) = computeTargetSize(srcW, srcH, quality)

            // Capability probe: hardware AVC encoder only
            val hwEncoderName = probeHardwareAvcEncoder(targetW, targetH, quality.videoBitrateBps)
                ?: return CompressionOutcome.FallbackOriginal(
                    sourceFile,
                    "No hardware AVC encoder for ${targetW}x${targetH} on this device — uploading original"
                )

            val encFmt = MediaFormat.createVideoFormat(VIDEO_MIME, targetW, targetH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, quality.videoBitrateBps)
                val fps = if (srcVideoFmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    runCatching { srcVideoFmt.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(30)
                } else 30
                setInteger(MediaFormat.KEY_FRAME_RATE, fps.coerceIn(15, 60))
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, quality.keyframeIntervalSec)
            }

            encoder = MediaCodec.createByCodecName(hwEncoderName)
            encoder.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoderInputSurface = encoder.createInputSurface()
            encoder.start()

            eglBlit = SurfaceToSurfaceEglBlit(encoderInputSurface, targetW, targetH)

            decoder = MediaCodec.createDecoderByType(srcMime)
            decoder.configure(srcVideoFmt, eglBlit.decoderSurface, null, 0)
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

                // 1. Feed decoder input
                if (!sawInputEos) {
                    val inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                        val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEos = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                // 2. Drain decoder -> SurfaceTexture -> GLSL blit -> encoder input Surface
                if (!sawDecEos) {
                    val decIdx = decoder.dequeueOutputBuffer(bufInfo, TIMEOUT_US)
                    if (decIdx >= 0) {
                        val isEos = (bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val doRender = bufInfo.size > 0
                        decoder.releaseOutputBuffer(decIdx, doRender)
                        if (doRender) {
                            eglBlit.awaitNewImageAndDraw(bufInfo.presentationTimeUs * 1000L)
                        }
                        if (isEos) {
                            sawDecEos = true
                            encoder.signalEndOfInputStream()
                        }
                    }
                }

                // 3. Drain encoder -> MediaMuxer
                val encOutIdx = encoder.dequeueOutputBuffer(bufInfo, TIMEOUT_US)
                when {
                    encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            outVideoTrack = muxer.addTrack(encoder.outputFormat)
                            if (audioTrack >= 0 && srcAudioFmt != null) {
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

            // Copy AAC audio passthrough track (already verified AAC above)
            if (muxerStarted && audioTrack >= 0 && outAudioTrack >= 0) {
                extractor.unselectTrack(videoTrack)
                extractor.selectTrack(audioTrack)
                extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val audioBuf = ByteBuffer.allocate(256 * 1024)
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

            val origBytes = sourceFile.length()
            val compBytes = tempOut.length()
            val compDurMs = probeDurationMs(tempOut)
            val tolerance = durationToleranceMs(srcDurationMs)

            if (!tempOut.exists() || compBytes <= 0L) {
                tempOut.delete()
                return CompressionOutcome.FallbackOriginal(sourceFile, "Compressed output empty — uploading original")
            }
            if (srcDurationMs > 0L && compDurMs > 0L && kotlin.math.abs(compDurMs - srcDurationMs) > tolerance) {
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
                durationMs = if (compDurMs > 0L) compDurMs else srcDurationMs
            )
        } catch (e: Exception) {
            Log.w(TAG, "Surface-to-Surface HW compression fallback: ${e.message}")
            runCatching { tempOut.delete() }
            return CompressionOutcome.FallbackOriginal(
                sourceFile,
                "Hardware compression unavailable (${e.message ?: "error"}) — uploading original"
            )
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { eglBlit?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { encoderInputSurface?.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * Minimal zero-native-lib EGL14 + GLES20 SurfaceTexture blit pipeline:
     * renders decoder external OES frames straight into the hardware encoder input Surface.
     */
    private class SurfaceToSurfaceEglBlit(
        encoderSurface: Surface,
        private val outWidth: Int,
        private val outHeight: Int
    ) : SurfaceTexture.OnFrameAvailableListener {

        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var textureId: Int = -1
        private var program: Int = 0
        private var aPosLoc: Int = 0
        private var aTexLoc: Int = 0
        private var uStMatrixLoc: Int = 0
        private val stMatrix = FloatArray(16)
        private val frameSyncObj = Object()
        private val frameThread = HandlerThread("DvrEglFrameThread").apply { start() }
        private val frameHandler = Handler(frameThread.looper)
        @Volatile private var frameAvailable = false

        val surfaceTexture: SurfaceTexture
        val decoderSurface: Surface

        private val quadVertices: FloatBuffer = ByteBuffer.allocateDirect(QUAD_COORDS.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(QUAD_COORDS); position(0) }

        init {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay === EGL14.EGL_NO_DISPLAY) error("EGL_NO_DISPLAY")
            val version = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) error("eglInitialize failed")

            val attribList = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] == 0) {
                error("eglChooseConfig failed")
            }

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (eglContext === EGL14.EGL_NO_CONTEXT) error("eglCreateContext failed")

            val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], encoderSurface, surfaceAttribs, 0)
            if (eglSurface === EGL14.EGL_NO_SURFACE) error("eglCreateWindowSurface failed")

            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                error("eglMakeCurrent failed")
            }

            val texIds = IntArray(1)
            GLES20.glGenTextures(1, texIds, 0)
            textureId = texIds[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            aPosLoc = GLES20.glGetAttribLocation(program, "aPosition")
            aTexLoc = GLES20.glGetAttribLocation(program, "aTextureCoord")
            uStMatrixLoc = GLES20.glGetUniformLocation(program, "uSTMatrix")

            surfaceTexture = SurfaceTexture(textureId)
            surfaceTexture.setOnFrameAvailableListener(this, frameHandler)
            decoderSurface = Surface(surfaceTexture)
        }

        override fun onFrameAvailable(st: SurfaceTexture?) {
            synchronized(frameSyncObj) {
                frameAvailable = true
                frameSyncObj.notifyAll()
            }
        }

        fun awaitNewImageAndDraw(presentationTimeNs: Long) {
            synchronized(frameSyncObj) {
                val deadline = System.currentTimeMillis() + 2_500L
                while (!frameAvailable) {
                    val waitMs = deadline - System.currentTimeMillis()
                    if (waitMs <= 0L) error("Timed out waiting for decoded video frame")
                    frameSyncObj.wait(waitMs)
                }
                frameAvailable = false
            }

            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(stMatrix)

            GLES20.glViewport(0, 0, outWidth, outHeight)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)

            quadVertices.position(0)
            GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 16, quadVertices)
            GLES20.glEnableVertexAttribArray(aPosLoc)

            quadVertices.position(2)
            GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 16, quadVertices)
            GLES20.glEnableVertexAttribArray(aTexLoc)

            GLES20.glUniformMatrix4fv(uStMatrixLoc, 1, false, stMatrix, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, presentationTimeNs)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        }

        fun release() {
            runCatching { decoderSurface.release() }
            runCatching { surfaceTexture.setOnFrameAvailableListener(null) }
            runCatching { surfaceTexture.release() }
            runCatching { frameThread.quitSafely() }
            if (program != 0) runCatching { GLES20.glDeleteProgram(program) }
            if (textureId >= 0) runCatching { GLES20.glDeleteTextures(1, intArrayOf(textureId), 0) }
            if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
                runCatching { EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT) }
                if (eglSurface !== EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
                if (eglContext !== EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
                runCatching { EGL14.eglReleaseThread() }
                runCatching { EGL14.eglTerminate(eglDisplay) }
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            eglSurface = EGL14.EGL_NO_SURFACE
        }

        private fun compileShader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val status = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(s)
                GLES20.glDeleteShader(s)
                error("Shader compile failed: $log")
            }
            return s
        }

        private fun buildProgram(vsSrc: String, fsSrc: String): Int {
            val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSrc)
            val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSrc)
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, vs)
            GLES20.glAttachShader(p, fs)
            GLES20.glLinkProgram(p)
            val link = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, link, 0)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            if (link[0] == 0) {
                val log = GLES20.glGetProgramInfoLog(p)
                GLES20.glDeleteProgram(p)
                error("Program link failed: $log")
            }
            return p
        }

        companion object {
            private val QUAD_COORDS = floatArrayOf(
                // x, y, u, v
                -1f, -1f, 0f, 0f,
                1f, -1f, 1f, 0f,
                -1f, 1f, 0f, 1f,
                1f, 1f, 1f, 1f
            )

            private const val VERTEX_SHADER =
                "uniform mat4 uSTMatrix;\n" +
                    "attribute vec4 aPosition;\n" +
                    "attribute vec4 aTextureCoord;\n" +
                    "varying vec2 vTextureCoord;\n" +
                    "void main() {\n" +
                    "  gl_Position = aPosition;\n" +
                    "  vTextureCoord = (uSTMatrix * aTextureCoord).xy;\n" +
                    "}\n"

            private const val FRAGMENT_SHADER =
                "#extension GL_OES_EGL_image_external : require\n" +
                    "precision mediump float;\n" +
                    "varying vec2 vTextureCoord;\n" +
                    "uniform samplerExternalOES sTexture;\n" +
                    "void main() {\n" +
                    "  gl_FragColor = texture2D(sTexture, vTextureCoord);\n" +
                    "}\n"
        }
    }
}
