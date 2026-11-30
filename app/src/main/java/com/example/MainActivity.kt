package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.firebase.configureAppCheck
import com.example.ui.CaptionProViewModel
import com.example.ui.screens.EditorScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.PreviewScreen
import com.example.ui.theme.CaptionProTheme

private object Routes {
    const val HOME = "home"
    const val PREVIEW = "preview"
    const val EDITOR = "editor"
}

@UnstableApi
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Mandatory Step 1: Configure Firebase App Check with launch intent before UI or ViewModels
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            CaptionProTheme {
                CaptionProApp(
                    onOpenExportedVideo = { uri ->
                        runCatching {
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "video/mp4")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            startActivity(intent)
                        }
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        configureAppCheck(this, intent)
    }
}

@UnstableApi
@Composable
fun CaptionProApp(
    onOpenExportedVideo: (android.net.Uri) -> Unit,
    viewModel: CaptionProViewModel = viewModel()
) {
    val navController = rememberNavController()
    val selectedVideo by viewModel.selectedVideo.collectAsStateWithLifecycle()
    val videoLoadError by viewModel.videoLoadError.collectAsStateWithLifecycle()
    val selectedLanguage by viewModel.selectedLanguage.collectAsStateWithLifecycle()
    val transcriptionState by viewModel.transcriptionState.collectAsStateWithLifecycle()
    val phrases by viewModel.phrases.collectAsStateWithLifecycle()
    val detectedLanguage by viewModel.detectedLanguage.collectAsStateWithLifecycle()
    val styleConfig by viewModel.styleConfig.collectAsStateWithLifecycle()
    val exportState by viewModel.exportState.collectAsStateWithLifecycle()
    val lastExportedVideo by viewModel.lastExportedVideo.collectAsStateWithLifecycle()

    NavHost(
        navController = navController,
        startDestination = Routes.HOME
    ) {
        composable(Routes.HOME) {
            HomeScreen(
                styleConfig = styleConfig,
                lastExportedVideo = lastExportedVideo,
                videoLoadError = videoLoadError,
                onVideoPicked = { uri ->
                    viewModel.onVideoSelected(uri) {
                        navController.navigate(Routes.PREVIEW) {
                            launchSingleTop = true
                        }
                    }
                },
                onDismissError = viewModel::clearVideoLoadError
            )
        }

        composable(Routes.PREVIEW) {
            val video = selectedVideo
            if (video != null) {
                PreviewScreen(
                    video = video,
                    selectedLanguage = selectedLanguage,
                    transcriptionState = transcriptionState,
                    onSelectLanguage = viewModel::selectLanguage,
                    onGenerateCaptions = {
                        viewModel.generateCaptions {
                            navController.navigate(Routes.EDITOR) {
                                launchSingleTop = true
                            }
                        }
                    },
                    onCancelTranscription = viewModel::cancelTranscription,
                    onBack = { navController.popBackStack() }
                )
            }
        }

        composable(Routes.EDITOR) {
            val video = selectedVideo
            if (video != null) {
                EditorScreen(
                    video = video,
                    detectedLanguage = detectedLanguage,
                    phrases = phrases,
                    styleConfig = styleConfig,
                    exportState = exportState,
                    onApplyPreset = viewModel::applyPreset,
                    onUpdateStyle = viewModel::updateStyle,
                    onUpdatePhrase = viewModel::updatePhrase,
                    onDeletePhrase = viewModel::deletePhrase,
                    onStartExport = viewModel::startExport,
                    onCancelExport = viewModel::cancelExport,
                    onDismissExport = viewModel::dismissExportDialog,
                    onWatchExport = onOpenExportedVideo,
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }
}
