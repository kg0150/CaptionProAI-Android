package com.example.ai

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.firebase.AppCheckMode
import com.example.firebase.AppCheckRegistry
import com.example.media.AudioChunk
import com.example.media.AudioExtractor
import com.example.model.CaptionPhrase
import com.example.model.CaptionWord
import com.example.model.SpeechLanguageOption
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.APINotConfiguredException
import com.google.firebase.ai.type.ContentBlockedException
import com.google.firebase.ai.type.InvalidAPIKeyException
import com.google.firebase.ai.type.PermissionMissingException
import com.google.firebase.ai.type.PromptBlockedException
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestOptions
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.SerializationException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ServiceConnectionHandshakeFailedException
import com.google.firebase.ai.type.ServiceDisabledException
import com.google.firebase.ai.type.UnsupportedUserLocationException
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

data class TranscriptionResult(
    val detectedLanguage: String,
    val phrases: List<CaptionPhrase>
)

data class TranscriptionProgress(
    val progressFraction: Float,
    val stageMessage: String,
    val completedChunks: Int,
    val totalChunks: Int,
    val phrasesDetectedSoFar: Int
)

fun interface ChunkStreamClient {
    fun streamTranscriptionJson(audioBytes: ByteArray, mimeType: String, prompt: String): Flow<String>
}

class CaptionTranscriptionService(
    private val customStreamClient: ChunkStreamClient? = null,
    private val workDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val idleTimeoutMs: Long = CHUNK_STREAM_IDLE_TIMEOUT_MS
) {

    companion object {
        private const val TAG = "CaptionTranscription"
        private const val MODEL_NAME = "gemini-3.8-flash"

        // Per-chunk HTTP socket timeout and per-token streaming inactivity watchdog.
        // Never applies an overall 60s cap across the full video so long videos (1m, 3m, 5m+) complete cleanly.
        private const val CHUNK_HTTP_TIMEOUT_MS = 60_000L
        const val CHUNK_STREAM_IDLE_TIMEOUT_MS = 45_000L
        private const val MAX_RETRIES_PER_CHUNK = 3
    }

    private data class ErrorClassification(
        val retryable: Boolean,
        val retryNotice: String,
        val finalException: IllegalStateException
    )

    private val captionResponseSchema: Schema by lazy {
        Schema.obj(
            properties = mapOf(
                "detectedLanguage" to Schema.string(
                    description = "Detected primary spoken language such as English, Hindi, Urdu, or Hinglish"
                ),
                "phrases" to Schema.array(
                    items = Schema.obj(
                        properties = mapOf(
                            "startMs" to Schema.integer(
                                description = "Phrase start timestamp in milliseconds relative to this audio clip"
                            ),
                            "endMs" to Schema.integer(
                                description = "Phrase end timestamp in milliseconds relative to this audio clip"
                            ),
                            "words" to Schema.array(
                                items = Schema.obj(
                                    properties = mapOf(
                                        "text" to Schema.string(
                                            description = "Single spoken word"
                                        ),
                                        "startMs" to Schema.integer(
                                            description = "Word start timestamp in milliseconds"
                                        ),
                                        "endMs" to Schema.integer(
                                            description = "Word end timestamp in milliseconds"
                                        ),
                                        "emphasis" to Schema.boolean(
                                            description = "True if this word is an important keyword, action, or emotional highlight"
                                        )
                                    )
                                ),
                                description = "Words in this short phrase with accurate voice-synced timestamps"
                            )
                        )
                    ),
                    description = "Short 2-to-5 word reels-style phrases synchronized with speech"
                )
            )
        )
    }

    private val model by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = captionResponseSchema
                temperature = 0.1f
                maxOutputTokens = 8192
            },
            requestOptions = RequestOptions(timeoutInMillis = CHUNK_HTTP_TIMEOUT_MS)
        )
    }

    private val streamClient: ChunkStreamClient by lazy {
        customStreamClient ?: ChunkStreamClient { audioBytes, mimeType, prompt ->
            model.generateContentStream(
                content {
                    inlineData(audioBytes, mimeType)
                    text(prompt)
                }
            ).mapNotNull { chunk -> chunk.text }
        }
    }

    suspend fun transcribeVideo(
        context: Context,
        videoUri: Uri,
        totalVideoDurationMs: Long,
        languageOption: SpeechLanguageOption,
        onProgress: (TranscriptionProgress) -> Unit
    ): TranscriptionResult = withContext(workDispatcher) {
        onProgress(
            TranscriptionProgress(
                progressFraction = 0.04f,
                stageMessage = "Inspecting audio track...",
                completedChunks = 0,
                totalChunks = 1,
                phrasesDetectedSoFar = 0
            )
        )

        val probe = AudioExtractor.probeAudioTrack(context, videoUri, totalVideoDurationMs)
        val effectiveTotalMs = maxOf(totalVideoDurationMs, probe.effectiveDurationMs).coerceAtLeast(1000L)
        val tempDir = File(context.cacheDir, "caption_audio_${System.currentTimeMillis()}").apply {
            mkdirs()
        }

        try {
            transcribeFromAsyncProducer(
                totalChunksEstimate = probe.ranges.size.coerceAtLeast(1),
                totalVideoDurationMs = effectiveTotalMs,
                languageOption = languageOption,
                deleteChunksAfterRead = true,
                onProgress = onProgress
            ) { sendChunk ->
                var extractedCount = 0
                for ((index, range) in probe.ranges.withIndex()) {
                    coroutineContext.ensureActive()
                    val chunk = AudioExtractor.extractSingleChunk(
                        context = context,
                        uri = videoUri,
                        probe = probe,
                        range = range,
                        chunkIndex = index,
                        tempDir = tempDir,
                        allowEmptyTrailing = extractedCount > 0 && index == probe.ranges.lastIndex
                    )
                    if (chunk != null) {
                        extractedCount++
                        sendChunk(chunk)
                    }
                }
                if (extractedCount == 0) {
                    throw IllegalStateException("No playable audio samples could be extracted from this video.")
                }
            }
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    suspend fun transcribeChunks(
        chunks: List<AudioChunk>,
        totalVideoDurationMs: Long,
        languageOption: SpeechLanguageOption,
        onProgress: (TranscriptionProgress) -> Unit
    ): TranscriptionResult = withContext(workDispatcher) {
        if (chunks.isEmpty()) {
            throw IllegalStateException("No audio segments available to transcribe.")
        }
        transcribeFromAsyncProducer(
            totalChunksEstimate = chunks.size,
            totalVideoDurationMs = totalVideoDurationMs.coerceAtLeast(1000L),
            languageOption = languageOption,
            deleteChunksAfterRead = false,
            onProgress = onProgress
        ) { sendChunk ->
            chunks.forEach { chunk ->
                coroutineContext.ensureActive()
                sendChunk(chunk)
            }
        }
    }

    private suspend fun transcribeFromAsyncProducer(
        totalChunksEstimate: Int,
        totalVideoDurationMs: Long,
        languageOption: SpeechLanguageOption,
        deleteChunksAfterRead: Boolean,
        onProgress: (TranscriptionProgress) -> Unit,
        produceChunks: suspend (sendChunk: suspend (AudioChunk) -> Unit) -> Unit
    ): TranscriptionResult = coroutineScope {
        val totalSegments = totalChunksEstimate.coerceAtLeast(1)
        // Buffered capacity of 1 lets chunk N+1 extract in parallel while chunk N streams through AI
        val chunkChannel = Channel<AudioChunk>(capacity = 1)

        val producerJob = launch(workDispatcher) {
            try {
                produceChunks { chunk -> chunkChannel.send(chunk) }
                chunkChannel.close()
            } catch (e: CancellationException) {
                chunkChannel.cancel(e)
                throw e
            } catch (t: Throwable) {
                chunkChannel.close(t)
            }
        }

        val allPhrases = mutableListOf<CaptionPhrase>()
        var primaryLanguage = ""
        var processedChunks = 0

        try {
            for (chunk in chunkChannel) {
                coroutineContext.ensureActive()
                val currentIdx = processedChunks
                val timeWindow = "${formatShortTime(chunk.startMs)}–${formatShortTime(chunk.startMs + chunk.durationMs)}"

                onProgress(
                    TranscriptionProgress(
                        progressFraction = (0.08f + (currentIdx.toFloat() / totalSegments) * 0.87f)
                            .coerceIn(0.08f, 0.94f),
                        stageMessage = "AI transcribing segment ${currentIdx + 1} of $totalSegments ($timeWindow)...",
                        completedChunks = processedChunks,
                        totalChunks = totalSegments,
                        phrasesDetectedSoFar = allPhrases.size
                    )
                )

                val parsed = try {
                    val audioBytes = chunk.file.readBytes()
                    val prompt = buildPrompt(chunk.durationMs, languageOption)
                    transcribeAndParseChunkWithRetry(
                        chunkIndex = currentIdx,
                        totalChunks = totalSegments,
                        timeWindow = timeWindow,
                        chunk = chunk,
                        audioBytes = audioBytes,
                        prompt = prompt,
                        totalVideoDurationMs = totalVideoDurationMs,
                        onRetryStatus = { notice ->
                            val baseFrac = (0.08f + (currentIdx.toFloat() / totalSegments) * 0.87f)
                                .coerceIn(0.08f, 0.94f)
                            onProgress(
                                TranscriptionProgress(
                                    progressFraction = baseFrac,
                                    stageMessage = notice,
                                    completedChunks = processedChunks,
                                    totalChunks = totalSegments,
                                    phrasesDetectedSoFar = allPhrases.size
                                )
                            )
                        }
                    )
                } finally {
                    if (deleteChunksAfterRead) {
                        runCatching { chunk.file.delete() }
                    }
                }

                if (primaryLanguage.isBlank() && parsed.first.isNotBlank()) {
                    primaryLanguage = parsed.first
                }
                allPhrases.addAll(parsed.second)
                processedChunks++

                onProgress(
                    TranscriptionProgress(
                        progressFraction = (0.08f + (processedChunks.toFloat() / totalSegments) * 0.87f)
                            .coerceIn(0.08f, 0.95f),
                        stageMessage = "Segment $processedChunks of $totalSegments complete • ${allPhrases.size} phrases synced",
                        completedChunks = processedChunks,
                        totalChunks = totalSegments,
                        phrasesDetectedSoFar = allPhrases.size
                    )
                )
            }
        } catch (e: CancellationException) {
            producerJob.cancel(e)
            throw e
        } catch (t: Throwable) {
            producerJob.cancel()
            throw t
        }

        if (allPhrases.isEmpty()) {
            throw IllegalStateException(
                "No spoken words were detected in this video's audio. Please verify the video contains audible speech."
            )
        }

        onProgress(
            TranscriptionProgress(
                progressFraction = 0.98f,
                stageMessage = "Aligning word timestamps across ${allPhrases.size} phrases...",
                completedChunks = processedChunks,
                totalChunks = totalSegments,
                phrasesDetectedSoFar = allPhrases.size
            )
        )

        val normalized = normalizePhrases(allPhrases, totalVideoDurationMs)
        TranscriptionResult(
            detectedLanguage = primaryLanguage.ifBlank { languageOption.displayName },
            phrases = normalized
        )
    }

    private suspend fun transcribeAndParseChunkWithRetry(
        chunkIndex: Int,
        totalChunks: Int,
        timeWindow: String,
        chunk: AudioChunk,
        audioBytes: ByteArray,
        prompt: String,
        totalVideoDurationMs: Long,
        onRetryStatus: (String) -> Unit
    ): Pair<String, List<CaptionPhrase>> {
        var lastException: IllegalStateException? = null

        for (attempt in 0..MAX_RETRIES_PER_CHUNK) {
            coroutineContext.ensureActive()
            try {
                val jsonText = collectStreamWithIdleTimeout(
                    stream = streamClient.streamTranscriptionJson(audioBytes, chunk.mimeType, prompt),
                    idleTimeoutMs = idleTimeoutMs
                )
                if (jsonText.isBlank()) {
                    throw IllegalStateException("AI returned an empty transcription stream.")
                }

                return parseChunkJson(
                    jsonText = jsonText,
                    offsetMs = chunk.startMs,
                    chunkDurationMs = chunk.durationMs,
                    maxVideoMs = totalVideoDurationMs
                )
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) {
                    val classified = classifyError(
                        throwable = e,
                        segmentNumber = chunkIndex + 1,
                        totalSegments = totalChunks,
                        timeWindow = timeWindow,
                        attempt = attempt
                    )
                    lastException = classified.finalException
                    Log.w(TAG, "Chunk ${chunkIndex + 1}/$totalChunks ($timeWindow) stream idle timeout on attempt ${attempt + 1}", e)
                    if (classified.retryable && attempt < MAX_RETRIES_PER_CHUNK) {
                        val backoffMs = computeBackoffMs(attempt, isRateLimit = false)
                        onRetryStatus(classified.retryNotice)
                        delay(backoffMs)
                        continue
                    }
                    throw classified.finalException
                }
                throw e
            } catch (t: Throwable) {
                val classified = classifyError(
                    throwable = t,
                    segmentNumber = chunkIndex + 1,
                    totalSegments = totalChunks,
                    timeWindow = timeWindow,
                    attempt = attempt
                )
                lastException = classified.finalException
                Log.w(TAG, "Chunk ${chunkIndex + 1}/$totalChunks ($timeWindow) failed on attempt ${attempt + 1}: ${t.localizedMessage}", t)

                if (!classified.retryable || attempt >= MAX_RETRIES_PER_CHUNK) {
                    throw classified.finalException
                }

                val isRateLimit = isRateLimitError(t)
                val backoffMs = computeBackoffMs(attempt, isRateLimit = isRateLimit)
                onRetryStatus(classified.retryNotice)
                delay(backoffMs)
            }
        }

        throw lastException ?: IllegalStateException(
            "Speech transcription failed on segment ${chunkIndex + 1}/$totalChunks ($timeWindow)."
        )
    }

    private suspend fun collectStreamWithIdleTimeout(
        stream: Flow<String>,
        idleTimeoutMs: Long
    ): String = coroutineScope {
        val tokenChannel = Channel<String>(capacity = Channel.BUFFERED)
        val producerJob = launch {
            try {
                stream.collect { piece ->
                    if (piece.isNotEmpty()) {
                        tokenChannel.send(piece)
                    }
                }
                tokenChannel.close()
            } catch (e: CancellationException) {
                tokenChannel.cancel(e)
                throw e
            } catch (t: Throwable) {
                tokenChannel.close(t)
            }
        }

        val accumulated = StringBuilder()
        try {
            while (true) {
                val result = withTimeout(idleTimeoutMs) {
                    tokenChannel.receiveCatching()
                }
                if (result.isClosed) {
                    val err = result.exceptionOrNull()
                    if (err != null) throw err
                    break
                }
                accumulated.append(result.getOrThrow())
            }
        } catch (e: CancellationException) {
            producerJob.cancel(e)
            throw e
        } finally {
            if (producerJob.isActive) {
                producerJob.cancel()
            }
        }
        accumulated.toString()
    }

    private fun computeBackoffMs(attempt: Int, isRateLimit: Boolean): Long {
        val base = if (isRateLimit) 3_500L else 1_500L
        return base * (1L shl attempt.coerceAtMost(3))
    }

    private fun isRateLimitError(t: Throwable): Boolean {
        if (t is QuotaExceededException) return true
        val lower = extractRawError(t).lowercase(Locale.US)
        return "429" in lower || "quota" in lower || "resource_exhausted" in lower || "rate limit" in lower
    }

    private fun classifyError(
        throwable: Throwable,
        segmentNumber: Int,
        totalSegments: Int,
        timeWindow: String,
        attempt: Int
    ): ErrorClassification {
        val rawDetail = extractRawError(throwable)
        val lower = rawDetail.lowercase(Locale.US)
        val retryLabel = "Attempt ${attempt + 1}/${MAX_RETRIES_PER_CHUNK + 1}"
        val releaseSiteKeyHint = if (AppCheckRegistry.lastStatus.mode == AppCheckMode.RELEASE_MISSING_SITE_KEY) {
            " Release builds require a Google Cloud reCAPTCHA Enterprise Android site key in strings/recaptcha_site_key."
        } else {
            ""
        }

        return when {
            throwable is PermissionMissingException ||
                throwable is InvalidAPIKeyException ||
                "403" in lower || "app check" in lower || "attestation" in lower || "permission_denied" in lower -> {
                ErrorClassification(
                    retryable = false,
                    retryNotice = "",
                    finalException = IllegalStateException(
                        "Firebase App Check or API permission error (HTTP 403) on segment $segmentNumber/$totalSegments.$releaseSiteKeyHint Cause: $rawDetail",
                        throwable
                    )
                )
            }

            throwable is ServiceDisabledException || throwable is APINotConfiguredException -> {
                ErrorClassification(
                    retryable = false,
                    retryNotice = "",
                    finalException = IllegalStateException(
                        "Firebase AI Logic service is not enabled/configured for this project: $rawDetail",
                        throwable
                    )
                )
            }

            throwable is UnsupportedUserLocationException ||
                throwable is ContentBlockedException ||
                throwable is PromptBlockedException -> {
                ErrorClassification(
                    retryable = false,
                    retryNotice = "",
                    finalException = IllegalStateException(
                        "Request rejected by Firebase AI service on segment $segmentNumber/$totalSegments: $rawDetail",
                        throwable
                    )
                )
            }

            "413" in lower || "too large" in lower || "payload" in lower -> {
                ErrorClassification(
                    retryable = false,
                    retryNotice = "",
                    finalException = IllegalStateException(
                        "Audio segment $segmentNumber/$totalSegments ($timeWindow) exceeded API upload limit: $rawDetail",
                        throwable
                    )
                )
            }

            "400" in lower || "invalid_argument" in lower -> {
                ErrorClassification(
                    retryable = false,
                    retryNotice = "",
                    finalException = IllegalStateException(
                        "Invalid API transcription request on segment $segmentNumber/$totalSegments: $rawDetail",
                        throwable
                    )
                )
            }

            isRateLimitError(throwable) -> {
                ErrorClassification(
                    retryable = true,
                    retryNotice = "API rate limit on segment $segmentNumber/$totalSegments ($retryLabel) — backing off & retrying...",
                    finalException = IllegalStateException(
                        "API rate limit / quota exceeded on segment $segmentNumber/$totalSegments ($timeWindow): $rawDetail",
                        throwable
                    )
                )
            }

            throwable is TimeoutCancellationException ||
                throwable is RequestTimeoutException ||
                "timeout" in lower || "timed out" in lower -> {
                ErrorClassification(
                    retryable = true,
                    retryNotice = "AI stream stalled on segment $segmentNumber/$totalSegments ($retryLabel) — retrying...",
                    finalException = IllegalStateException(
                        "AI request timed out on segment $segmentNumber/$totalSegments ($timeWindow): $rawDetail",
                        throwable
                    )
                )
            }

            throwable is ServerException ||
                "500" in lower || "502" in lower || "503" in lower || "504" in lower ||
                "unavailable" in lower || "internal" in lower || "overloaded" in lower -> {
                ErrorClassification(
                    retryable = true,
                    retryNotice = "AI server temporarily unavailable on segment $segmentNumber/$totalSegments ($retryLabel) — retrying...",
                    finalException = IllegalStateException(
                        "AI server error on segment $segmentNumber/$totalSegments ($timeWindow): $rawDetail",
                        throwable
                    )
                )
            }

            throwable is IOException ||
                throwable is ServiceConnectionHandshakeFailedException ||
                "network" in lower || "unable to resolve" in lower ||
                "connect" in lower || "socket" in lower || "reset" in lower -> {
                ErrorClassification(
                    retryable = true,
                    retryNotice = "Network interrupted on segment $segmentNumber/$totalSegments ($retryLabel) — reconnecting...",
                    finalException = IllegalStateException(
                        "Network error on segment $segmentNumber/$totalSegments ($timeWindow): $rawDetail",
                        throwable
                    )
                )
            }

            throwable is JSONException ||
                throwable is SerializationException ||
                "empty transcription" in lower -> {
                ErrorClassification(
                    retryable = true,
                    retryNotice = "Incomplete AI response on segment $segmentNumber/$totalSegments ($retryLabel) — retrying...",
                    finalException = IllegalStateException(
                        "AI returned malformed or empty caption data on segment $segmentNumber/$totalSegments ($timeWindow): $rawDetail",
                        throwable
                    )
                )
            }

            else -> {
                ErrorClassification(
                    retryable = false,
                    retryNotice = "",
                    finalException = IllegalStateException(
                        "Transcription failed on segment $segmentNumber/$totalSegments ($timeWindow): $rawDetail",
                        throwable
                    )
                )
            }
        }
    }

    private fun extractRawError(t: Throwable): String {
        val parts = mutableListOf<String>()
        var cursor: Throwable? = t
        var depth = 0
        while (cursor != null && depth < 4) {
            val msg = cursor.localizedMessage?.trim()
            if (!msg.isNullOrBlank() && msg !in parts) {
                parts.add(msg)
            }
            cursor = cursor.cause
            depth++
        }
        return if (parts.isNotEmpty()) {
            parts.joinToString(" | ")
        } else {
            t::class.java.simpleName
        }
    }

    private fun formatShortTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%02d:%02d", totalSec / 60L, totalSec % 60L)
    }

    private fun buildPrompt(chunkDurationMs: Long, languageOption: SpeechLanguageOption): String {
        return """
            You are an expert multilingual speech-to-caption timing engine for short-form Reels and Podcast videos.
            Listen carefully to the attached audio clip (total duration: $chunkDurationMs ms).

            Language Instruction:
            ${languageOption.promptInstruction}

            Timing & Formatting Rules:
            1. Transcribe ONLY actual spoken speech accurately. If a segment has only silence or music with no speech, return an empty phrases array [].
            2. Break speech into short, punchy caption phrases of 2 to 5 words each (never long paragraphs).
            3. Provide accurate millisecond timestamps (startMs, endMs) for every phrase AND every individual word matching the speaker's exact voice cadence.
            4. All timestamps must fall within 0 to $chunkDurationMs ms.
            5. Mark 1 to 2 meaningful/impactful keywords per phrase with "emphasis": true so they highlight in bright cyan or neon green.
            6. Preserve the original spoken language accurately (support Urdu, Hindi, and English seamlessly).
        """.trimIndent()
    }

    fun parseChunkJson(
        jsonText: String,
        offsetMs: Long,
        chunkDurationMs: Long,
        maxVideoMs: Long
    ): Pair<String, List<CaptionPhrase>> {
        val root = JSONObject(jsonText.trim())
        val detectedLang = root.optString("detectedLanguage", "")
        val phrasesArray = root.optJSONArray("phrases") ?: return detectedLang to emptyList()
        val parsedPhrases = mutableListOf<CaptionPhrase>()

        for (i in 0 until phrasesArray.length()) {
            val pObj = phrasesArray.optJSONObject(i) ?: continue
            val rawStart = pObj.optLong("startMs", 0L).coerceIn(0L, chunkDurationMs)
            val rawEnd = pObj.optLong("endMs", rawStart + 600L)
                .coerceIn(rawStart + 150L, chunkDurationMs.coerceAtLeast(rawStart + 150L))

            val wordsArray = pObj.optJSONArray("words") ?: continue
            val rawWords = mutableListOf<CaptionWord>()
            val wordCount = wordsArray.length()
            if (wordCount == 0) continue

            val fallbackWordSpan = ((rawEnd - rawStart) / wordCount).coerceAtLeast(80L)
            for (w in 0 until wordCount) {
                val wObj = wordsArray.optJSONObject(w) ?: continue
                val wordText = wObj.optString("text", "").trim()
                if (wordText.isEmpty()) continue

                val wStartLocal = wObj.optLong("startMs", rawStart + w * fallbackWordSpan)
                    .coerceIn(rawStart, rawEnd)
                val wEndLocal = wObj.optLong("endMs", wStartLocal + fallbackWordSpan)
                    .coerceIn(wStartLocal + 60L, rawEnd.coerceAtLeast(wStartLocal + 60L))
                val emphasis = wObj.optBoolean("emphasis", false)

                val absStart = (offsetMs + wStartLocal).coerceAtMost(maxVideoMs.coerceAtLeast(1L))
                val absEnd = (offsetMs + wEndLocal).coerceIn(
                    absStart + 60L,
                    maxVideoMs.coerceAtLeast(absStart + 60L)
                )
                rawWords.add(
                    CaptionWord(
                        id = UUID.randomUUID().toString(),
                        text = wordText,
                        startMs = absStart,
                        endMs = absEnd,
                        isEmphasis = emphasis
                    )
                )
            }

            if (rawWords.isNotEmpty()) {
                val phraseStart = minOf(rawWords.first().startMs, offsetMs + rawStart)
                val phraseEnd = maxOf(rawWords.last().endMs, offsetMs + rawEnd)
                    .coerceAtMost(maxVideoMs.coerceAtLeast(phraseStart + 150L))
                val alignedWords = alignWordTimings(rawWords, phraseStart, phraseEnd)
                parsedPhrases.add(
                    CaptionPhrase(
                        id = UUID.randomUUID().toString(),
                        startMs = phraseStart,
                        endMs = phraseEnd,
                        words = alignedWords
                    )
                )
            }
        }
        return detectedLang to parsedPhrases
    }

    private fun alignWordTimings(
        words: List<CaptionWord>,
        phraseStart: Long,
        phraseEnd: Long
    ): List<CaptionWord> {
        if (words.isEmpty()) return words
        val hasCollapsedTiming = words.zipWithNext().any { (a, b) ->
            b.startMs < a.startMs || (b.startMs == a.startMs && b.endMs <= a.endMs)
        }
        if (!hasCollapsedTiming) return words

        // Distribute collapsed word timings proportionally by character length across phrase window
        val totalChars = words.sumOf { it.text.length.coerceAtLeast(1) }.coerceAtLeast(1)
        val totalSpan = (phraseEnd - phraseStart).coerceAtLeast(words.size * 60L)
        var cursor = phraseStart
        return words.mapIndexed { idx, w ->
            val share = if (idx == words.lastIndex) {
                (phraseEnd - cursor).coerceAtLeast(60L)
            } else {
                ((w.text.length.coerceAtLeast(1).toFloat() / totalChars) * totalSpan)
                    .toLong()
                    .coerceAtLeast(60L)
            }
            val wEnd = (cursor + share).coerceAtMost(phraseEnd.coerceAtLeast(cursor + 60L))
            val updated = w.copy(startMs = cursor, endMs = wEnd)
            cursor = wEnd
            updated
        }
    }

    fun normalizePhrases(
        rawPhrases: List<CaptionPhrase>,
        totalVideoDurationMs: Long
    ): List<CaptionPhrase> {
        val sorted = rawPhrases.sortedBy { it.startMs }
        val result = mutableListOf<CaptionPhrase>()

        for (i in sorted.indices) {
            val current = sorted[i]
            val nextStart = sorted.getOrNull(i + 1)?.startMs
            val clampedEnd = if (nextStart != null && current.endMs > nextStart) {
                maxOf(current.startMs + 150L, nextStart - 20L)
            } else {
                current.endMs.coerceAtMost(totalVideoDurationMs.coerceAtLeast(current.startMs + 150L))
            }

            val fixedWords = current.words.mapIndexed { wIdx, word ->
                val wStart = word.startMs.coerceIn(current.startMs, clampedEnd)
                val nextWStart = current.words.getOrNull(wIdx + 1)?.startMs
                val wEnd = if (nextWStart != null && word.endMs > nextWStart) {
                    maxOf(wStart + 50L, nextWStart)
                } else {
                    word.endMs.coerceIn(wStart + 50L, clampedEnd.coerceAtLeast(wStart + 50L))
                }
                word.copy(startMs = wStart, endMs = wEnd)
            }

            result.add(
                current.copy(
                    endMs = clampedEnd.coerceAtLeast(fixedWords.lastOrNull()?.endMs ?: clampedEnd),
                    words = fixedWords
                )
            )
        }
        return result
    }
}
