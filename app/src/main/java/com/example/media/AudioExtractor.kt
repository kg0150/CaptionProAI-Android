package com.example.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.OpenableColumns
import com.example.model.VideoMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext

data class AudioChunk(
    val file: File,
    val mimeType: String,
    val startMs: Long,
    val durationMs: Long
)

object AudioExtractor {

    private const val CHUNK_DURATION_MS = 180_000L // 3 minutes per chunk
    private const val MAX_DIRECT_CHUNK_BYTES = 8L * 1024L * 1024L // 8 MB safe under 20MB base64 limit
    private const val CODEC_TIMEOUT_US = 10_000L

    suspend fun readVideoMetadata(context: Context, uri: Uri): VideoMetadata =
        withContext(Dispatchers.IO) {
            var displayName = "video.mp4"
            var fileSize = 0L
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) {
                        cursor.getString(nameIdx)?.let { displayName = it }
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        fileSize = cursor.getLong(sizeIdx)
                    }
                }
            }

            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull() ?: 1080
                val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull() ?: 1920
                val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull() ?: 0
                val hasAudioMeta = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                val hasAudio = hasAudioMeta == null || hasAudioMeta.equals("yes", ignoreCase = true)

                VideoMetadata(
                    uri = uri,
                    displayName = displayName,
                    durationMs = durationMs,
                    width = width,
                    height = height,
                    rotationDegrees = rotation,
                    fileSizeBytes = fileSize,
                    hasAudio = hasAudio
                )
            } finally {
                runCatching { retriever.release() }
            }
        }

    suspend fun extractAudioChunks(
        context: Context,
        uri: Uri,
        totalDurationMs: Long,
        onProgress: (Float) -> Unit
    ): List<AudioChunk> = withContext(Dispatchers.IO) {
        val tempDir = File(context.cacheDir, "caption_audio_${System.currentTimeMillis()}").apply {
            mkdirs()
        }

        val probeExtractor = MediaExtractor()
        val audioTrackIndex: Int
        val inputFormat: MediaFormat
        try {
            probeExtractor.setDataSource(context, uri, null)
            audioTrackIndex = findAudioTrackIndex(probeExtractor)
            if (audioTrackIndex < 0) {
                throw IllegalStateException("This video does not contain an audio track.")
            }
            inputFormat = probeExtractor.getTrackFormat(audioTrackIndex)
        } finally {
            runCatching { probeExtractor.release() }
        }

        val inputMime = inputFormat.getString(MediaFormat.KEY_MIME).orEmpty()
        val effectiveDurationMs = if (totalDurationMs > 0L) {
            totalDurationMs
        } else if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
            inputFormat.getLong(MediaFormat.KEY_DURATION) / 1000L
        } else {
            60_000L
        }

        val chunkCount = ((effectiveDurationMs + CHUNK_DURATION_MS - 1) / CHUNK_DURATION_MS)
            .toInt()
            .coerceAtLeast(1)

        val chunks = mutableListOf<AudioChunk>()
        for (index in 0 until chunkCount) {
            coroutineContext.ensureActive()
            val startMs = index * CHUNK_DURATION_MS
            val endMs = ((index + 1) * CHUNK_DURATION_MS).coerceAtMost(effectiveDurationMs)
            val chunkDurationMs = (endMs - startMs).coerceAtLeast(500L)
            val outFile = File(tempDir, "chunk_$index.m4a")

            var extractedDirectly = false
            if (inputMime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                extractedDirectly = runCatching {
                    remuxAacChunk(
                        context = context,
                        uri = uri,
                        trackIndex = audioTrackIndex,
                        startUs = startMs * 1000L,
                        endUs = endMs * 1000L,
                        outFile = outFile
                    )
                    outFile.exists() && outFile.length() in 1L..MAX_DIRECT_CHUNK_BYTES
                }.getOrDefault(false)
            }

            if (!extractedDirectly) {
                if (outFile.exists()) outFile.delete()
                transcodeToMonoAac(
                    context = context,
                    uri = uri,
                    trackIndex = audioTrackIndex,
                    startUs = startMs * 1000L,
                    endUs = endMs * 1000L,
                    outFile = outFile
                )
            }

            if (!outFile.exists() || outFile.length() == 0L) {
                throw IllegalStateException("Could not extract spoken audio from the video.")
            }

            chunks.add(
                AudioChunk(
                    file = outFile,
                    mimeType = "audio/mp4",
                    startMs = startMs,
                    durationMs = chunkDurationMs
                )
            )
            onProgress((index + 1).toFloat() / chunkCount.toFloat())
        }
        chunks
    }

    private fun findAudioTrackIndex(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) return i
        }
        return -1
    }

    private fun remuxAacChunk(
        context: Context,
        uri: Uri,
        trackIndex: Int,
        startUs: Long,
        endUs: Long,
        outFile: File
    ) {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(context, uri, null)
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxerTrackIndex = muxer.addTrack(format)
            muxer.start()

            val bufferSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(64 * 1024)
            } else {
                256 * 1024
            }
            val buffer = ByteBuffer.allocate(bufferSize)
            val bufferInfo = MediaCodec.BufferInfo()
            var basePtsUs = -1L

            while (true) {
                val sampleTime = extractor.sampleTime
                if (sampleTime < 0 || sampleTime > endUs) break
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break

                if (sampleTime >= startUs) {
                    if (basePtsUs < 0) basePtsUs = sampleTime
                    bufferInfo.offset = 0
                    bufferInfo.size = size
                    bufferInfo.presentationTimeUs = (sampleTime - basePtsUs).coerceAtLeast(0L)
                    bufferInfo.flags = extractor.sampleFlags
                    muxer.writeSampleData(muxerTrackIndex, buffer, bufferInfo)
                }
                extractor.advance()
            }
            muxer.stop()
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun transcodeToMonoAac(
        context: Context,
        uri: Uri,
        trackIndex: Int,
        startUs: Long,
        endUs: Long,
        outFile: File
    ) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null

        try {
            extractor.setDataSource(context, uri, null)
            extractor.selectTrack(trackIndex)
            val inputFormat = extractor.getTrackFormat(trackIndex)
            val inputMime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalStateException("Missing audio MIME type")

            val sampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                44100
            }
            val inputChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else {
                1
            }

            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

            decoder = MediaCodec.createDecoderByType(inputMime).apply {
                configure(inputFormat, null, null, 0)
                start()
            }

            val encodeFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                sampleRate,
                1
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
            }

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(encodeFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decoderDone = false
            var encoderDone = false
            var muxerStarted = false
            var muxerTrack = -1
            var basePtsUs = -1L
            var currentChannels = inputChannels

            while (!encoderDone) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx)!!
                        val sampleTime = extractor.sampleTime
                        if (sampleTime < 0 || sampleTime > endUs) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val size = extractor.readSampleData(buf, 0)
                            if (size < 0) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                decoder.queueInputBuffer(inIdx, 0, size, sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                if (!decoderDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, CODEC_TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val newFmt = decoder.outputFormat
                            if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                currentChannels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            if (outBuf != null && decInfo.size > 0 && decInfo.presentationTimeUs >= startUs) {
                                if (basePtsUs < 0) basePtsUs = decInfo.presentationTimeUs
                                val pts = (decInfo.presentationTimeUs - basePtsUs).coerceAtLeast(0L)
                                outBuf.position(decInfo.offset)
                                outBuf.limit(decInfo.offset + decInfo.size)
                                feedMonoPcmToEncoder(encoder, outBuf, currentChannels, pts)
                            }
                            decoder.releaseOutputBuffer(outIdx, false)
                            if (isEos) {
                                val encInIdx = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US * 5)
                                if (encInIdx >= 0) {
                                    encoder.queueInputBuffer(
                                        encInIdx,
                                        0,
                                        0,
                                        0L,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                    )
                                }
                                decoderDone = true
                            }
                        }
                    }
                }

                var drain = true
                while (drain) {
                    val encOutIdx = encoder.dequeueOutputBuffer(encInfo, CODEC_TIMEOUT_US)
                    when {
                        encOutIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> drain = false
                        encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                muxerTrack = muxer.addTrack(encoder.outputFormat)
                                muxer.start()
                                muxerStarted = true
                            }
                        }
                        encOutIdx >= 0 -> {
                            val encBuf = encoder.getOutputBuffer(encOutIdx)
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                                encInfo.size > 0 &&
                                encBuf != null &&
                                muxerStarted
                            ) {
                                encBuf.position(encInfo.offset)
                                encBuf.limit(encInfo.offset + encInfo.size)
                                muxer.writeSampleData(muxerTrack, encBuf, encInfo)
                            }
                            encoder.releaseOutputBuffer(encOutIdx, false)
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                encoderDone = true
                                drain = false
                            }
                        }
                    }
                }
            }
            if (muxerStarted) {
                muxer.stop()
            }
        } finally {
            runCatching { decoder?.stop(); decoder?.release() }
            runCatching { encoder?.stop(); encoder?.release() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun feedMonoPcmToEncoder(
        encoder: MediaCodec,
        pcmBuffer: ByteBuffer,
        channels: Int,
        ptsUs: Long
    ) {
        val shortBuffer = pcmBuffer.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val totalSamples = shortBuffer.remaining()
        val frames = totalSamples / channels.coerceAtLeast(1)
        if (frames <= 0) return

        val monoBytes = ByteArray(frames * 2)
        val monoOut = ByteBuffer.wrap(monoBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            var sum = 0
            for (c in 0 until channels) {
                sum += shortBuffer.get().toInt()
            }
            val monoSample = (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            monoOut.putShort(monoSample)
        }

        var offset = 0
        while (offset < monoBytes.size) {
            val encInIdx = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US * 5)
            if (encInIdx < 0) continue
            val dst = encoder.getInputBuffer(encInIdx)!!
            dst.clear()
            val chunkLen = minOf(dst.remaining(), monoBytes.size - offset)
            dst.put(monoBytes, offset, chunkLen)
            encoder.queueInputBuffer(encInIdx, 0, chunkLen, ptsUs, 0)
            offset += chunkLen
        }
    }
}
