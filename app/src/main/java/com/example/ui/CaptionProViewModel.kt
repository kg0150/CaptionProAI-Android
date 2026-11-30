package com.example.ui

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.example.ai.CaptionTranscriptionService
import com.example.data.StylePreferencesRepository
import com.example.media.AudioChunk
import com.example.media.AudioExtractor
import com.example.media.ExporterEvent
import com.example.media.VideoExporter
import com.example.model.CaptionPhrase
import com.example.model.CaptionStyleConfig
import com.example.model.CaptionStylePreset
import com.example.model.CaptionWord
import com.example.model.ExportState
import com.example.model.LastExportedVideo
import com.example.model.SpeechLanguageOption
import com.example.model.TranscriptionState
import com.example.model.VideoMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

@UnstableApi
class CaptionProViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "CaptionProViewModel"
    }

    private val styleRepo = StylePreferencesRepository(application)
    private val transcriptionService = CaptionTranscriptionService()
    private val videoExporter = VideoExporter(application)

    private val _selectedVideo = MutableStateFlow<VideoMetadata?>(null)
    val selectedVideo: StateFlow<VideoMetadata?> = _selectedVideo.asStateFlow()

    private val _videoLoadError = MutableStateFlow<String?>(null)
    val videoLoadError: StateFlow<String?> = _videoLoadError.asStateFlow()

    private val _selectedLanguage = MutableStateFlow(SpeechLanguageOption.AUTO)
    val selectedLanguage: StateFlow<SpeechLanguageOption> = _selectedLanguage.asStateFlow()

    private val _transcriptionState = MutableStateFlow<TranscriptionState>(TranscriptionState.Idle)
    val transcriptionState: StateFlow<TranscriptionState> = _transcriptionState.asStateFlow()

    private val _phrases = MutableStateFlow<List<CaptionPhrase>>(emptyList())
    val phrases: StateFlow<List<CaptionPhrase>> = _phrases.asStateFlow()

    private val _detectedLanguage = MutableStateFlow("")
    val detectedLanguage: StateFlow<String> = _detectedLanguage.asStateFlow()

    val styleConfig: StateFlow<CaptionStyleConfig> = styleRepo.styleConfigFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = CaptionStyleConfig()
    )

    val lastExportedVideo: StateFlow<LastExportedVideo?> = styleRepo.lastExportedVideoFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    private val _exportState = MutableStateFlow<ExportState>(ExportState.Idle)
    val exportState: StateFlow<ExportState> = _exportState.asStateFlow()

    private var transcriptionJob: Job? = null
    private var exportJob: Job? = null

    fun onVideoSelected(uri: Uri, onReady: () -> Unit) {
        viewModelScope.launch {
            _videoLoadError.value = null
            _transcriptionState.value = TranscriptionState.Idle
            _phrases.value = emptyList()
            _detectedLanguage.value = ""
            _exportState.value = ExportState.Idle

            try {
                val metadata = AudioExtractor.readVideoMetadata(getApplication(), uri)
                _selectedVideo.value = metadata
                onReady()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to read video metadata", e)
                _videoLoadError.value = e.localizedMessage ?: "Unable to open this video format."
            }
        }
    }

    fun selectLanguage(option: SpeechLanguageOption) {
        _selectedLanguage.value = option
    }

    fun clearVideoLoadError() {
        _videoLoadError.value = null
    }

    fun clearTranscriptionError() {
        if (_transcriptionState.value is TranscriptionState.Error) {
            _transcriptionState.value = TranscriptionState.Idle
        }
    }

    fun cancelTranscription() {
        transcriptionJob?.cancel()
        transcriptionJob = null
        _transcriptionState.value = TranscriptionState.Idle
    }

    fun generateCaptions(onComplete: () -> Unit) {
        val video = _selectedVideo.value ?: return
        if (!video.hasAudio) {
            _transcriptionState.value = TranscriptionState.Error(
                "This video has no audio track. Please choose a video with spoken speech."
            )
            return
        }

        transcriptionJob?.cancel()
        transcriptionJob = viewModelScope.launch {
            var tempChunks: List<AudioChunk> = emptyList()
            try {
                _transcriptionState.value = TranscriptionState.Processing(
                    progress = 0.05f,
                    stageMessage = "Extracting speech audio track..."
                )

                tempChunks = AudioExtractor.extractAudioChunks(
                    context = getApplication(),
                    uri = video.uri,
                    totalDurationMs = video.durationMs,
                    onProgress = { extractFraction ->
                        _transcriptionState.value = TranscriptionState.Processing(
                            progress = 0.05f + extractFraction * 0.25f,
                            stageMessage = "Preparing audio (${(extractFraction * 100).toInt()}%)..."
                        )
                    }
                )

                _transcriptionState.value = TranscriptionState.Processing(
                    progress = 0.35f,
                    stageMessage = "AI detecting speech & syncing words..."
                )

                val result = transcriptionService.transcribeChunks(
                    chunks = tempChunks,
                    totalVideoDurationMs = video.durationMs.coerceAtLeast(1000L),
                    languageOption = _selectedLanguage.value,
                    onChunkProgress = { aiFraction ->
                        _transcriptionState.value = TranscriptionState.Processing(
                            progress = 0.35f + aiFraction * 0.62f,
                            stageMessage = "Synchronizing captions (${(aiFraction * 100).toInt()}%)..."
                        )
                    }
                )

                _phrases.value = result.phrases
                _detectedLanguage.value = result.detectedLanguage
                _transcriptionState.value = TranscriptionState.Success(
                    detectedLanguage = result.detectedLanguage,
                    phrases = result.phrases
                )
                onComplete()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Caption generation failed", e)
                _transcriptionState.value = TranscriptionState.Error(
                    e.localizedMessage ?: "Failed to generate captions. Please try again."
                )
            } finally {
                tempChunks.firstOrNull()?.file?.parentFile?.deleteRecursively()
            }
        }
    }

    fun applyPreset(preset: CaptionStylePreset) {
        updateStyle { current ->
            when (preset) {
                CaptionStylePreset.NEON_REELS -> current.copy(
                    preset = preset,
                    mainColorArgb = 0xFFFFFFFFL,
                    highlightColorArgb = 0xFF00F0FFL,
                    secondaryHighlightArgb = 0xFF22FF66L,
                    glowIntensity = 0.85f,
                    isItalic = true,
                    showAccentBar = true
                )
                CaptionStylePreset.PODCAST_PUNCH -> current.copy(
                    preset = preset,
                    mainColorArgb = 0xFFFFFFFFL,
                    highlightColorArgb = 0xFF22FF66L,
                    secondaryHighlightArgb = 0xFF00F0FFL,
                    glowIntensity = 0.75f,
                    isItalic = false,
                    showAccentBar = true
                )
                CaptionStylePreset.CYBER_PILL -> current.copy(
                    preset = preset,
                    mainColorArgb = 0xFFF6F8FFL,
                    highlightColorArgb = 0xFF00F0FFL,
                    secondaryHighlightArgb = 0xFF22FF66L,
                    glowIntensity = 0.55f,
                    isItalic = false,
                    showAccentBar = false
                )
                CaptionStylePreset.CINEMA_GOLD -> current.copy(
                    preset = preset,
                    mainColorArgb = 0xFFFFFFFFL,
                    highlightColorArgb = 0xFFFFE600L,
                    secondaryHighlightArgb = 0xFFFF9E00L,
                    glowIntensity = 0.70f,
                    isItalic = true,
                    showAccentBar = true
                )
                CaptionStylePreset.MINIMAL_CLEAN -> current.copy(
                    preset = preset,
                    mainColorArgb = 0xFFFFFFFFL,
                    highlightColorArgb = 0xFF00F0FFL,
                    secondaryHighlightArgb = 0xFF22FF66L,
                    glowIntensity = 0.0f,
                    isItalic = false,
                    showAccentBar = false
                )
            }
        }
    }

    fun updateStyle(transform: (CaptionStyleConfig) -> CaptionStyleConfig) {
        val updated = transform(styleConfig.value)
        viewModelScope.launch {
            styleRepo.saveStyleConfig(updated)
        }
    }

    fun updatePhrase(
        phraseId: String,
        newText: String,
        emphasisMask: List<Boolean>,
        startMs: Long,
        endMs: Long
    ) {
        val tokens = newText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return

        val safeStart = startMs.coerceAtLeast(0L)
        val safeEnd = endMs.coerceAtLeast(safeStart + 200L)
        val span = safeEnd - safeStart
        val perWord = (span / tokens.size).coerceAtLeast(60L)

        val rebuiltWords = tokens.mapIndexed { idx, token ->
            val wStart = safeStart + idx * perWord
            val wEnd = if (idx == tokens.lastIndex) safeEnd else (wStart + perWord).coerceAtMost(safeEnd)
            CaptionWord(
                id = UUID.randomUUID().toString(),
                text = token,
                startMs = wStart,
                endMs = wEnd,
                isEmphasis = emphasisMask.getOrElse(idx) { false }
            )
        }

        _phrases.update { list ->
            list.map { phrase ->
                if (phrase.id == phraseId) {
                    phrase.copy(startMs = safeStart, endMs = safeEnd, words = rebuiltWords)
                } else {
                    phrase
                }
            }.sortedBy { it.startMs }
        }
    }

    fun deletePhrase(phraseId: String) {
        _phrases.update { list -> list.filterNot { it.id == phraseId } }
    }

    fun startExport() {
        val video = _selectedVideo.value ?: return
        val currentPhrases = _phrases.value
        val currentStyle = styleConfig.value

        exportJob?.cancel()
        exportJob = viewModelScope.launch {
            _exportState.value = ExportState.Exporting(0.01f, "Starting export pipeline...")
            videoExporter.exportVideo(
                sourceUri = video.uri,
                phrases = currentPhrases,
                style = currentStyle
            ).collect { event ->
                when (event) {
                    is ExporterEvent.Progress -> {
                        _exportState.value = ExportState.Exporting(event.progress, event.message)
                    }
                    is ExporterEvent.Completed -> {
                        styleRepo.saveLastExportedVideo(event.uri.toString(), event.fileName)
                        _exportState.value = ExportState.Completed(
                            outputUri = event.uri,
                            fileName = event.fileName,
                            fileSizeBytes = event.sizeBytes
                        )
                    }
                    is ExporterEvent.Failed -> {
                        _exportState.value = ExportState.Error(event.error)
                    }
                }
            }
        }
    }

    fun cancelExport() {
        videoExporter.cancelExport()
        exportJob?.cancel()
        exportJob = null
        _exportState.value = ExportState.Idle
    }

    fun dismissExportDialog() {
        if (_exportState.value !is ExportState.Exporting) {
            _exportState.value = ExportState.Idle
        }
    }

    override fun onCleared() {
        super.onCleared()
        transcriptionJob?.cancel()
        exportJob?.cancel()
    }
}
