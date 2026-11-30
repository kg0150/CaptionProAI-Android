package com.example.ui.components

import android.graphics.Typeface
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.example.media.CaptionRenderer
import com.example.model.CaptionPhrase
import com.example.model.CaptionStyleConfig
import com.example.model.CaptionStylePreset
import com.example.model.CaptionWord
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.StudioBorderSubtle
import com.example.ui.theme.StudioCardSurface
import com.example.ui.theme.StudioDeepSlate
import kotlinx.coroutines.delay

@Composable
fun CaptionStyleShowcaseCard(
    style: CaptionStyleConfig,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val typeface = remember(style.fontOption) {
        ResourcesCompat.getFont(context, style.fontOption.fontRes) ?: Typeface.DEFAULT_BOLD
    }

    val showcasePhrases = remember {
        listOf(
            CaptionPhrase(
                id = "demo_1",
                startMs = 0L,
                endMs = 2400L,
                words = listOf(
                    CaptionWord("w1", "Zindagi", 0L, 600L, false),
                    CaptionWord("w2", "Mein", 600L, 1100L, true),
                    CaptionWord("w3", "Kabhi", 1100L, 1600L, false),
                    CaptionWord("w4", "Haar Mat Maanna...", 1600L, 2400L, true)
                )
            ),
            CaptionPhrase(
                id = "demo_2",
                startMs = 2400L,
                endMs = 4800L,
                words = listOf(
                    CaptionWord("w5", "Dream", 2400L, 3100L, true),
                    CaptionWord("w6", "Bada", 3100L, 3800L, false),
                    CaptionWord("w7", "Dekho...", 3800L, 4800L, true)
                )
            ),
            CaptionPhrase(
                id = "demo_3",
                startMs = 4800L,
                endMs = 7200L,
                words = listOf(
                    CaptionWord("w8", "Mehnat", 4800L, 5400L, true),
                    CaptionWord("w9", "Hi", 5400L, 5800L, false),
                    CaptionWord("w10", "Safalta Ki", 5800L, 6500L, false),
                    CaptionWord("w11", "Chabi Hai", 6500L, 7200L, true)
                )
            )
        )
    }

    val showcaseStyle = remember(style) {
        style.copy(
            preset = CaptionStylePreset.NEON_REELS,
            fontSizeSp = 24f,
            verticalPosition = 0.62f,
            glowIntensity = 0.9f,
            isItalic = true,
            showAccentBar = true
        )
    }

    var simTimeMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(50L)
            simTimeMs = (simTimeMs + 50L) % 7200L
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = StudioCardSurface,
        border = BorderStroke(1.dp, StudioBorderSubtle)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(178.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF14274A),
                            StudioDeepSlate,
                            Color(0xFF070A12)
                        )
                    )
                )
        ) {
            // Subtle studio grid/glow badge
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(NeonEmerald)
                )
                Text(
                    text = "REELS & PODCAST STYLE PREVIEW",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan
                )
            }

            Surface(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp),
                shape = RoundedCornerShape(50),
                color = Color.White.copy(alpha = 0.08f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = NeonEmerald,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "Word-Sync Glow",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }
            }

            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width.toInt()
                val h = size.height.toInt()
                if (w > 0 && h > 0) {
                    drawIntoCanvas { canvas ->
                        CaptionRenderer.drawCaption(
                            canvas = canvas.nativeCanvas,
                            canvasWidth = w,
                            canvasHeight = h,
                            currentMs = simTimeMs,
                            phrases = showcasePhrases,
                            style = showcaseStyle,
                            baseTypeface = typeface
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp)
            ) {
                Text(
                    text = "Tap Upload Video below to auto-caption your own clip",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.58f)
                )
            }
        }
    }
}
