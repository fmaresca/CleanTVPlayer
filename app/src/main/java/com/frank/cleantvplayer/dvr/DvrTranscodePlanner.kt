package com.frank.cleantvplayer.dvr

import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import androidx.media3.common.MimeTypes
import java.io.File
import java.net.URI

object DvrTranscodePlanner {

    data class SourceVideoInfo(
        val mimeType: String?,
        val width: Int,
        val height: Int,
        val bitrateBps: Long,
        val durationUs: Long,
        val fileSizeBytes: Long
    )

    data class TranscodePlan(
        val shouldTranscode: Boolean,
        val skipReason: String?,
        val videoMimeType: String,
        val targetWidth: Int,
        val targetHeight: Int,
        val targetVideoBitrateBps: Int,
        val targetAudioBitrateBps: Int = 128_000
    )

    data class HlsVariant(
        val height: Int,
        val codecs: String,
        val url: String
    )

    fun plan(
        profile: DvrScheduler.CompressionProfile,
        source: SourceVideoInfo,
        hasHardwareHevcEncoder: Boolean
    ): TranscodePlan {
        if (profile == DvrScheduler.CompressionProfile.OFF) {
            return TranscodePlan(
                shouldTranscode = false,
                skipReason = "Compression disabled",
                videoMimeType = MimeTypes.VIDEO_H265,
                targetWidth = source.width,
                targetHeight = source.height,
                targetVideoBitrateBps = 0
            )
        }

        val maxHeight = profile.maxHeight
        val skipBitrateThreshold = when (profile) {
            DvrScheduler.CompressionProfile.TV_1080P_HEVC -> 3_500_000L
            DvrScheduler.CompressionProfile.COMPACT_720P_HEVC -> 2_000_000L
            DvrScheduler.CompressionProfile.OFF -> Long.MAX_VALUE
        }

        val isEfficientCodec = source.mimeType.equals(MimeTypes.VIDEO_H265, ignoreCase = true) ||
            source.mimeType.equals("video/hevc", ignoreCase = true) ||
            source.mimeType.equals(MimeTypes.VIDEO_AV1, ignoreCase = true) ||
            source.mimeType.equals("video/av01", ignoreCase = true)
        val withinRes = source.height in 1..maxHeight
        val withinBitrate = source.bitrateBps in 1..skipBitrateThreshold

        if (isEfficientCodec && withinRes && withinBitrate) {
            return TranscodePlan(
                shouldTranscode = false,
                skipReason = "Already HEVC/AV1 within resolution and bitrate cap",
                videoMimeType = source.mimeType ?: MimeTypes.VIDEO_H265,
                targetWidth = source.width,
                targetHeight = source.height,
                targetVideoBitrateBps = source.bitrateBps.toInt()
            )
        }

        val targetMime = if (hasHardwareHevcEncoder) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264
        val (targetW, targetH) = if (source.height > maxHeight && source.width > 0 && source.height > 0) {
            val scaledW = ((source.width.toDouble() * maxHeight) / source.height.toDouble()).toInt()
            val evenW = ((scaledW + 1) / 2) * 2
            evenW.coerceAtLeast(2) to maxHeight
        } else {
            source.width.coerceAtLeast(0) to source.height.coerceAtLeast(0)
        }

        val targetBitrate = when (profile) {
            DvrScheduler.CompressionProfile.TV_1080P_HEVC ->
                if (hasHardwareHevcEncoder) 3_000_000 else 4_500_000
            DvrScheduler.CompressionProfile.COMPACT_720P_HEVC ->
                if (hasHardwareHevcEncoder) 1_600_000 else 2_500_000
            DvrScheduler.CompressionProfile.OFF -> 0
        }

        return TranscodePlan(
            shouldTranscode = true,
            skipReason = null,
            videoMimeType = targetMime,
            targetWidth = targetW,
            targetHeight = targetH,
            targetVideoBitrateBps = targetBitrate
        )
    }

    fun hasEnoughSpaceForTranscode(
        availableBytes: Long,
        sourceLengthBytes: Long,
        minFreeSpaceBytes: Long
    ): Boolean {
        if (sourceLengthBytes <= 0L) return false
        return availableBytes >= (sourceLengthBytes + minFreeSpaceBytes.coerceAtLeast(0L))
    }

    fun shouldKeepTranscodedOutput(originalFile: File, transcodedFile: File): Boolean {
        if (!transcodedFile.exists() || transcodedFile.length() <= 0L) return false
        val origLen = originalFile.length()
        if (origLen <= 0L) return true
        val tenPercentSmaller = transcodedFile.length() <= (origLen * 0.90).toLong()
        val convertedFromTs = originalFile.extension.equals("ts", ignoreCase = true) &&
            transcodedFile.length() <= origLen
        return tenPercentSmaller || convertedFromTs
    }

    fun appendQualityTag(existingQuality: String?, tag: String): String {
        val trimmed = existingQuality?.trim().orEmpty()
        if (trimmed.isEmpty()) return tag
        if (trimmed.contains(tag, ignoreCase = true)) return trimmed
        return "$trimmed $tag"
    }

    fun atomicSwapOutput(
        sourceFile: File,
        tempOutFile: File,
        finalMp4File: File,
        originalLastModified: Long
    ): Boolean {
        if (!tempOutFile.exists() || tempOutFile.length() <= 0L) return false
        return if (sourceFile.absolutePath == finalMp4File.absolutePath) {
            val backupFile = File(sourceFile.parentFile, "${sourceFile.name}.bak")
            if (backupFile.exists()) backupFile.delete()
            if (!sourceFile.renameTo(backupFile)) {
                return false
            }
            if (tempOutFile.renameTo(finalMp4File)) {
                if (originalLastModified > 0L) {
                    finalMp4File.setLastModified(originalLastModified)
                }
                backupFile.delete()
                true
            } else {
                backupFile.renameTo(sourceFile)
                tempOutFile.delete()
                false
            }
        } else {
            if (finalMp4File.exists()) finalMp4File.delete()
            if (tempOutFile.renameTo(finalMp4File)) {
                if (originalLastModified > 0L) {
                    finalMp4File.setLastModified(originalLastModified)
                }
                true
            } else {
                tempOutFile.delete()
                false
            }
        }
    }

    fun inspectSource(file: File): SourceVideoInfo? {
        if (!file.exists() || file.length() <= 0L) return null
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            var videoFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME)
                if (mime?.startsWith("video/", ignoreCase = true) == true) {
                    videoFormat = fmt
                    break
                }
            }
            if (videoFormat == null) return null
            val mime = videoFormat.getString(MediaFormat.KEY_MIME)
            val width = if (videoFormat.containsKey(MediaFormat.KEY_WIDTH)) videoFormat.getInteger(MediaFormat.KEY_WIDTH) else 0
            val height = if (videoFormat.containsKey(MediaFormat.KEY_HEIGHT)) videoFormat.getInteger(MediaFormat.KEY_HEIGHT) else 0
            val durationUs = if (videoFormat.containsKey(MediaFormat.KEY_DURATION)) videoFormat.getLong(MediaFormat.KEY_DURATION) else 0L
            val formatBitrate = if (videoFormat.containsKey(MediaFormat.KEY_BIT_RATE)) videoFormat.getInteger(MediaFormat.KEY_BIT_RATE).toLong() else 0L
            val fileSize = file.length()
            val avgBitrate = if (durationUs > 0L) {
                (fileSize * 8_000_000L) / durationUs
            } else {
                formatBitrate
            }
            SourceVideoInfo(
                mimeType = mime,
                width = width,
                height = height,
                bitrateBps = if (avgBitrate > 0L) avgBitrate else formatBitrate,
                durationUs = durationUs,
                fileSizeBytes = fileSize
            )
        } catch (_: Exception) {
            null
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {}
        }
    }

    fun hasHardwareHevcEncoder(): Boolean {
        return try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                if (!info.isEncoder) return@any false
                val isSoftware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.isSoftwareOnly || !info.isHardwareAccelerated
                } else {
                    info.name.startsWith("OMX.google.", ignoreCase = true) ||
                        info.name.startsWith("c2.android.", ignoreCase = true)
                }
                if (isSoftware) return@any false
                info.supportedTypes.any { it.equals("video/hevc", ignoreCase = true) }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun pickBestVariantUrl(
        baseUrl: String,
        masterText: String,
        profile: DvrScheduler.CompressionProfile = DvrScheduler.CompressionProfile.TV_1080P_HEVC
    ): String? {
        val lines = masterText.lines()
        val variants = mutableListOf<HlsVariant>()
        var pendingHeight = -1
        var pendingCodecs = ""
        for (raw in lines) {
            val line = raw.trim()
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val resMatch = Regex("RESOLUTION=\\d+x(\\d+)").find(line)
                pendingHeight = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 720
                val codecsMatch = Regex("CODECS=\"([^\"]+)\"").find(line)
                pendingCodecs = codecsMatch?.groupValues?.getOrNull(1).orEmpty()
            } else if (line.isNotEmpty() && !line.startsWith("#")) {
                val resolvedUrl = resolveUrl(baseUrl, line)
                val height = if (pendingHeight > 0) pendingHeight else 720
                variants.add(HlsVariant(height = height, codecs = pendingCodecs, url = resolvedUrl))
                pendingHeight = -1
                pendingCodecs = ""
            }
        }
        if (variants.isEmpty()) return null
        val cap = profile.maxHeight
        val underCap = variants.filter { it.height <= cap }
        val pool = underCap.ifEmpty {
            val minH = variants.minOf { it.height }
            variants.filter { it.height == minH }
        }
        val bestHeight = pool.maxOf { it.height }
        val topTier = pool.filter { it.height == bestHeight }
        val hevcPreferred = topTier.firstOrNull { isHevcCodecString(it.codecs) }
        return (hevcPreferred ?: topTier.first()).url
    }

    private fun isHevcCodecString(codecs: String): Boolean {
        val lower = codecs.lowercase()
        return lower.contains("hvc1") || lower.contains("hev1")
    }

    private fun resolveUrl(baseUrl: String, relative: String): String {
        return if (relative.startsWith("http://", true) || relative.startsWith("https://", true)) {
            relative
        } else {
            URI(baseUrl).resolve(relative).toString()
        }
    }
}
