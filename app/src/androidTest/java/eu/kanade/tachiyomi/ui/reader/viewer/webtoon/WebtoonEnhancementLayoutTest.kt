package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import eu.kanade.tachiyomi.util.waifu2x.ImageEnhancementCache
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class WebtoonEnhancementLayoutTest {
    private class TestPage(context: Context) : ReaderPageImageView(context, isWebtoon = true) {
        fun showProcessed(file: File, bytes: ByteArray) {
            setProcessedSource(file, Buffer().write(bytes))
        }
    }

    @Test
    fun enhancedPagesKeepTheirAspectHeightAndMeetWithoutBackgroundBands() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, eu.kanade.tachiyomi.ui.main.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val preferences = Injekt.get<ReaderPreferences>()
        val enabled = preferences.realCuganEnabled().get()
        val showStatus = preferences.realCuganShowStatus().get()
        try {
            preferences.realCuganEnabled().set(true)
            // Includes a very short page, where a status label must not determine its height,
            // and a changed aspect ratio, where the enhanced content must determine the new height.
            for ((originalHeight, enhancedHeight, status) in listOf(
                Triple(2400, 4800, false),
                Triple(24, 48, true),
                Triple(2400, 3600, false),
            )) {
                preferences.realCuganShowStatus().set(status)
                val hash = configHash(preferences)
                val context = instrumentation.targetContext
                val cacheFile = File(context.cacheDir, "0_$hash.webp")
                val colors = listOf(Color.RED, Color.BLUE)
                val pages = mutableListOf<TestPage>()
                lateinit var container: LinearLayout
                val error = AtomicReference<Throwable?>()
                var loaded = CountDownLatch(2)
                try {
                    instrumentation.runOnMainSync {
                        container = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            setBackgroundColor(Color.GREEN)
                        }
                        activity.setContentView(container)
                        colors.forEach { color ->
                            val page = TestPage(context).apply {
                                // Invalid IDs deliberately prevent model inference. Decoding and
                                // the processed-source display path still use the real image loader.
                                onImageLoaded = { loaded.countDown() }
                                onImageLoadError = {
                                    error.set(it ?: AssertionError("Image decode failed"))
                                    loaded.countDown()
                                }
                            }
                            pages += page
                            container.addView(page, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                            page.setImage(
                                Buffer().write(png(1200, originalHeight, color)),
                                false,
                                ReaderPageImageView.Config(
                                    zoomDuration = 0,
                                    minimumScaleType = SubsamplingScaleImageView.SCALE_TYPE_FIT_WIDTH,
                                ),
                            )
                        }
                        measureAndLayout(container)
                    }
                    awaitImages(loaded, error)
                    instrumentation.runOnMainSync {
                        assertContinuousContent(container, pages, colors, originalHeight / 3)
                    }

                    loaded = CountDownLatch(2)
                    instrumentation.runOnMainSync {
                        pages.zip(colors).forEach { (page, color) ->
                            page.showProcessed(cacheFile, png(2400, enhancedHeight, color))
                        }
                        measureAndLayout(container)
                    }
                    awaitImages(loaded, error)
                    instrumentation.waitForIdleSync() // Drain the posted status visibility update.
                    instrumentation.runOnMainSync {
                        assertContinuousContent(container, pages, colors, enhancedHeight / 6)
                    }
                } finally {
                    instrumentation.runOnMainSync { pages.forEach { it.recycle() } }
                }
            }
        } finally {
            preferences.realCuganEnabled().set(enabled)
            preferences.realCuganShowStatus().set(showStatus)
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun awaitImages(loaded: CountDownLatch, error: AtomicReference<Throwable?>) {
        assertTrue("Both pages must finish decoding", loaded.await(30, TimeUnit.SECONDS))
        assertNull("Image decoding must succeed", error.get())
    }

    private fun measureAndLayout(container: LinearLayout) {
        container.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        container.layout(0, 0, 400, container.measuredHeight)
    }

    private fun assertContinuousContent(
        container: LinearLayout,
        pages: List<TestPage>,
        colors: List<Int>,
        expectedPageHeight: Int,
    ) {
        measureAndLayout(container)
        pages.forEach {
            assertEquals("Only the displayed aspect ratio determines height", expectedPageHeight, it.height)
        }
        assertEquals("Adjacent pages meet", pages[0].bottom, pages[1].top)
        assertEquals(expectedPageHeight * 2, container.height)
        val rendered = Bitmap.createBitmap(400, container.height, Bitmap.Config.ARGB_8888)
        try {
            container.draw(Canvas(rendered))
            // Sample every row, including both sides of the join. Keep away from the
            // bottom-left status text so its legitimate overlay does not mask this assertion.
            for (y in 0 until rendered.height) {
                assertEquals(
                    "Page content must cover row $y",
                    colors[y / expectedPageHeight],
                    rendered.getPixel(398, y),
                )
            }
        } finally {
            rendered.recycle()
        }
    }

    private fun png(width: Int, height: Int, color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun configHash(preferences: ReaderPreferences): String = ImageEnhancementCache.getConfigHash(
        noise = preferences.realCuganNoiseLevel().get(),
        scale = preferences.realCuganScale().get(),
        model = preferences.realCuganModel().get(),
        realEsrganStyle = preferences.realEsrganStyle().get(),
        maxWidth = preferences.realCuganMaxSizeWidth().get(),
        maxHeight = preferences.realCuganMaxSizeHeight().get(),
        skipMaxWidth = preferences.realCuganSkipMaxSizeWidth().get(),
        skipMaxHeight = preferences.realCuganSkipMaxSizeHeight().get(),
        tileSize = preferences.realCuganTileSize().get().coerceAtLeast(32),
        precision = preferences.realCuganPrecision().get(),
        fp16Arithmetic = preferences.realCuganFp16Arithmetic().get(),
        processingBackend = preferences.realCuganProcessingBackend().get(),
    )
}
