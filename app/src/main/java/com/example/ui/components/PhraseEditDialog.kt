package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.model.CaptionPhrase
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.StudioBorderSubtle
import com.example.ui.theme.StudioCardSurface
import com.example.ui.theme.StudioDeepSlate
import com.example.ui.theme.StudioObsidian
import com.example.ui.theme.TextSecondary

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhraseEditDialog(
    phrase: CaptionPhrase,
    maxDurationMs: Long,
    onDismiss: () -> Unit,
    onSave: (newText: String, emphasisMask: List<Boolean>, startMs: Long, endMs: Long) -> Unit
) {
    var textValue by remember(phrase.id) { mutableStateOf(phrase.fullText) }
    var startMs by remember(phrase.id) { mutableLongStateOf(phrase.startMs) }
    var endMs by remember(phrase.id) { mutableLongStateOf(phrase.endMs) }

    val tokens = remember(textValue) {
        textValue.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    }
    val emphasisStates = remember(phrase.id) {
        mutableStateListOf<Boolean>().apply {
            addAll(phrase.words.map { it.isEmphasis })
        }
    }

    // Keep emphasisStates list sized to current edited tokens
    if (emphasisStates.size < tokens.size) {
        while (emphasisStates.size < tokens.size) emphasisStates.add(false)
    } else if (emphasisStates.size > tokens.size) {
        while (emphasisStates.size > tokens.size) emphasisStates.removeAt(emphasisStates.lastIndex)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioDeepSlate,
        titleContentColor = Color.White,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = "Edit Caption Phrase",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                OutlinedTextField(
                    value = textValue,
                    onValueChange = { textValue = it },
                    label = { Text("Caption Text") },
                    singleLine = false,
                    maxLines = 3,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ElectricCyan,
                        unfocusedBorderColor = StudioBorderSubtle,
                        focusedLabelColor = ElectricCyan,
                        unfocusedLabelColor = TextSecondary,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("phrase_text_input")
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Tap words to toggle bright highlight:",
                        style = MaterialTheme.typography.labelMedium,
                        color = TextSecondary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        tokens.forEachIndexed { idx, token ->
                            val highlighted = emphasisStates.getOrElse(idx) { false }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (highlighted) NeonEmerald.copy(alpha = 0.22f) else StudioCardSurface,
                                border = BorderStroke(
                                    1.dp,
                                    if (highlighted) NeonEmerald else StudioBorderSubtle
                                ),
                                modifier = Modifier.clickable {
                                    if (idx < emphasisStates.size) {
                                        emphasisStates[idx] = !emphasisStates[idx]
                                    }
                                }
                            ) {
                                Text(
                                    text = token,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (highlighted) NeonEmerald else Color.White,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                // Timing Nudge Controls
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Start: ${formatDetailedTimestamp(startMs)}",
                            style = MaterialTheme.typography.labelLarge,
                            color = ElectricCyan
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = {
                                    startMs = (startMs - 100L).coerceAtLeast(0L)
                                }
                            ) { Text("-0.1s") }
                            OutlinedButton(
                                onClick = {
                                    startMs = (startMs + 100L).coerceAtMost(endMs - 200L)
                                }
                            ) { Text("+0.1s") }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "End: ${formatDetailedTimestamp(endMs)}",
                            style = MaterialTheme.typography.labelLarge,
                            color = ElectricCyan
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = {
                                    endMs = (endMs - 100L).coerceAtLeast(startMs + 200L)
                                }
                            ) { Text("-0.1s") }
                            OutlinedButton(
                                onClick = {
                                    val maxCap = maxDurationMs.coerceAtLeast(endMs + 100L)
                                    endMs = (endMs + 100L).coerceAtMost(maxCap)
                                }
                            ) { Text("+0.1s") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(textValue, emphasisStates.toList(), startMs, endMs)
                },
                enabled = tokens.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ElectricCyan,
                    contentColor = StudioObsidian
                ),
                modifier = Modifier.testTag("save_phrase_button")
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextSecondary)
            }
        }
    )
}
