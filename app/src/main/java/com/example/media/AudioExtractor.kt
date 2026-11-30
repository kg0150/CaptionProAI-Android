package com.example.media

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import com.example.model.VideoMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext

data class AudioChunk(
    val file: File,
    val mimeType: String,
    val startMs: Long,
    val durationMs: Long
)

data class AudioTrackProbe(
    val audioTrackIndex: Int,
    val inputMime: String,
    val effectiveDurationMs: Long,
    val ranges: List<LongRange>
)

object AudioExtractor {

    private const val TAG = "AudioExtractor"
    // 15-second chunks (~90KB M4A) stream quickly from AI and avoid timeouts/JSON truncation on long videos
    const val CHUNK_DURATION_MS = 15_000L
    private const val MAX_DIRECT_CHUNK_BYTES = 8L * 1024L * 1024L
    private const val CODEC_TIMEOUT_US = 10_000L

    fun calculateChunkRanges(totalDurationMs: Long): List<LongRange> {
        val safeTotal = totalDurationMs.coerceAtLeast(500L)
        val ranges = mutableListOf<LongRange>()
        var start = 0L
        while (start < safeTotal) {
            val remaining = safeTotal - start
            // Avoid tiny <2s trailing shards by folding them into the current chunk
            val end = if (remaining <= CHUNK_DURATION_MS + 2_000L) {
                safeTotal
            } else {
                start + CHUNK_DURATION_MS
            }
            ranges.add(start until end)
            if (end >= safeTotal) break
            start = end
        }
        return ranges
    }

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
            var durationMs = 0L
            var width = 1080
            var height = 1920
            var rotation = 0
            var retrieverHasAudio: Boolean? = null

            try {
                retriever.setDataSource(context, uri)
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull() ?: 1080
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull() ?: 1920
                rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull() ?: 0
                val hasAudioMeta = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                if (hasAudioMeta != null) {
                    retrieverHasAudio = hasAudioMeta.equals("yes", ignoreCase = true)
                }
            } finally {
                runCatching { retriever.release() }
            }

            // Probe actual tracks with MediaExtractor so containers missing metadata flags aren't falsely rejected
            val extractorHasAudio = runCatching {
                val probe = MediaExtractor()
                try {
                    probe.setDataSource(context, uri, null)
                    val idx = findAudioTrackIndex(probe)
                    if (idx >= 0 && durationMs <= 0L) {
                        val fmt = probe.getTrackFormat(idx)
                        if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                            durationMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000L
                        }
                    }
                    idx >= 0
                } finally {
                    runCatching { probe.release() }
                }
            }.getOrNull()

            val hasAudio = extractorHasAudio ?: (retrieverHasAudio ?: true)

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
        }

    suspend fun probeAudioTrack(
        context: Context,
        uri: Uri,
        totalDurationMs: Long
    ): AudioTrackProbe = withContext(Dispatchers.IO) {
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
        val effectiveDurationMs = when {
            totalDurationMs > 0L -> totalDurationMs
            inputFormat.containsKey(MediaFormat.KEY_DURATION) ->
                (inputFormat.getLong(MediaFormat.KEY_DURATION) / 1000L).coerceAtLeast(1000L)
            else -> probeLastSampleDurationMs(context, uri, audioTrackIndex)
        }

        AudioTrackProbe(
            audioTrackIndex = audioTrackIndex,
            inputMime = inputMime,
            effectiveDurationMs = effectiveDurationMs,
            ranges = calculateChunkRanges(effectiveDurationMs)
        )
    }

    private fun probeLastSampleDurationMs(
        context: Context,
        uri: Uri,
        audioTrackIndex: Int
    ): Long {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            extractor.selectTrack(audioTrackIndex)
            extractor.seekTo(1_000_000_000_000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var lastUs = 0L
            while (true) {
                val t = extractor.sampleTime
                if (t < 0L) break
                if (t > lastUs) lastUs = t
                if (!extractor.advance()) break
            }
            (lastUs / 1000L + 500L).coerceAtLeast(1000L)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to probe trailing sample duration: ${e.message}")
            60_000L
        } finally {
            runCatching { extractor.release() }
        }
    }

    suspend fun extractSingleChunk(
        context: Context,
        uri: Uri,
        probe: AudioTrackProbe,
        range: LongRange,
        chunkIndex: Int,
        tempDir: File,
        allowEmptyTrailing: Boolean
    ): AudioChunk? = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val startMs = range.first
        val endMs = range.last + 1L
        val chunkDurationMs = (endMs - startMs).coerceAtLeast(500L)
        val outFile = File(tempDir, "chunk_$chunkIndex.m4a")

        var extractedDirectly = false
        if (probe.inputMime == MediaFormat.MIMETYPE_AUDIO_AAC) {
            extractedDirectly = runCatching {
                val sampleCount = remuxAacChunk(
                    context = context,
                    uri = uri,
                    trackIndex = probe.audioTrackIndex,
                    startUs = startMs * 1000L,
                    endUs = endMs * 1000L,
                    outFile = outFile
                )
                sampleCount > 0 && outFile.exists() && outFile.length() in 1L..MAX_DIRECT_CHUNK_BYTES
            }.onFailure { err ->
                Log.w(TAG, "Direct AAC remux fallback for chunk $chunkIndex: ${err.message}")
            }.getOrDefault(false)
        }

        if (!extractedDirectly) {
            if (outFile.exists()) outFile.delete()
            transcodeToMonoAac(
                context = context,
                uri = uri,
                trackIndex = probe.audioTrackIndex,
                startUs = startMs * 1000L,
                endUs = endMs * 1000L,
                outFile = outFile
            )
        }

        if (!outFile.exists() || outFile.length() == 0L) {
            if (outFile.exists()) outFile.delete()
            if (allowEmptyTrailing) {
                Log.i(TAG, "Trailing audio segment ${chunkIndex + 1} has no remaining samples; finishing cleanly.")
                return@withContext null
            }
            throw IllegalStateException(
                "Could not extract spoken audio from segment ${chunkIndex + 1} (${startMs / 1000}s–${endMs / 1000}s)."
            )
        }

        AudioChunk(
            file = outFile,
            mimeType = "audio/mp4",
            startMs = startMs,
            durationMs = chunkDurationMs
        )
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
        val probe = probeAudioTrack(context, uri, totalDurationMs)
        val chunks = mutableListOf<AudioChunk>()

        probe.ranges.forEachIndexed { index, range ->
            val chunk = extractSingleChunk(
                context = context,
                uri = uri,
                probe = probe,
                range = range,
                chunkIndex = index,
                tempDir = tempDir,
                allowEmptyTrailing = chunks.isNotEmpty() && index == probe.ranges.lastIndex
            )
            if (chunk != null) {
                chunks.add(chunk)
            }
            onProgress((index + 1).toFloat() / probe.ranges.size.toFloat())
        }

        if (chunks.isEmpty()) {
            throw IllegalStateException("No playable audio samples could be extracted from this video.")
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
    ): Int {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var writtenSamples = 0
        try {
            extractor.setDataSource(context, uri, null)
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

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
            var lastPtsUs = -1L

            while (true) {
                val sampleTime = extractor.sampleTime
                if (sampleTime < 0 || sampleTime > endUs) break
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break

                if (sampleTime >= startUs) {
                    var relativePts = (sampleTime - startUs).coerceAtLeast(0L)
                    if (relativePts <= lastPtsUs) {
                        relativePts = lastPtsUs + 1L
                    }
                    lastPtsUs = relativePts
                    bufferInfo.offset = 0
                    bufferInfo.size = size
                    bufferInfo.presentationTimeUs = relativePts
                    bufferInfo.flags = extractor.sampleFlags
                    muxer.writeSampleData(muxerTrackIndex, buffer, bufferInfo)
                    writtenSamples++
                }
                extractor.advance()
            }
            muxer.stop()
            return writtenSamples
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
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceIn(8000, 48000)
            } else {
                44100
            }
            val inputChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else {
                1
            }

            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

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
                setInteger(MediaFormat.KEY_BIT_RATE, 48_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32 * 1024)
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
            var currentChannels = inputChannels
            var currentPcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var encoderEosSent = false
            var lastEncPtsUs = 0L

            val drainEncoderLambda: () -> Unit = {
                var drain = true
                while (drain) {
                    val encOutIdx = encoder.dequeueOutputBuffer(encInfo, 0L)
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
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                                newFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            ) {
                                currentPcmEncoding = newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            val isEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            if (outBuf != null && decInfo.size > 0 && decInfo.presentationTimeUs >= startUs) {
                                val pts = (decInfo.presentationTimeUs - startUs).coerceAtLeast(lastEncPtsUs)
                                outBuf.position(decInfo.offset)
                                outBuf.limit(decInfo.offset + decInfo.size)
                                val monoBytes = convertPcmToMono16(outBuf, currentChannels, currentPcmEncoding)
                                lastEncPtsUs = feedMonoBytesWithDrain(
                                    encoder = encoder,
                                    monoBytes = monoBytes,
                                    startPtsUs = pts,
                                    sampleRate = sampleRate,
                                    drainEncoder = drainEncoderLambda
                                )
                            }
                            decoder.releaseOutputBuffer(outIdx, false)
                            if (isEos) {
                                decoderDone = true
                            }
                        }
                    }
                }

                if (decoderDone && !encoderEosSent) {
                    drainEncoderLambda()
                    val encInIdx = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (encInIdx >= 0) {
                        encoder.queueInputBuffer(
                            encInIdx,
                            0,
                            0,
                            lastEncPtsUs,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM
                        )
                        encoderEosSent = true
                    }
                }

                drainEncoderLambda()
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

    private fun convertPcmToMono16(
        pcmBuffer: ByteBuffer,
        channels: Int,
        pcmEncoding: Int
    ): ByteArray {
        val safeChannels = channels.coerceAtLeast(1)
        if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
            val floatBuf = pcmBuffer.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val frames = floatBuf.remaining() / safeChannels
            if (frames <= 0) return ByteArray(0)
            val monoBytes = ByteArray(frames * 2)
            val out = ByteBuffer.wrap(monoBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frames) {
                var sum = 0f
                for (c in 0 until safeChannels) {
                    sum += floatBuf.get()
                }
                val sample = ((sum / safeChannels) * 32767f)
                    .toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
                out.putShort(sample)
            }
            return monoBytes
        }

        val shortBuf = pcmBuffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val frames = shortBuf.remaining() / safeChannels
        if (frames <= 0) return ByteArray(0)
        val monoBytes = ByteArray(frames * 2)
        val out = ByteBuffer.wrap(monoBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            var sum = 0
            for (c in 0 until safeChannels) {
                sum += shortBuf.get().toInt()
            }
            val monoSample = (sum / safeChannels)
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            out.putShort(monoSample)
        }
        return monoBytes
    }

    private fun feedMonoBytesWithDrain(
        encoder: MediaCodec,
        monoBytes: ByteArray,
        startPtsUs: Long,
        sampleRate: Int,
        drainEncoder: () -> Unit
    ): Long {
        var offset = 0
        var emptyTries = 0
        var currentPtsUs = startPtsUs
        val safeRate = sampleRate.coerceAtLeast(8000)
        while (offset < monoBytes.size) {
            drainEncoder()
            val encInIdx = encoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
            if (encInIdx < 0) {
                emptyTries++
                if (emptyTries > 200) {
                    throw IllegalStateException("Audio encoder stalled while transcoding audio track.")
                }
                continue
            }
            emptyTries = 0
            val dst = encoder.getInputBuffer(encInIdx)!!
            dst.clear()
            val chunkLen = minOf(dst.remaining(), monoBytes.size - offset)
            dst.put(monoBytes, offset, chunkLen)
            encoder.queueInputBuffer(encInIdx, 0, chunkLen, currentPtsUs, 0)
            offset += chunkLen
            val chunkDurationUs = ((chunkLen / 2L) * 1_000_000L / safeRate).coerceAtLeast(1L)
            currentPtsUs += chunkDurationUs
        }
        return currentPtsUs
    }
}
