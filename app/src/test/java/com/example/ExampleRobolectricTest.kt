package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import androidx.test.core.app.ApplicationProvider
import com.example.media.CaptionRenderer
import com.example.model.CaptionPhrase
import com.example.model.CaptionStyleConfig
import com.example.model.CaptionStylePreset
import com.example.model.CaptionWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `app name matches Caption Pro AI`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Caption Pro AI", appName)
    }

    @Test
    fun `caption renderer finds active phrase and word accurately`() {
        val phrases = listOf(
            CaptionPhrase(
                id = "p1",
                startMs = 500L,
                endMs = 2000L,
                words = listOf(
                    CaptionWord("w1", "Zindagi", 500L, 1100L, false),
                    CaptionWord("w2", "Mein", 1100L, 2000L, true)
                )
            ),
            CaptionPhrase(
                id = "p2",
                startMs = 2500L,
                endMs = 4000L,
                words = listOf(
                    CaptionWord("w3", "Dream", 2500L, 3200L, true),
                    CaptionWord("w4", "Big", 3200L, 4000L, false)
                )
            )
        )

        assertNull(CaptionRenderer.findActivePhrase(phrases, 200L))
        val active1 = CaptionRenderer.findActivePhrase(phrases, 1250L)
        assertNotNull(active1)
        assertEquals("p1", active1?.id)
        assertEquals(1, CaptionRenderer.findActiveWordIndex(active1!!, 1250L))

        assertNull(CaptionRenderer.findActivePhrase(phrases, 2200L))
        val active2 = CaptionRenderer.findActivePhrase(phrases, 2600L)
        assertEquals("p2", active2?.id)
        assertEquals(0, CaptionRenderer.findActiveWordIndex(active2!!, 2600L))
    }

    @Test
    fun `caption renderer renders multilingual phrases without throwing`() {
        val bitmap = Bitmap.createBitmap(540, 960, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val phrases = listOf(
            CaptionPhrase(
                id = "ur",
                startMs = 0L,
                endMs = 2000L,
                words = listOf(
                    CaptionWord("u1", "زندگی", 0L, 1000L, true),
                    CaptionWord("u2", "خوبصورت", 1000L, 2000L, false)
                )
            )
        )
        CaptionStylePreset.entries.forEach { preset ->
            CaptionRenderer.drawCaption(
                canvas = canvas,
                canvasWidth = 540,
                canvasHeight = 960,
                currentMs = 500L,
                phrases = phrases,
                style = CaptionStyleConfig(preset = preset),
                baseTypeface = Typeface.DEFAULT_BOLD
            )
        }
        bitmap.recycle()
    }
}
