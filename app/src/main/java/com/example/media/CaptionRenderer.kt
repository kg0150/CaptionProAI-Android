package com.example.media

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.example.model.CaptionPhrase
import com.example.model.CaptionStyleConfig
import com.example.model.CaptionStylePreset
import com.example.model.CaptionWord
import kotlin.math.min

object CaptionRenderer {

    private data class WordVisual(
        val word: CaptionWord,
        val displayText: String,
        val colorInt: Int,
        val isActive: Boolean,
        val isHighlighted: Boolean,
        val widthPx: Float
    )

    fun findActivePhrase(phrases: List<CaptionPhrase>, currentMs: Long): CaptionPhrase? {
        if (phrases.isEmpty()) return null
        // Binary search for fast frame-rate lookup
        var low = 0
        var high = phrases.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val phrase = phrases[mid]
            when {
                currentMs < phrase.startMs -> high = mid - 1
                currentMs > phrase.endMs -> low = mid + 1
                else -> return phrase
            }
        }
        return null
    }

    fun findActiveWordIndex(phrase: CaptionPhrase, currentMs: Long): Int {
        for (i in phrase.words.indices) {
            val w = phrase.words[i]
            if (currentMs in w.startMs..w.endMs) return i
        }
        // Fallback to closest preceding word inside phrase
        for (i in phrase.words.indices.reversed()) {
            if (currentMs >= phrase.words[i].startMs) return i
        }
        return 0
    }

    fun drawCaption(
        canvas: Canvas,
        canvasWidth: Int,
        canvasHeight: Int,
        currentMs: Long,
        phrases: List<CaptionPhrase>,
        style: CaptionStyleConfig,
        baseTypeface: Typeface
    ) {
        val phrase = findActivePhrase(phrases, currentMs) ?: return
        drawPhrase(
            canvas = canvas,
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
            phrase = phrase,
            activeWordIndex = findActiveWordIndex(phrase, currentMs),
            config = style,
            baseTypeface = baseTypeface
        )
    }

    fun drawPhrase(
        canvas: Canvas,
        canvasWidth: Int,
        canvasHeight: Int,
        phrase: CaptionPhrase,
        activeWordIndex: Int,
        config: CaptionStyleConfig,
        baseTypeface: Typeface
    ) {
        if (canvasWidth <= 0 || canvasHeight <= 0 || phrase.words.isEmpty()) return

        val referenceDimension = min(canvasWidth, canvasHeight).toFloat()
        val scale = (referenceDimension / 390f).coerceAtLeast(0.5f)
        val baseTextSizePx = config.fontSizeSp * scale
        val maxLineWidth = canvasWidth * 0.86f

        val typefaceStyle = when {
            config.isItalic -> Typeface.BOLD_ITALIC
            else -> Typeface.BOLD
        }
        val effectiveTypeface = Typeface.create(baseTypeface, typefaceStyle)

        val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = effectiveTypeface
            textSize = baseTextSizePx
        }

        val spaceWidth = measurePaint.measureText(" ")
        val mainColor = config.mainColorArgb.toInt()
        val primaryHighlight = config.highlightColorArgb.toInt()
        val secondaryHighlight = config.secondaryHighlightArgb.toInt()

        var emphasisCounter = 0
        val visuals = phrase.words.mapIndexed { idx, word ->
            val display = if (config.isUppercase) word.text.uppercase() else word.text
            val isActive = idx == activeWordIndex
            val isEmphasized = word.isEmphasis
            val color = when {
                config.preset == CaptionStylePreset.CINEMA_GOLD && (isEmphasized || isActive) -> 0xFFFFE600.toInt()
                isActive && config.preset == CaptionStylePreset.PODCAST_PUNCH -> secondaryHighlight
                isEmphasized -> {
                    emphasisCounter++
                    if (emphasisCounter % 2 == 1) primaryHighlight else secondaryHighlight
                }
                isActive -> primaryHighlight
                else -> mainColor
            }
            val popScale = if (isActive && (config.preset == CaptionStylePreset.PODCAST_PUNCH || config.preset == CaptionStylePreset.NEON_REELS)) {
                1.07f
            } else {
                1.0f
            }
            measurePaint.textSize = baseTextSizePx * popScale
            val widthPx = measurePaint.measureText(display)
            WordVisual(
                word = word,
                displayText = display,
                colorInt = color,
                isActive = isActive,
                isHighlighted = isActive || isEmphasized,
                widthPx = widthPx
            )
        }

        val lines = wrapWordsIntoLines(visuals, spaceWidth, maxLineWidth)
        if (lines.isEmpty()) return

        val lineHeightPx = baseTextSizePx * 1.24f
        val totalTextHeight = lines.size * lineHeightPx
        val centerY = (canvasHeight * config.verticalPosition)
            .coerceIn(totalTextHeight * 0.6f + 16f * scale, canvasHeight - totalTextHeight * 0.6f - 20f * scale)
        val topY = centerY - totalTextHeight / 2f

        // Compute bounding box for Cyber Pill background if needed
        val maxRenderedLineWidth = lines.maxOf { line ->
            line.sumOf { it.widthPx.toDouble() }.toFloat() + spaceWidth * (line.size - 1).coerceAtLeast(0)
        }

        if (config.preset == CaptionStylePreset.CYBER_PILL) {
            val padX = 20f * scale
            val padY = 12f * scale
            val rect = RectF(
                (canvasWidth - maxRenderedLineWidth) / 2f - padX,
                topY - padY,
                (canvasWidth + maxRenderedLineWidth) / 2f + padX,
                topY + totalTextHeight + padY
            )
            val corner = 18f * scale
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(205, 10, 14, 26)
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(rect, corner, corner, bgPaint)

            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.2f * scale
                shader = LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    primaryHighlight, secondaryHighlight,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRoundRect(rect, corner, corner, borderPaint)
        }

        val isRtlPhrase = containsRtlCharacters(phrase.fullText)

        lines.forEachIndexed { lineIdx, lineWords ->
            val orderedWords = if (isRtlPhrase) lineWords.reversed() else lineWords
            val lineWidth = orderedWords.sumOf { it.widthPx.toDouble() }.toFloat() +
                spaceWidth * (orderedWords.size - 1).coerceAtLeast(0)

            var cursorX = (canvasWidth - lineWidth) / 2f
            val baselineY = topY + (lineIdx + 0.82f) * lineHeightPx

            orderedWords.forEachIndexed { wIdx, visual ->
                val popScale = if (visual.isActive && (config.preset == CaptionStylePreset.PODCAST_PUNCH || config.preset == CaptionStylePreset.NEON_REELS)) {
                    1.07f
                } else {
                    1.0f
                }
                val textSize = baseTextSizePx * popScale

                // 1. Optional glowing aura (reference image neon glow!)
                if (config.preset != CaptionStylePreset.MINIMAL_CLEAN && config.glowIntensity > 0.05f) {
                    val glowRadius = (12f * scale * config.glowIntensity).coerceAtLeast(1f)
                    val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        typeface = effectiveTypeface
                        this.textSize = textSize
                        color = if (visual.isHighlighted) visual.colorInt else Color.argb(140, 0, 240, 255)
                        alpha = if (visual.isHighlighted) {
                            (185 * config.glowIntensity).toInt().coerceIn(20, 220)
                        } else {
                            (85 * config.glowIntensity).toInt().coerceIn(10, 120)
                        }
                        maskFilter = BlurMaskFilter(glowRadius, BlurMaskFilter.Blur.OUTER)
                    }
                    canvas.drawText(visual.displayText, cursorX, baselineY, glowPaint)
                }

                // 2. Crisp dark drop shadow + dark outline stroke for readability over any video background
                val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = effectiveTypeface
                    this.textSize = textSize
                    style = Paint.Style.STROKE
                    strokeJoin = Paint.Join.ROUND
                    strokeCap = Paint.Cap.ROUND
                    strokeWidth = 4.6f * scale
                    color = Color.argb(235, 6, 8, 14)
                    setShadowLayer(6f * scale, 0f, 3f * scale, Color.argb(200, 0, 0, 0))
                }
                canvas.drawText(visual.displayText, cursorX, baselineY, strokePaint)

                // 3. Crisp filled foreground text
                val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = effectiveTypeface
                    this.textSize = textSize
                    style = Paint.Style.FILL
                    color = visual.colorInt
                }
                canvas.drawText(visual.displayText, cursorX, baselineY, fillPaint)

                cursorX += visual.widthPx
                if (wIdx < orderedWords.lastIndex) {
                    cursorX += spaceWidth
                }
            }
        }

        // 4. Signature glowing curved underline swoosh (from the uploaded reference image!)
        if (config.showAccentBar && config.preset != CaptionStylePreset.MINIMAL_CLEAN) {
            val barWidth = (maxRenderedLineWidth * 0.68f).coerceIn(80f * scale, canvasWidth * 0.62f)
            val barY = topY + totalTextHeight + 8f * scale
            val startX = (canvasWidth - barWidth) / 2f
            val endX = startX + barWidth

            val accentColor = if (config.preset == CaptionStylePreset.CINEMA_GOLD) {
                0xFFFFE600.toInt()
            } else {
                primaryHighlight
            }

            val path = Path().apply {
                moveTo(startX, barY + 2f * scale)
                quadTo(canvasWidth / 2f, barY - 3.5f * scale, endX, barY + 1.5f * scale)
            }

            if (config.glowIntensity > 0.05f) {
                val glowBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeWidth = 6f * scale
                    color = accentColor
                    alpha = (150 * config.glowIntensity).toInt().coerceIn(20, 180)
                    maskFilter = BlurMaskFilter(8f * scale, BlurMaskFilter.Blur.NORMAL)
                }
                canvas.drawPath(path, glowBarPaint)
            }

            val swooshPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeWidth = 3.2f * scale
                shader = LinearGradient(
                    startX, barY, endX, barY,
                    accentColor, secondaryHighlight,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawPath(path, swooshPaint)
        }
    }

    private fun wrapWordsIntoLines(
        words: List<WordVisual>,
        spaceWidth: Float,
        maxLineWidth: Float
    ): List<List<WordVisual>> {
        val lines = mutableListOf<MutableList<WordVisual>>()
        var currentLine = mutableListOf<WordVisual>()
        var currentWidth = 0f

        for (word in words) {
            val neededWidth = if (currentLine.isEmpty()) word.widthPx else currentWidth + spaceWidth + word.widthPx
            if (currentLine.isNotEmpty() && neededWidth > maxLineWidth) {
                lines.add(currentLine)
                currentLine = mutableListOf(word)
                currentWidth = word.widthPx
            } else {
                currentLine.add(word)
                currentWidth = neededWidth
            }
        }
        if (currentLine.isNotEmpty()) {
            lines.add(currentLine)
        }
        return lines
    }

    private fun containsRtlCharacters(text: String): Boolean {
        for (ch in text) {
            val dir = Character.getDirectionality(ch)
            if (dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
                dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
            ) {
                return true
            }
        }
        return false
    }
}
