package com.example.ai

import android.util.Log
import com.example.media.AudioChunk
import com.example.model.CaptionPhrase
import com.example.model.CaptionWord
import com.example.model.SpeechLanguageOption
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.UUID
import kotlin.coroutines.coroutineContext

data class TranscriptionResult(
    val detectedLanguage: String,
    val phrases: List<CaptionPhrase>
)

class CaptionTranscriptionService {

    companion object {
        private const val TAG = "CaptionTranscription"
        private const val MODEL_NAME = "gemini-3.8-flash"
        private const val AI_TIMEOUT_MS = 60_000L
    }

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
                temperature = 0.2f
            }
        )
    }

    suspend fun transcribeChunks(
        chunks: List<AudioChunk>,
        totalVideoDurationMs: Long,
        languageOption: SpeechLanguageOption,
        onChunkProgress: (Float) -> Unit
    ): TranscriptionResult = withContext(Dispatchers.IO) {
        val allPhrases = mutableListOf<CaptionPhrase>()
        var primaryLanguage = ""

        chunks.forEachIndexed { index, chunk ->
            coroutineContext.ensureActive()
            val audioBytes = chunk.file.readBytes()
            val prompt = buildPrompt(chunk.durationMs, languageOption)

            val response = try {
                withTimeout(AI_TIMEOUT_MS) {
                    model.generateContent(
                        content {
                            inlineData(audioBytes, chunk.mimeType)
                            text(prompt)
                        }
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Transcription timed out on chunk $index", e)
                throw IllegalStateException(
                    "AI transcription timed out after 60 seconds. Please try a shorter clip or retry."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Firebase AI transcription failed", e)
                throw IllegalStateException(
                    e.localizedMessage ?: "Speech recognition request failed. Check internet connection."
                )
            }

            val jsonText = response.text
                ?: throw IllegalStateException("AI returned an empty transcription response.")

            val parsed = parseChunkJson(
                jsonText = jsonText,
                offsetMs = chunk.startMs,
                chunkDurationMs = chunk.durationMs,
                maxVideoMs = totalVideoDurationMs
            )

            if (primaryLanguage.isBlank() && parsed.first.isNotBlank()) {
                primaryLanguage = parsed.first
            }
            allPhrases.addAll(parsed.second)
            onChunkProgress((index + 1).toFloat() / chunks.size.toFloat())
        }

        if (allPhrases.isEmpty()) {
            throw IllegalStateException(
                "No spoken words were detected in this video's audio."
            )
        }

        val normalized = normalizePhrases(allPhrases, totalVideoDurationMs)
        TranscriptionResult(
            detectedLanguage = primaryLanguage.ifBlank { languageOption.displayName },
            phrases = normalized
        )
    }

    private fun buildPrompt(chunkDurationMs: Long, languageOption: SpeechLanguageOption): String {
        return """
            You are an expert multilingual speech-to-caption timing engine for short-form Reels and Podcast videos.
            Listen carefully to the attached audio clip (total duration: $chunkDurationMs ms).

            Language Instruction:
            ${languageOption.promptInstruction}

            Timing & Formatting Rules:
            1. Transcribe ONLY actual spoken speech accurately. Do not invent dialogue during silence or background music.
            2. Break speech into short, punchy caption phrases of 2 to 5 words each (never long paragraphs).
            3. Provide accurate millisecond timestamps (startMs, endMs) for every phrase AND every individual word matching the speaker's exact voice cadence.
            4. All timestamps must fall within 0 to $chunkDurationMs ms.
            5. Mark 1 to 2 meaningful/impactful keywords per phrase with "emphasis": true so they highlight in bright cyan or neon green.
            6. Preserve the original spoken language accurately (support Urdu, Hindi, and English seamlessly).
        """.trimIndent()
    }

    private fun parseChunkJson(
        jsonText: String,
        offsetMs: Long,
        chunkDurationMs: Long,
        maxVideoMs: Long
    ): Pair<String, List<CaptionPhrase>> {
        val root = JSONObject(jsonText)
        val detectedLang = root.optString("detectedLanguage", "")
        val phrasesArray = root.optJSONArray("phrases") ?: return detectedLang to emptyList()
        val parsedPhrases = mutableListOf<CaptionPhrase>()

        for (i in 0 until phrasesArray.length()) {
            val pObj = phrasesArray.optJSONObject(i) ?: continue
            val rawStart = pObj.optLong("startMs", 0L).coerceIn(0L, chunkDurationMs)
            val rawEnd = pObj.optLong("endMs", rawStart + 600L)
                .coerceIn(rawStart + 150L, chunkDurationMs.coerceAtLeast(rawStart + 150L))

            val wordsArray = pObj.optJSONArray("words") ?: continue
            val words = mutableListOf<CaptionWord>()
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
                words.add(
                    CaptionWord(
                        id = UUID.randomUUID().toString(),
                        text = wordText,
                        startMs = absStart,
                        endMs = absEnd,
                        isEmphasis = emphasis
                    )
                )
            }

            if (words.isNotEmpty()) {
                val phraseStart = words.first().startMs
                val phraseEnd = maxOf(words.last().endMs, offsetMs + rawEnd)
                    .coerceAtMost(maxVideoMs.coerceAtLeast(phraseStart + 150L))
                parsedPhrases.add(
                    CaptionPhrase(
                        id = UUID.randomUUID().toString(),
                        startMs = phraseStart,
                        endMs = phraseEnd,
                        words = words
                    )
                )
            }
        }
        return detectedLang to parsedPhrases
    }

    private fun normalizePhrases(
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
