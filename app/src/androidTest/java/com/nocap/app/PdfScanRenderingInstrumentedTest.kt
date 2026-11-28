package com.nocap.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileInputStream

/**
 * Optional physical-device smoke test of a user-provided PDF scan. The host
 * opts in with -e nocapPdfFixture /data/local/tmp/nocap-qa-scan.pdf.
 * The supplied file is read only; the renderer works on a temporary private
 * cache copy and the test removes only that copy.
 *
 * This exercises Android's PdfRenderer as a reference renderer, not Readium's
 * PDFium navigator or the app's zoom interaction.
 */
@RunWith(AndroidJUnit4::class)
class PdfScanRenderingInstrumentedTest {
    @Test fun suppliedScanPageFifteenRendersAtPhoneAndZoomSizes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val fixture = InstrumentationRegistry.getArguments().getString("nocapPdfFixture")
        val allowedPath = "/data/local/tmp/nocap-qa-scan.pdf"
        assumeTrue("No explicit PDF fixture; skipping device-only scan test", fixture == allowedPath)
        check(BuildConfig.DEBUG && instrumentation.targetContext.packageName.endsWith(".qa")) {
            "Refusing to run outside the isolated QA app"
        }
        check(BuildConfig.BACKEND_BASE_URL.contains("nocap-ebook-api-qa.")) { "QA backend required" }

        val copy = File.createTempFile("nocap-scan-test-", ".pdf", instrumentation.targetContext.cacheDir)
        try {
            // UiAutomation opens the caller-supplied file as shell. Avoid arbitrary
            // shell paths or commands supplied through instrumentation arguments.
            val source = instrumentation.uiAutomation.executeShellCommand("cat $allowedPath")
            source.use { fd ->
                FileInputStream(fd.fileDescriptor).use { input ->
                    copy.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            check(total <= 64L * 1024 * 1024) { "Fixture exceeds the 64 MiB test limit" }
                            output.write(buffer, 0, count)
                        }
                        check(total > 0) { "PDF fixture could not be read" }
                    }
                }
            }
            ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { renderer ->
                    assertTrue("Fixture must contain page 15", renderer.pageCount >= 15)
                    renderer.openPage(14).use { page ->
                        for (width in listOf(720, 1440)) {
                            val height = (page.height.toLong() * width / page.width).toInt().coerceIn(1, 4096)
                            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                            try {
                                bitmap.eraseColor(Color.WHITE)
                                val start = SystemClock.elapsedRealtime()
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val elapsed = SystemClock.elapsedRealtime() - start
                                var dark = 0
                                var light = 0
                                for (y in 0 until height step 12) for (x in 0 until width step 12) {
                                    val pixel = bitmap.getPixel(x, y)
                                    val luminance = (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel)) / 3
                                    if (luminance < 170) dark++
                                    if (luminance > 220) light++
                                }
                                assertTrue("Page 15 has no visible dark content at $width px", dark > 40)
                                assertTrue("Page 15 has no visible light background at $width px", light > 40)
                                instrumentation.sendStatus(0, Bundle().apply {
                                    putString("stream", "PDF reference page 15: ${width}x$height in ${elapsed}ms, dark=$dark light=$light\n")
                                })
                            } finally { bitmap.recycle() }
                        }
                    }
                }
            }
        } finally {
            check(copy.parentFile == instrumentation.targetContext.cacheDir)
            copy.delete()
        }
    }
}
