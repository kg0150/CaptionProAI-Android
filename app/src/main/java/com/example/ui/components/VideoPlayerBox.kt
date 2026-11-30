package com.example.ui.components

import android.graphics.Typeface
import android.net.Uri
import android.view.LayoutInflater
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward5
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay5
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.media.CaptionRenderer
import com.example.model.CaptionPhrase
import com.example.model.CaptionStyleConfig
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.StudioCardSurface
import com.example.ui.theme.StudioDeepSlate
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun rememberManagedExoPlayer(videoUri: Uri): ExoPlayer {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val player = remember(videoUri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(videoUri))
            repeatMode = Player.REPEAT_MODE_ONE
            prepare()
        }
    }

    DisposableEffect(player, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                player.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            player.release()
        }
    }
    return player
}

@Composable
fun VideoPreviewWithCaptions(
    player: ExoPlayer,
    aspectRatio: Float,
    durationMs: Long,
    phrases: List<CaptionPhrase>,
    style: CaptionStyleConfig?,
    externalPositionRequestMs: Long? = null,
    onExternalPositionConsumed: () -> Unit = {},
    onPositionChanged: (Long) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var isPlaying by remember(player) { mutableStateOf(player.isPlaying) }
    var currentPosMs by remember(player) { mutableLongStateOf(0L) }
    var effectiveDurationMs by remember(player, durationMs) {
        mutableLongStateOf(durationMs.coerceAtLeast(1000L))
    }

    val typeface = remember(style?.fontOption) {
        style?.let { ResourcesCompat.getFont(context, it.fontOption.fontRes) } ?: Typeface.DEFAULT_BOLD
    }

    LaunchedEffect(externalPositionRequestMs) {
        if (externalPositionRequestMs != null) {
            player.seekTo(externalPositionRequestMs)
            currentPosMs = externalPositionRequestMs
            onPositionChanged(externalPositionRequestMs)
            onExternalPositionConsumed()
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (player.duration > 0) {
                    effectiveDurationMs = player.duration
                }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    // 30fps+ smooth sync loop for real-time word-by-word caption animation
    LaunchedEffect(player, isPlaying) {
        while (true) {
            val pos = player.currentPosition.coerceAtLeast(0L)
            if (pos != currentPosMs) {
                currentPosMs = pos
                onPositionChanged(pos)
            }
            if (player.duration > 0 && player.duration != effectiveDurationMs) {
                effectiveDurationMs = player.duration
            }
            delay(if (isPlaying) 32L else 120L)
        }
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .weight(1f, fill = false)
                .aspectRatio(aspectRatio.coerceIn(0.45f, 2.2f))
                .clip(RoundedCornerShape(20.dp))
                .background(Color.Black)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    if (player.isPlaying) player.pause() else player.play()
                },
            contentAlignment = Alignment.Center
        ) {
            AndroidView(
                factory = { ctx ->
                    val view = LayoutInflater.from(ctx)
                        .inflate(R.layout.video_texture_player_view, null, false) as PlayerView
                    view.player = player
                    view
                },
                update = { view ->
                    if (view.player !== player) {
                        view.player = player
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            if (style != null && phrases.isNotEmpty()) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width.toInt()
                    val h = size.height.toInt()
                    if (w > 0 && h > 0) {
                        drawIntoCanvas { canvas ->
                            CaptionRenderer.drawCaption(
                                canvas = canvas.nativeCanvas,
                                canvasWidth = w,
                                canvasHeight = h,
                                currentMs = currentPosMs,
                                phrases = phrases,
                                style = style,
                                baseTypeface = typeface
                            )
                        }
                    }
                }
            }

            // Center Play button indicator when paused
            androidx.compose.animation.AnimatedVisibility(
                visible = !isPlaying,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.58f),
                    modifier = Modifier.size(62.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = stringResource(R.string.play_pause_cd),
                            tint = Color.White,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }
            }
        }

        // Compact Scrubber & Transport Controls
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            val total = effectiveDurationMs.coerceAtLeast(1000L)
            Slider(
                value = (currentPosMs.toFloat() / total.toFloat()).coerceIn(0f, 1f),
                onValueChange = { frac ->
                    val seekTarget = (frac * total).toLong()
                    player.seekTo(seekTarget)
                    currentPosMs = seekTarget
                    onPositionChanged(seekTarget)
                },
                colors = SliderDefaults.colors(
                    thumbColor = ElectricCyan,
                    activeTrackColor = ElectricCyan,
                    inactiveTrackColor = StudioCardSurface
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("video_seek_slider")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = formatTimestamp(currentPosMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = ElectricCyan
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = {
                            val target = (player.currentPosition - 5000L).coerceAtLeast(0L)
                            player.seekTo(target)
                            currentPosMs = target
                            onPositionChanged(target)
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("seek_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Replay5,
                            contentDescription = stringResource(R.string.seek_back_cd),
                            tint = Color.White
                        )
                    }

                    Surface(
                        shape = CircleShape,
                        color = StudioDeepSlate,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable {
                                if (player.isPlaying) player.pause() else player.play()
                            }
                            .testTag("play_pause_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = stringResource(R.string.play_pause_cd),
                                tint = ElectricCyan
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            val target = (player.currentPosition + 5000L).coerceAtMost(total)
                            player.seekTo(target)
                            currentPosMs = target
                            onPositionChanged(target)
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("seek_forward_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Forward5,
                            contentDescription = stringResource(R.string.seek_forward_cd),
                            tint = Color.White
                        )
                    }
                }

                Text(
                    text = formatTimestamp(total),
                    style = MaterialTheme.typography.labelMedium,
                    color = TextSecondary
                )
            }
        }
    }
}

fun formatTimestamp(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}

fun formatDetailedTimestamp(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    val tenths = (ms % 1000L) / 100L
    return String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
}
