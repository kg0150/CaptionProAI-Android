package com.example

import android.graphics.Typeface
import androidx.annotation.OptIn
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import com.example.ai.CaptionTranscriptionService
import com.example.ai.ChunkStreamClient
import com.example.ai.TranscriptionProgress
import com.example.media.AudioChunk
import com.example.media.AudioExtractor
import com.example.media.CaptionRenderer
import com.example.media.DynamicCaptionBitmapOverlay
import com.example.model.CaptionStyleConfig
import com.example.model.CaptionStylePreset
import com.example.model.SpeechLanguageOption
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@kotlin.OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VideoPipelineTest {

    private fun createTempChunks(durationMs: Long): Pair<File, List<AudioChunk>> {
        val dir = File.createTempFile("caption_test_", "").apply {
            delete()
            mkdirs()
        }
        val ranges = AudioExtractor.calculateChunkRanges(durationMs)
        val chunks = ranges.mapIndexed { idx, range ->
            val file = File(dir, "chunk_$idx.m4a").apply { writeBytes(byteArrayOf(idx.toByte(), 2, 3, 4)) }
            AudioChunk(
                file = file,
                mimeType = "audio/mp4",
                startMs = range.first,
                durationMs = (range.last + 1L - range.first)
            )
        }
        return dir to chunks
    }

    @Test
    fun `chunk calculation covers 30s, 1m, 3m, and 5m videos without gaps or 60s limit`() {
        val expectedCounts = listOf(
            30_000L to 2,   // 30 seconds -> 2 x 15s
            60_000L to 4,   // 1 minute   -> 4 x 15s
            180_000L to 12, // 3 minutes  -> 12 x 15s
            300_000L to 20  // 5 minutes  -> 20 x 15s
        )
        expectedCounts.forEach { (durationMs, count) ->
            val ranges = AudioExtractor.calculateChunkRanges(durationMs)
            assertEquals("Expected $count chunks for ${durationMs}ms", count, ranges.size)
            assertEquals(0L, ranges.first().first)
            for (i in 1 until ranges.size) {
                assertEquals(ranges[i - 1].last + 1L, ranges[i].first)
            }
            assertEquals(durationMs, ranges.last().last + 1L)
        }
    }

    @Test
    fun `async streaming transcription completes 30s, 1m, 3m, and 5m workflows even when total duration exceeds 60s`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val durations = listOf(
                30_000L to SpeechLanguageOption.ENGLISH,
                60_000L to SpeechLanguageOption.HINDI,
                180_000L to SpeechLanguageOption.URDU,
                300_000L to SpeechLanguageOption.AUTO
            )

            durations.forEach { (videoDurationMs, langOption) ->
                val (tempDir, chunks) = createTempChunks(videoDurationMs)
                try {
                    val seenPrompts = mutableListOf<String>()
                    val chunkCounter = AtomicInteger(0)

                    // Simulate streaming tokens taking 5 seconds per 15s chunk:
                    // For a 5-minute video (20 chunks), total virtual elapsed time = 100s (> 60s!).
                    val service = CaptionTranscriptionService(
                        customStreamClient = ChunkStreamClient { _, _, prompt ->
                            seenPrompts.add(prompt)
                            val idx = chunkCounter.getAndIncrement()
                            val sampleWords = when (langOption) {
                                SpeechLanguageOption.ENGLISH -> """["Focus","Now","Chunk$idx"]"""
                                SpeechLanguageOption.HINDI -> """["मेहनत","ही","जीत"]"""
                                SpeechLanguageOption.URDU -> """["کامیابی","کی","راہ"]"""
                                else -> """["Zindagi","Mein","Jeet"]"""
                            }
                            flow {
                                delay(2_500L)
                                emit("""{"detectedLanguage":"${langOption.displayName}","phrases":[{"startMs":1000,"endMs":4000,"words":[""")
                                delay(2_500L)
                                val jsonWords = org.json.JSONArray(sampleWords)
                                emit(
                                    """{"text":"${jsonWords.getString(0)}","startMs":1000,"endMs":2000,"emphasis":true},""" +
                                        """{"text":"${jsonWords.getString(1)}","startMs":2000,"endMs":3000,"emphasis":false},""" +
                                        """{"text":"${jsonWords.getString(2)}","startMs":3000,"endMs":4000,"emphasis":true}]}]}"""
                                )
                            }
                        },
                        workDispatcher = dispatcher,
                        idleTimeoutMs = 30_000L
                    )

                    val progressEvents = mutableListOf<TranscriptionProgress>()
                    val result = service.transcribeChunks(
                        chunks = chunks,
                        totalVideoDurationMs = videoDurationMs,
                        languageOption = langOption,
                        onProgress = { progressEvents.add(it) }
                    )

                    assertEquals(chunks.size, result.phrases.size)
                    assertTrue(progressEvents.isNotEmpty())
                    assertEquals(chunks.size, progressEvents.last().completedChunks)

                    // Confirm prompt enforces selected language rule
                    assertTrue(
                        seenPrompts.first().contains(langOption.promptInstruction)
                    )

                    // Verify timestamps across the entire video timeline including past 3m/4m/5m marks
                    val lastPhrase = result.phrases.last()
                    val expectedLastStart = chunks.last().startMs + 1000L
                    assertEquals(expectedLastStart, lastPhrase.startMs)
                    assertEquals(expectedLastStart + 3000L, lastPhrase.endMs)
                    assertTrue(lastPhrase.endMs <= videoDurationMs)
                } finally {
                    tempDir.deleteRecursively()
                }
            }
        }

    @Test
    fun `retries recover from rate limits, server 503, network drops, and stream idle timeouts`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val (tempDir, chunks) = createTempChunks(45_000L) // 3 chunks (0..15s, 15..30s, 30..45s)
            try {
                val chunk0Attempts = AtomicInteger(0)
                val chunk1Attempts = AtomicInteger(0)
                val chunk2Attempts = AtomicInteger(0)
                val retryNotices = mutableListOf<String>()

                val service = CaptionTranscriptionService(
                    customStreamClient = ChunkStreamClient { audioBytes, _, prompt ->
                        val chunkIdx = audioBytes[0].toInt()
                        flow {
                            when (chunkIdx) {
                                0 -> {
                                    // Chunk 0 hits 429 rate limit twice, then succeeds
                                    if (chunk0Attempts.getAndIncrement() < 2) {
                                        throw IllegalStateException("HTTP 429 RESOURCE_EXHAUSTED quota exceeded")
                                    }
                                }
                                1 -> {
                                    // Chunk 1 hits 503 server error once and network IOException once, then succeeds
                                    when (chunk1Attempts.getAndIncrement()) {
                                        0 -> throw RuntimeException("503 Service Unavailable")
                                        1 -> throw IOException("Network connection reset")
                                    }
                                }
                                2 -> {
                                    // Chunk 2 stalls once past per-packet idle timeout (6s > 5s test watchdog), then succeeds
                                    if (chunk2Attempts.getAndIncrement() == 0) {
                                        delay(6_000L)
                                    }
                                }
                            }

                            assertTrue(prompt.isNotBlank())
                            emit(
                                """{"detectedLanguage":"English","phrases":[{"startMs":500,"endMs":2500,"words":[{"text":"Keep","startMs":500,"endMs":1500,"emphasis":false},{"text":"Going","startMs":1500,"endMs":2500,"emphasis":true}]}]}"""
                            )
                        }
                    },
                    workDispatcher = dispatcher,
                    idleTimeoutMs = 5_000L
                )

                val result = service.transcribeChunks(
                    chunks = chunks,
                    totalVideoDurationMs = 45_000L,
                    languageOption = SpeechLanguageOption.ENGLISH,
                    onProgress = { progress ->
                        if ("retrying" in progress.stageMessage.lowercase() || "reconnecting" in progress.stageMessage.lowercase()) {
                            retryNotices.add(progress.stageMessage)
                        }
                    }
                )

                assertEquals(3, result.phrases.size)
                assertTrue(retryNotices.any { "rate limit" in it.lowercase() })
                assertTrue(retryNotices.any { "server" in it.lowercase() })
                assertTrue(retryNotices.any { "network" in it.lowercase() })
                assertTrue(retryNotices.any { "stalled" in it.lowercase() })
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `fatal API errors fail transparently with actual error details and never emit fake captions`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val (tempDir, chunks) = createTempChunks(30_000L)
            try {
                val attempts = AtomicInteger(0)
                val service = CaptionTranscriptionService(
                    customStreamClient = ChunkStreamClient { _, _, _ ->
                        flow {
                            attempts.incrementAndGet()
                            throw IllegalStateException("HTTP 403 App Check token attestation rejected: debug secret mismatch")
                        }
                    },
                    workDispatcher = dispatcher,
                    idleTimeoutMs = 5_000L
                )

                try {
                    service.transcribeChunks(
                        chunks = chunks,
                        totalVideoDurationMs = 30_000L,
                        languageOption = SpeechLanguageOption.AUTO,
                        onProgress = {}
                    )
                    fail("Expected transcription to fail loudly with real API error")
                } catch (e: IllegalStateException) {
                    // 403 must not retry blindly and must include real server cause
                    assertEquals(1, attempts.get())
                    assertTrue(e.message!!.contains("HTTP 403"))
                    assertTrue(e.message!!.contains("debug secret mismatch"))
                }
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @OptIn(UnstableApi::class)
    @Test
    fun `dynamic caption bitmap overlay keeps constant texture size past 30s and during silent gaps`() {
        val service = CaptionTranscriptionService()
        val chunk1Json = """
            {
              "detectedLanguage": "English",
              "phrases": [
                {
                  "startMs": 7000,
                  "endMs": 9500,
                  "words": [
                    {"text": "Keep", "startMs": 7000, "endMs": 8000, "emphasis": false},
                    {"text": "Going", "startMs": 8000, "endMs": 9500, "emphasis": true}
                  ]
                }
              ]
            }
        """.trimIndent()
        val (_, phrases) = service.parseChunkJson(chunk1Json, 25_000L, 20_000L, 45_000L)
        val overlay = DynamicCaptionBitmapOverlay(
            phrases = phrases,
            style = CaptionStyleConfig(preset = CaptionStylePreset.NEON_REELS),
            typeface = Typeface.DEFAULT_BOLD
        )

        overlay.configure(Size(1080, 1920))

        // Silent gap at 26s
        val emptyBitmap = overlay.getBitmap(26_000_000L)
        assertEquals(1080, emptyBitmap.width)
        assertEquals(1920, emptyBitmap.height)

        // Active speech at 32.5s and 33.2s
        val activeBitmap1 = overlay.getBitmap(32_500_000L)
        val activeBitmap2 = overlay.getBitmap(33_200_000L)
        assertEquals(1080, activeBitmap1.width)
        assertEquals(1920, activeBitmap1.height)
        assertEquals(1080, activeBitmap2.width)
        assertEquals(1920, activeBitmap2.height)

        // Back to silent gap at 40s — size must stay identical so OpenGL texture never breaks
        val trailingEmpty = overlay.getBitmap(40_000_000L)
        assertEquals(1080, trailingEmpty.width)
        assertEquals(1920, trailingEmpty.height)

        // 4K video size (2160x3840) downscales cleanly to 1080x1920 and stays identical on silent vs active frames
        overlay.configure(Size(2160, 3840))
        val empty4k = overlay.getBitmap(26_000_000L)
        val active4k = overlay.getBitmap(33_200_000L)
        assertEquals(1080, empty4k.width)
        assertEquals(1920, empty4k.height)
        assertEquals(empty4k.width, active4k.width)
        assertEquals(empty4k.height, active4k.height)

        overlay.release()

        // Confirm CaptionRenderer lookup accuracy beyond 30s
        val activePhrase = CaptionRenderer.findActivePhrase(phrases, 32_500L)
        assertNotNull(activePhrase)
        assertEquals(0, CaptionRenderer.findActiveWordIndex(activePhrase!!, 32_500L))
        assertEquals(1, CaptionRenderer.findActiveWordIndex(activePhrase, 33_500L))
    }
}
