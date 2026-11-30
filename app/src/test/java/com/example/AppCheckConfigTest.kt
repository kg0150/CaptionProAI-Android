package com.example

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.ai.CaptionTranscriptionService
import com.example.ai.ChunkStreamClient
import com.example.firebase.AppCheckMode
import com.example.firebase.AppCheckRegistry
import com.example.firebase.configureAppCheck
import com.example.media.AudioChunk
import com.example.model.SpeechLanguageOption
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppCheckConfigTest {

    @Test
    fun `debug App Check synchronously commits debug token from launch intent`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val launchIntent = Intent().apply {
            putExtra("FIREBASE_APPCHECK_DEBUG_TOKEN", "test-debug-token-1234")
        }

        val status = configureAppCheck(
            context = context,
            intent = launchIntent,
            isDebugBuild = true,
            installProvider = false
        )

        assertEquals(AppCheckMode.DEBUG_PROVIDER, status.mode)
        assertTrue(status.isReady)

        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        val prefs = context.getSharedPreferences(
            "com.google.firebase.appcheck.debug.store.$persistenceKey",
            Context.MODE_PRIVATE
        )
        assertEquals(
            "test-debug-token-1234",
            prefs.getString("com.google.firebase.appcheck.debug.DEBUG_SECRET", null)
        )
    }

    @Test
    fun `release App Check resolves provisioned reCAPTCHA Enterprise site key from firebase_applet_config`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resId = context.resources.getIdentifier("recaptcha_site_key", "string", context.packageName)
        assertTrue("Expected recaptcha_site_key resource in firebase_applet_config.xml", resId != 0)

        val provisionedKey = context.getString(resId)
        assertTrue(AppCheckRegistry.isValidReleaseSiteKey(provisionedKey))

        val releaseStatus = configureAppCheck(
            context = context,
            intent = null,
            isDebugBuild = false,
            installProvider = false
        )

        assertEquals(AppCheckMode.RELEASE_RECAPTCHA, releaseStatus.mode)
        assertTrue(releaseStatus.isReady)
    }

    @Test
    fun `release site key validator rejects placeholders and 403 error surfaces real cause`() = runTest {
        assertFalse(AppCheckRegistry.isValidReleaseSiteKey(null))
        assertFalse(AppCheckRegistry.isValidReleaseSiteKey(""))
        assertFalse(AppCheckRegistry.isValidReleaseSiteKey("YOUR_RECAPTCHA_ENTERPRISE_SITE_KEY"))
        assertFalse(AppCheckRegistry.isValidReleaseSiteKey("REPLACE_WITH_KEY"))
        assertTrue(AppCheckRegistry.isValidReleaseSiteKey("6LcExampleValidSiteKey1234567890"))

        val tempFile = File.createTempFile("appcheck_403_", ".m4a").apply {
            writeBytes(byteArrayOf(1, 2, 3))
        }
        try {
            val service = CaptionTranscriptionService(
                customStreamClient = ChunkStreamClient { _, _, _ ->
                    flow {
                        throw IllegalStateException("HTTP 403 App Check token rejected")
                    }
                },
                workDispatcher = StandardTestDispatcher(testScheduler)
            )
            try {
                service.transcribeChunks(
                    chunks = listOf(AudioChunk(tempFile, "audio/mp4", 0L, 15_000L)),
                    totalVideoDurationMs = 15_000L,
                    languageOption = SpeechLanguageOption.ENGLISH,
                    onProgress = {}
                )
                fail("Expected HTTP 403 error to be surfaced")
            } catch (e: IllegalStateException) {
                assertTrue(e.message!!.contains("HTTP 403"))
                assertTrue(e.message!!.contains("App Check token rejected"))
            }
        } finally {
            tempFile.delete()
        }
    }
}
