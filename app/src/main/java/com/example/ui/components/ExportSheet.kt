package com.example.ui.components

import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ExportState
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ErrorCrimson
import com.example.ui.theme.NeonEmerald
import com.example.ui.theme.StudioBorderSubtle
import com.example.ui.theme.StudioCardSurface
import com.example.ui.theme.StudioDeepSlate
import com.example.ui.theme.StudioObsidian
import com.example.ui.theme.TextSecondary

@Composable
fun ExportProgressDialog(
    exportState: ExportState,
    onCancelExport: () -> Unit,
    onDismiss: () -> Unit,
    onWatchExport: (Uri) -> Unit
) {
    if (exportState is ExportState.Idle) return
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = {
            if (exportState !is ExportState.Exporting) {
                onDismiss()
            }
        },
        containerColor = StudioDeepSlate,
        titleContentColor = Color.White,
        textContentColor = TextSecondary,
        title = {
            when (exportState) {
                is ExportState.Exporting -> Text("Exporting Captioned Video")
                is ExportState.Completed -> Text("Saved to Gallery")
                is ExportState.Error -> Text("Export Failed")
                ExportState.Idle -> Unit
            }
        },
        text = {
            when (exportState) {
                is ExportState.Exporting -> {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = exportState.stageMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                        LinearProgressIndicator(
                            progress = { exportState.progress.coerceIn(0f, 1f) },
                            color = ElectricCyan,
                            trackColor = StudioCardSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(50))
                        )
                        Text(
                            text = "${(exportState.progress * 100).toInt()}% • Preserving original HD quality",
                            style = MaterialTheme.typography.labelMedium,
                            color = ElectricCyan
                        )
                    }
                }
                is ExportState.Completed -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = NeonEmerald,
                            modifier = Modifier.size(52.dp)
                        )
                        Text(
                            text = "Captions permanently embedded! Saved to Movies/CaptionProAI.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.White,
                            textAlign = TextAlign.Center
                        )
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = StudioCardSurface,
                            border = BorderStroke(1.dp, StudioBorderSubtle),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = exportState.fileName,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = ElectricCyan
                                )
                                Text(
                                    text = "Size: ${Formatter.formatShortFileSize(context, exportState.fileSizeBytes)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
                is ExportState.Error -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ErrorOutline,
                            contentDescription = null,
                            tint = ErrorCrimson,
                            modifier = Modifier.size(48.dp)
                        )
                        Text(
                            text = exportState.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                ExportState.Idle -> Unit
            }
        },
        confirmButton = {
            when (exportState) {
                is ExportState.Exporting -> {
                    OutlinedButton(
                        onClick = onCancelExport,
                        modifier = Modifier.testTag("cancel_export_button")
                    ) {
                        Text(stringResource(R.string.cancel_export_cta), color = ErrorCrimson)
                    }
                }
                is ExportState.Completed -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "video/mp4"
                                    putExtra(Intent.EXTRA_STREAM, exportState.outputUri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Share Captioned Video"))
                            },
                            modifier = Modifier.testTag("share_exported_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Share,
                                contentDescription = null,
                                tint = ElectricCyan,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.share_video_cta), color = ElectricCyan)
                        }

                        Button(
                            onClick = {
                                onDismiss()
                                onWatchExport(exportState.outputUri)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NeonEmerald,
                                contentColor = StudioObsidian
                            ),
                            modifier = Modifier.testTag("watch_exported_button")
                        ) {
                            Text(stringResource(R.string.done_cta))
                        }
                    }
                }
                is ExportState.Error -> {
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ElectricCyan,
                            contentColor = StudioObsidian
                        )
                    ) {
                        Text(stringResource(R.string.done_cta))
                    }
                }
                ExportState.Idle -> Unit
            }
        },
        dismissButton = {
            if (exportState is ExportState.Completed) {
                TextButton(onClick = onDismiss) {
                    Text("Keep Editing", color = TextSecondary)
                }
            }
        }
    )
}
