package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Style
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.model.CaptionFontOption
import com.example.model.CaptionPhrase
import com.example.model.CaptionStyleConfig
import com.example.model.CaptionStylePreset
import com.example.model.ExportState
import com.example.model.VideoMetadata
import com.example.ui.components.ExportProgressDialog
import com.example.ui.components.PhraseEditDialog
import com.example.ui.components.VideoPreviewWithCaptions
import com.example.ui.components.formatDetailedTimestamp
import com.example.ui.components.rememberManagedExoPlayer
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.StudioBorderSubtle
import com.example.ui.theme.StudioCardSurface
import com.example.ui.theme.StudioDeepSlate
import com.example.ui.theme.StudioGold
import com.example.ui.theme.StudioObsidian
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

private val MainColorSwatches = listOf(
    0xFFFFFFFFL to "White",
    0xFFF8F1E3L to "Ivory",
    0xFFD8F9FFL to "Ice",
    0xFFFFF3B0L to "Cream Gold"
)

private val HighlightColorSwatches = listOf(
    0xFF00F0FFL to "Cyan",
    0xFF22FF66L to "Neon Green",
    0xFFFFE600L to "Gold",
    0xFFFF3B6BL to "Coral",
    0xFFE040FBL to "Magenta"
)

@Composable
fun EditorScreen(
    video: VideoMetadata,
    detectedLanguage: String,
    phrases: List<CaptionPhrase>,
    styleConfig: CaptionStyleConfig,
    exportState: ExportState,
    onApplyPreset: (CaptionStylePreset) -> Unit,
    onUpdateStyle: ((CaptionStyleConfig) -> CaptionStyleConfig) -> Unit,
    onUpdatePhrase: (String, String, List<Boolean>, Long, Long) -> Unit,
    onDeletePhrase: (String) -> Unit,
    onStartExport: () -> Unit,
    onCancelExport: () -> Unit,
    onDismissExport: () -> Unit,
    onWatchExport: (Uri) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val player = rememberManagedExoPlayer(video.uri)
    val isExporting = exportState is ExportState.Exporting

    DisposableEffect(view, isExporting) {
        view.keepScreenOn = isExporting
        onDispose { view.keepScreenOn = false }
    }

    var currentPosMs by remember { mutableLongStateOf(0L) }
    var seekRequestMs by remember { mutableStateOf<Long?>(null) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var editingPhrase by remember { mutableStateOf<CaptionPhrase?>(null) }

    val legacyStoragePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { granted ->
            if (granted) {
                onStartExport()
            }
        }
    )

    val triggerExport: () -> Unit = {
        player.pause()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            onStartExport()
        } else {
            val hasPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (hasPerm) {
                onStartExport()
            } else {
                legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
    }

    BackHandler(enabled = exportState !is ExportState.Exporting) {
        onBack()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(StudioObsidian)
            .windowInsetsPadding(WindowInsets.safeDrawing)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Studio Toolbar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("editor_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back_cd),
                            tint = TextPrimary
                        )
                    }
                    Column(modifier = Modifier.padding(start = 2.dp)) {
                        Text(
                            text = "Caption Studio",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            maxLines = 1
                        )
                        if (detectedLanguage.isNotBlank()) {
                            Text(
                                text = "$detectedLanguage • ${phrases.size} phrases",
                                style = MaterialTheme.typography.labelSmall,
                                color = ElectricCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Button(
                    onClick = triggerExport,
                    enabled = phrases.isNotEmpty() && exportState !is ExportState.Exporting,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.Transparent,
                        contentColor = StudioObsidian
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Brush.horizontalGradient(listOf(ElectricCyan, NeonEmerald)))
                        .testTag("export_video_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Download,
                        contentDescription = null,
                        tint = StudioObsidian,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.export_video_cta),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold),
                        color = StudioObsidian
                    )
                }
            }

            // Adaptive Split Layout for Phone vs Tablet/Foldable
            BoxWithConstraints(modifier = Modifier.weight(1f)) {
                val isWide = maxWidth >= 720.dp

                if (isWide) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        VideoPreviewWithCaptions(
                            player = player,
                            aspectRatio = video.aspectRatio,
                            durationMs = video.durationMs,
                            phrases = phrases,
                            style = styleConfig,
                            externalPositionRequestMs = seekRequestMs,
                            onExternalPositionConsumed = { seekRequestMs = null },
                            onPositionChanged = { currentPosMs = it },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )

                        EditorPanel(
                            selectedTab = selectedTab,
                            onSelectTab = { selectedTab = it },
                            styleConfig = styleConfig,
                            phrases = phrases,
                            currentPosMs = currentPosMs,
                            onApplyPreset = onApplyPreset,
                            onUpdateStyle = onUpdateStyle,
                            onSeekTo = { ms ->
                                seekRequestMs = ms
                                player.play()
                            },
                            onEditPhrase = { editingPhrase = it },
                            onDeletePhrase = onDeletePhrase,
                            modifier = Modifier
                                .weight(1.05f)
                                .fillMaxHeight()
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        VideoPreviewWithCaptions(
                            player = player,
                            aspectRatio = video.aspectRatio,
                            durationMs = video.durationMs,
                            phrases = phrases,
                            style = styleConfig,
                            externalPositionRequestMs = seekRequestMs,
                            onExternalPositionConsumed = { seekRequestMs = null },
                            onPositionChanged = { currentPosMs = it },
                            modifier = Modifier
                                .weight(0.45f)
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                        )

                        EditorPanel(
                            selectedTab = selectedTab,
                            onSelectTab = { selectedTab = it },
                            styleConfig = styleConfig,
                            phrases = phrases,
                            currentPosMs = currentPosMs,
                            onApplyPreset = onApplyPreset,
                            onUpdateStyle = onUpdateStyle,
                            onSeekTo = { ms ->
                                seekRequestMs = ms
                                player.play()
                            },
                            onEditPhrase = { editingPhrase = it },
                            onDeletePhrase = onDeletePhrase,
                            modifier = Modifier
                                .weight(0.55f)
                                .fillMaxWidth()
                        )
                    }
                }
            }
        }
    }

    val targetEdit = editingPhrase
    if (targetEdit != null) {
        PhraseEditDialog(
            phrase = targetEdit,
            maxDurationMs = video.durationMs,
            onDismiss = { editingPhrase = null },
            onSave = { newText, emphasisMask, startMs, endMs ->
                onUpdatePhrase(targetEdit.id, newText, emphasisMask, startMs, endMs)
                editingPhrase = null
            }
        )
    }

    ExportProgressDialog(
        exportState = exportState,
        onCancelExport = onCancelExport,
        onDismiss = onDismissExport,
        onWatchExport = onWatchExport
    )
}

@Composable
private fun EditorPanel(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    styleConfig: CaptionStyleConfig,
    phrases: List<CaptionPhrase>,
    currentPosMs: Long,
    onApplyPreset: (CaptionStylePreset) -> Unit,
    onUpdateStyle: ((CaptionStyleConfig) -> CaptionStyleConfig) -> Unit,
    onSeekTo: (Long) -> Unit,
    onEditPhrase: (CaptionPhrase) -> Unit,
    onDeletePhrase: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        color = StudioDeepSlate,
        border = BorderStroke(1.dp, StudioBorderSubtle)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = StudioDeepSlate,
                contentColor = ElectricCyan,
                indicator = { tabPositions ->
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
                        color = ElectricCyan
                    )
                }
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { onSelectTab(0) },
                    icon = { Icon(Icons.Filled.Style, contentDescription = null) },
                    text = { Text("Style") },
                    modifier = Modifier.testTag("tab_style")
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { onSelectTab(1) },
                    icon = { Icon(Icons.Filled.Palette, contentDescription = null) },
                    text = { Text("Colors & Layout") },
                    modifier = Modifier.testTag("tab_colors")
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { onSelectTab(2) },
                    icon = { Icon(Icons.Filled.Subtitles, contentDescription = null) },
                    text = { Text("Captions") },
                    modifier = Modifier.testTag("tab_captions")
                )
            }

            when (selectedTab) {
                0 -> StyleTabContent(
                    styleConfig = styleConfig,
                    onApplyPreset = onApplyPreset,
                    onUpdateStyle = onUpdateStyle
                )
                1 -> ColorsLayoutTabContent(
                    styleConfig = styleConfig,
                    onUpdateStyle = onUpdateStyle
                )
                2 -> CaptionsTabContent(
                    phrases = phrases,
                    currentPosMs = currentPosMs,
                    onSeekTo = onSeekTo,
                    onEditPhrase = onEditPhrase,
                    onDeletePhrase = onDeletePhrase
                )
            }
        }
    }
}

@Composable
private fun StyleTabContent(
    styleConfig: CaptionStyleConfig,
    onApplyPreset: (CaptionStylePreset) -> Unit,
    onUpdateStyle: ((CaptionStyleConfig) -> CaptionStyleConfig) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Caption Presets",
            style = MaterialTheme.typography.titleMedium,
            color = TextPrimary
        )

        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(CaptionStylePreset.entries) { preset ->
                val selected = preset == styleConfig.preset
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (selected) ElectricCyan.copy(alpha = 0.14f) else StudioCardSurface,
                    border = BorderStroke(
                        1.5.dp,
                        if (selected) ElectricCyan else StudioBorderSubtle
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onApplyPreset(preset) }
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = preset.displayName,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) ElectricCyan else TextPrimary
                        )
                        Text(
                            text = preset.subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                }
            }
        }

        Text(
            text = "Typography",
            style = MaterialTheme.typography.titleMedium,
            color = TextPrimary
        )

        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(CaptionFontOption.entries) { font ->
                val selected = font == styleConfig.fontOption
                FilterChip(
                    selected = selected,
                    onClick = { onUpdateStyle { it.copy(fontOption = font) } },
                    label = { Text(font.displayName) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = ElectricCyan.copy(alpha = 0.2f),
                        selectedLabelColor = ElectricCyan,
                        containerColor = StudioCardSurface,
                        labelColor = TextPrimary
                    )
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = StudioCardSurface,
            border = BorderStroke(1.dp, StudioBorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                StyleSwitchRow(
                    label = "Bold Italic Reels Slant",
                    checked = styleConfig.isItalic,
                    onCheckedChange = { v -> onUpdateStyle { it.copy(isItalic = v) } }
                )
                StyleSwitchRow(
                    label = "ALL CAPS Emphasis",
                    checked = styleConfig.isUppercase,
                    onCheckedChange = { v -> onUpdateStyle { it.copy(isUppercase = v) } }
                )
                StyleSwitchRow(
                    label = "Glowing Underline Swoosh",
                    checked = styleConfig.showAccentBar,
                    onCheckedChange = { v -> onUpdateStyle { it.copy(showAccentBar = v) } }
                )
            }
        }
    }
}

@Composable
private fun StyleSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = TextPrimary
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = StudioObsidian,
                checkedTrackColor = ElectricCyan,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = StudioDeepSlate
            )
        )
    }
}

@Composable
private fun ColorsLayoutTabContent(
    styleConfig: CaptionStyleConfig,
    onUpdateStyle: ((CaptionStyleConfig) -> CaptionStyleConfig) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Main Text Color
        ColorSwatchSection(
            title = "Main Caption Color",
            swatches = MainColorSwatches,
            selectedArgb = styleConfig.mainColorArgb,
            onSelect = { color -> onUpdateStyle { it.copy(mainColorArgb = color) } }
        )

        // Primary Keyword Highlight
        ColorSwatchSection(
            title = "Primary Keyword Highlight",
            swatches = HighlightColorSwatches,
            selectedArgb = styleConfig.highlightColorArgb,
            onSelect = { color -> onUpdateStyle { it.copy(highlightColorArgb = color) } }
        )

        // Secondary Keyword Highlight
        ColorSwatchSection(
            title = "Secondary Accent Highlight",
            swatches = HighlightColorSwatches,
            selectedArgb = styleConfig.secondaryHighlightArgb,
            onSelect = { color -> onUpdateStyle { it.copy(secondaryHighlightArgb = color) } }
        )

        // Font Size
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Font Size", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Text(
                    "${styleConfig.fontSizeSp.toInt()} pt",
                    style = MaterialTheme.typography.labelLarge,
                    color = ElectricCyan
                )
            }
            Slider(
                value = styleConfig.fontSizeSp,
                onValueChange = { size -> onUpdateStyle { it.copy(fontSizeSp = size) } },
                valueRange = 18f..44f,
                colors = SliderDefaults.colors(
                    thumbColor = ElectricCyan,
                    activeTrackColor = ElectricCyan,
                    inactiveTrackColor = StudioCardSurface
                ),
                modifier = Modifier.testTag("font_size_slider")
            )
        }

        // Caption Position
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Vertical Position", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Text(
                    "${(styleConfig.verticalPosition * 100).toInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    color = NeonEmerald
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val positions = listOf(
                    0.20f to "Top",
                    0.50f to "Center",
                    0.72f to "Lower-Mid",
                    0.85f to "Bottom"
                )
                positions.forEach { (pos, label) ->
                    val close = kotlin.math.abs(styleConfig.verticalPosition - pos) < 0.03f
                    FilterChip(
                        selected = close,
                        onClick = { onUpdateStyle { it.copy(verticalPosition = pos) } },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = NeonEmerald.copy(alpha = 0.2f),
                            selectedLabelColor = NeonEmerald,
                            containerColor = StudioCardSurface,
                            labelColor = TextPrimary
                        )
                    )
                }
            }

            Slider(
                value = styleConfig.verticalPosition,
                onValueChange = { pos -> onUpdateStyle { it.copy(verticalPosition = pos) } },
                valueRange = 0.15f..0.88f,
                colors = SliderDefaults.colors(
                    thumbColor = NeonEmerald,
                    activeTrackColor = NeonEmerald,
                    inactiveTrackColor = StudioCardSurface
                ),
                modifier = Modifier.testTag("caption_position_slider")
            )
        }

        // Glow Intensity
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Neon Glow Effect", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Text(
                    "${(styleConfig.glowIntensity * 100).toInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                    color = StudioGold
                )
            }
            Slider(
                value = styleConfig.glowIntensity,
                onValueChange = { glow -> onUpdateStyle { it.copy(glowIntensity = glow) } },
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(
                    thumbColor = StudioGold,
                    activeTrackColor = StudioGold,
                    inactiveTrackColor = StudioCardSurface
                )
            )
        }
    }
}

@Composable
private fun ColorSwatchSection(
    title: String,
    swatches: List<Pair<Long, String>>,
    selectedArgb: Long,
    onSelect: (Long) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = TextPrimary
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            swatches.forEach { (argb, name) ->
                val isSelected = argb == selectedArgb
                val swatchColor = Color(argb.toInt())
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(swatchColor)
                        .border(
                            width = if (isSelected) 3.dp else 1.dp,
                            color = if (isSelected) ElectricCyan else StudioBorderSubtle,
                            shape = CircleShape
                        )
                        .clickable { onSelect(argb) },
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = name,
                            tint = StudioObsidian,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CaptionsTabContent(
    phrases: List<CaptionPhrase>,
    currentPosMs: Long,
    onSeekTo: (Long) -> Unit,
    onEditPhrase: (CaptionPhrase) -> Unit,
    onDeletePhrase: (String) -> Unit
) {
    if (phrases.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "No caption phrases available.",
                style = MaterialTheme.typography.bodyLarge,
                color = TextSecondary
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(phrases, key = { it.id }) { phrase ->
            val isActive = currentPosMs in phrase.startMs..phrase.endMs
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (isActive) ElectricCyan.copy(alpha = 0.12f) else StudioCardSurface,
                border = BorderStroke(
                    1.dp,
                    if (isActive) ElectricCyan else StudioBorderSubtle
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onSeekTo(phrase.startMs) }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "${formatDetailedTimestamp(phrase.startMs)} → ${formatDetailedTimestamp(phrase.endMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isActive) NeonEmerald else ElectricCyan
                        )

                        val annotated = buildAnnotatedString {
                            phrase.words.forEachIndexed { idx, w ->
                                if (w.isEmphasis) {
                                    withStyle(
                                        SpanStyle(
                                            color = NeonEmerald,
                                            fontWeight = FontWeight.Bold
                                        )
                                    ) {
                                        append(w.text)
                                    }
                                } else {
                                    withStyle(SpanStyle(color = TextPrimary)) {
                                        append(w.text)
                                    }
                                }
                                if (idx < phrase.words.lastIndex) append(" ")
                            }
                        }
                        Text(
                            text = annotated,
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { onEditPhrase(phrase) },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = stringResource(R.string.edit_phrase_cd),
                                tint = ElectricCyan
                            )
                        }
                        IconButton(
                            onClick = { onDeletePhrase(phrase.id) },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = stringResource(R.string.delete_phrase_cd),
                                tint = TextSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}
