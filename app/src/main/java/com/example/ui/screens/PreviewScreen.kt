package com.example.ui.screens

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.SpeechLanguageOption
import com.example.model.TranscriptionState
import com.example.model.VideoMetadata
import com.example.ui.components.VideoPreviewWithCaptions
import com.example.ui.components.formatTimestamp
import com.example.ui.components.rememberManagedExoPlayer
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ErrorCrimson
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.StudioBorderSubtle
import com.example.ui.theme.StudioCardSurface
import com.example.ui.theme.StudioDeepSlate
import com.example.ui.theme.StudioObsidian
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun PreviewScreen(
    video: VideoMetadata,
    selectedLanguage: SpeechLanguageOption,
    transcriptionState: TranscriptionState,
    onSelectLanguage: (SpeechLanguageOption) -> Unit,
    onGenerateCaptions: () -> Unit,
    onCancelTranscription: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val player = rememberManagedExoPlayer(video.uri)
    val isProcessing = transcriptionState is TranscriptionState.Processing

    DisposableEffect(view, isProcessing) {
        view.keepScreenOn = isProcessing
        onDispose { view.keepScreenOn = false }
    }

    BackHandler(enabled = true) {
        if (isProcessing) {
            onCancelTranscription()
        }
        onBack()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(StudioObsidian)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    IconButton(
                        onClick = {
                            if (isProcessing) onCancelTranscription()
                            onBack()
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("preview_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back_cd),
                            tint = TextPrimary
                        )
                    }

                    Column(modifier = Modifier.padding(start = 4.dp)) {
                        Text(
                            text = video.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val sizeText = if (video.fileSizeBytes > 0L) {
                            " • ${Formatter.formatShortFileSize(context, video.fileSizeBytes)}"
                        } else {
                            ""
                        }
                        Text(
                            text = "${video.displayWidth}×${video.displayHeight} • ${formatTimestamp(video.durationMs)}$sizeText",
                            style = MaterialTheme.typography.labelMedium,
                            color = TextSecondary
                        )
                    }
                }
            }

            // Video Preview Area
            VideoPreviewWithCaptions(
                player = player,
                aspectRatio = video.aspectRatio,
                durationMs = video.durationMs,
                phrases = emptyList(),
                style = null,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )

            // Language & Script Selection Card
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = StudioDeepSlate,
                border = BorderStroke(1.dp, StudioBorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Spoken Audio Language",
                        style = MaterialTheme.typography.labelLarge,
                        color = TextPrimary,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )

                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(SpeechLanguageOption.entries) { option ->
                            val selected = option == selectedLanguage
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (selected) ElectricCyan.copy(alpha = 0.16f) else StudioCardSurface,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) ElectricCyan else StudioBorderSubtle
                                ),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable(enabled = !isProcessing) { onSelectLanguage(option) }
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = option.displayName,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (selected) ElectricCyan else TextPrimary
                                    )
                                    Text(
                                        text = option.hintTag,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) NeonEmerald else TextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Transcription Progress / Error / Generate Action
            when (transcriptionState) {
                is TranscriptionState.Processing -> {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = StudioCardSurface,
                        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = transcriptionState.stageMessage,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = ElectricCyan,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${(transcriptionState.progress * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = NeonEmerald
                                )
                            }
                            LinearProgressIndicator(
                                progress = { transcriptionState.progress.coerceIn(0f, 1f) },
                                color = ElectricCyan,
                                trackColor = StudioDeepSlate,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(50))
                            )
                            OutlinedButton(
                                onClick = onCancelTranscription,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, StudioBorderSubtle),
                                modifier = Modifier
                                    .align(Alignment.End)
                                    .testTag("cancel_transcription_button")
                            ) {
                                Text("Cancel", color = TextSecondary)
                            }
                        }
                    }
                }

                is TranscriptionState.Error -> {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = ErrorCrimson.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, ErrorCrimson.copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = ErrorCrimson
                                )
                                Text(
                                    text = transcriptionState.message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Button(
                                onClick = {
                                    player.pause()
                                    onGenerateCaptions()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ElectricCyan,
                                    contentColor = StudioObsidian
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("retry_transcription_button")
                            ) {
                                Text(stringResource(R.string.retry_cta))
                            }
                        }
                    }
                }

                else -> {
                    Button(
                        onClick = {
                            player.pause()
                            onGenerateCaptions()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.Transparent,
                            contentColor = StudioObsidian
                        ),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(58.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(ElectricCyan, NeonEmerald)
                                )
                            )
                            .testTag("generate_captions_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            tint = StudioObsidian,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.generate_captions_cta),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                            color = StudioObsidian
                        )
                    }
                }
            }
        }
    }
}
