package com.nocap.app

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PointF
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.fragment.app.Fragment
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.barteksc.pdfviewer.PDFView
import com.nocap.app.data.reader.ReadiumPublicationManager
import com.nocap.app.domain.model.PdfAnnotationLocator
import com.nocap.app.presentation.reader.PdfNavigatorContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream
import java.util.UUID

/** Optional physical-device test for the actual app Readium/PDFium container.
 * Only the debug QA package and explicitly supplied test fixture are allowed. */
@RunWith(AndroidJUnit4::class)
class PdfNavigatorDeviceInstrumentedTest {
    @Test fun scanOpensAtPageFifteenAndUsesBoundedQualityPolicy() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val allowedPath = "/data/local/tmp/nocap-qa-scan.pdf"
        assumeTrue("No explicitly supplied PDF fixture", InstrumentationRegistry.getArguments().getString("nocapPdfFixture") == allowedPath)
        check(BuildConfig.DEBUG && context.packageName.endsWith(".qa")) { "Refusing to run outside the isolated QA app" }
        check(BuildConfig.BACKEND_BASE_URL.contains("nocap-ebook-api-qa.")) { "QA backend required" }
        val copy = File.createTempFile("nocap-navigator-test-", ".pdf", context.cacheDir)
        val manager = ReadiumPublicationManager(context)
        try {
            instrumentation.uiAutomation.executeShellCommand("cat $allowedPath").use { source ->
                FileInputStream(source.fileDescriptor).use { input ->
                    copy.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            check(total <= 64L * 1024 * 1024) { "Fixture exceeds 64 MiB" }
                            output.write(buffer, 0, count)
                        }
                        check(total > 0) { "Unable to read PDF fixture" }
                    }
                }
            }
            val publication = runBlocking { withContext(Dispatchers.IO) { manager.openPublication(copy).getOrThrow() } }
            try {
                val locator = manager.deserializeLocator(PdfAnnotationLocator(pageIndex = 14, pageNumber = 15).toJson(), publication)
                assertNotNull("Unable to construct page-15 locator", locator)
                val bookId = "qa-${UUID.randomUUID()}"
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        activity.setContent {
                            PdfNavigatorContainer(bookId = bookId, publication = publication, initialLocator = locator, onNavigatorReady = {})
                        }
                    }
                    fun findPdf(fragment: Fragment): PDFView? {
                        (fragment.view as? PDFView)?.let { return it }
                        return fragment.childFragmentManager.fragments.firstNotNullOfOrNull(::findPdf)
                    }
                    var pages = 0
                    var page = -1
                    var policyMatches = false
                    var imageRendered = false
                    val deadline = SystemClock.elapsedRealtime() + 45_000
                    while (SystemClock.elapsedRealtime() < deadline && !imageRendered) {
                        scenario.onActivity { activity ->
                            val owner = activity.supportFragmentManager.findFragmentByTag("pdf_navigator_$bookId")
                            val view = owner?.let(::findPdf) ?: return@onActivity
                            pages = view.pageCount
                            page = view.currentPage
                            val memory = activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                            policyMatches = view.isBestQuality == (!memory.isLowRamDevice && memory.memoryClass >= 192)
                            if (pages >= 15 && page == 14 && view.width > 0 && view.height > 0) {
                                // Capture only the navigator view in the QA process. No screenshot leaves the device.
                                val width = (view.width / 2).coerceAtLeast(1)
                                val height = (view.height / 2).coerceAtLeast(1)
                                val screenshot = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                                try {
                                    screenshot.eraseColor(Color.WHITE)
                                    val canvas = Canvas(screenshot)
                                    canvas.scale(width.toFloat() / view.width, height.toFloat() / view.height)
                                    view.draw(canvas)
                                    var dark = 0
                                    var light = 0
                                    for (y in 0 until height step 8) for (x in 0 until width step 8) {
                                        val p = screenshot.getPixel(x, y)
                                        val luminance = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3
                                        if (luminance < 170) dark++
                                        if (luminance > 220) light++
                                    }
                                    imageRendered = dark > 30 && light > 30
                                } finally { screenshot.recycle() }
                            }
                        }
                        if (!imageRendered) Thread.sleep(250)
                    }
                    assertTrue("PDFium did not render a nonblank page in 45 seconds", imageRendered)
                    assertTrue("The document should contain at least 15 pages", pages >= 15)
                    assertEquals("The saved locator should open page 15", 14, page)
                    assertTrue("PDF bitmap-quality policy did not match device memory", policyMatches)
                    // Exercise the existing programmatic zoom path without mutating the source PDF.
                    scenario.onActivity { activity ->
                        val view = activity.supportFragmentManager.findFragmentByTag("pdf_navigator_$bookId")?.let(::findPdf)
                        assertNotNull(view)
                        view!!.zoomCenteredTo(1.5f, PointF(view.width / 2f, view.height / 2f))
                        view.loadPages()
                        assertTrue("PDF zoom did not change", view.zoom > 1f)
                    }
                }
            } finally { manager.closePublication(publication) }
        } finally {
            check(copy.parentFile == context.cacheDir)
            copy.delete()
        }
    }
}
