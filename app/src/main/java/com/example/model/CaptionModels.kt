package com.example.model

import android.net.Uri
import androidx.annotation.FontRes
import com.example.R

data class CaptionWord(
    val id: String,
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val isEmphasis: Boolean = false
)

data class CaptionPhrase(
    val id: String,
    val startMs: Long,
    val endMs: Long,
    val words: List<CaptionWord>
) {
    val fullText: String
        get() = words.joinToString(" ") { it.text }
}

enum class CaptionStylePreset(
    val displayName: String,
    val subtitle: String
) {
    NEON_REELS("Neon Reels", "Glowing cyan & green reels look"),
    PODCAST_PUNCH("Podcast Punch", "Bold active-word pop"),
    CYBER_PILL("Cyber Pill", "Dark glass pill with neon frame"),
    CINEMA_GOLD("Cinema Gold", "Dramatic gold & white quotes"),
    MINIMAL_CLEAN("Minimal Clean", "Crisp shadow without glow")
}

enum class CaptionFontOption(
    val displayName: String,
    @FontRes val fontRes: Int
) {
    MONTSERRAT("Montserrat", R.font.montserrat),
    POPPINS("Poppins", R.font.poppins),
    OSWALD("Oswald", R.font.oswald),
    PLUS_JAKARTA_SANS("Jakarta", R.font.plus_jakarta_sans)
}

enum class SpeechLanguageOption(
    val displayName: String,
    val hintTag: String,
    val promptInstruction: String
) {
    AUTO(
        displayName = "Auto Detect",
        hintTag = "Original Language",
        promptInstruction = "Automatically detect the spoken language (Urdu, Hindi, English, or mixed Hinglish/Roman Urdu) and transcribe strictly in the original spoken language without translating."
    ),
    ENGLISH(
        displayName = "English",
        hintTag = "English",
        promptInstruction = "The speaker is speaking English. Transcribe accurately in English."
    ),
    HINDI(
        displayName = "Hindi (हिन्दी)",
        hintTag = "Devanagari",
        promptInstruction = "The speaker is speaking Hindi. Preserve Hindi accurately in Devanagari script (हिन्दी)."
    ),
    URDU(
        displayName = "Urdu (اردو)",
        hintTag = "Urdu Script",
        promptInstruction = "The speaker is speaking Urdu. Preserve Urdu accurately in Urdu Arabic script (اردو)."
    ),
    ROMAN_URDU_HINDI(
        displayName = "Hinglish / Roman Urdu",
        hintTag = "Reels Style",
        promptInstruction = "The speaker is speaking Urdu, Hindi, or Hinglish. Transcribe the spoken words phonetically in clean, natural Roman Urdu / Hinglish script (e.g., 'Zindagi Mein Kabhi Haar Mat Maanna', 'Mehnat Hi Safalta Ki Chabi Hai'), preserving the original spoken words without translating to English."
    )
}

data class CaptionStyleConfig(
    val preset: CaptionStylePreset = CaptionStylePreset.NEON_REELS,
    val fontOption: CaptionFontOption = CaptionFontOption.MONTSERRAT,
    val mainColorArgb: Long = 0xFFFFFFFFL,
    val highlightColorArgb: Long = 0xFF00F0FFL,
    val secondaryHighlightArgb: Long = 0xFF22FF66L,
    val fontSizeSp: Float = 28f,
    val verticalPosition: Float = 0.72f,
    val glowIntensity: Float = 0.85f,
    val isItalic: Boolean = true,
    val isUppercase: Boolean = false,
    val showAccentBar: Boolean = true
)

data class VideoMetadata(
    val uri: Uri,
    val displayName: String,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    val fileSizeBytes: Long,
    val hasAudio: Boolean
) {
    val displayWidth: Int
        get() = if (rotationDegrees == 90 || rotationDegrees == 270) height else width

    val displayHeight: Int
        get() = if (rotationDegrees == 90 || rotationDegrees == 270) width else height

    val aspectRatio: Float
        get() {
            val w = displayWidth.coerceAtLeast(1)
            val h = displayHeight.coerceAtLeast(1)
            return w.toFloat() / h.toFloat()
        }
}

sealed interface TranscriptionState {
    data object Idle : TranscriptionState
    data class Processing(
        val progress: Float,
        val stageMessage: String
    ) : TranscriptionState

    data class Success(
        val detectedLanguage: String,
        val phrases: List<CaptionPhrase>
    ) : TranscriptionState

    data class Error(val message: String) : TranscriptionState
}

sealed interface ExportState {
    data object Idle : ExportState
    data class Exporting(
        val progress: Float,
        val stageMessage: String
    ) : ExportState

    data class Completed(
        val outputUri: Uri,
        val fileName: String,
        val fileSizeBytes: Long
    ) : ExportState

    data class Error(val message: String) : ExportState
}

data class LastExportedVideo(
    val uriString: String,
    val fileName: String
)
