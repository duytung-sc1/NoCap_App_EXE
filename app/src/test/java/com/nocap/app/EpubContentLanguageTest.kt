package com.nocap.app

import com.nocap.app.data.reader.EpubContentLanguage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubContentLanguageTest {
    @get:Rule val temp = TemporaryFolder()

    private fun epub(vararg files: Pair<String, String>) = temp.newFile().apply {
        ZipOutputStream(outputStream()).use { out ->
            files.forEach { (path, body) -> out.putNextEntry(ZipEntry(path)); out.write(body.toByteArray(Charsets.UTF_8)); out.closeEntry() }
        }
    }

    @Test fun vietnameseTextOverridesEnglishMetadataIncludingEntitiesAndCombiningMarks() {
        val book = epub("first.xhtml" to "<html><body>English intro</body></html>",
            "second.xhtml" to "<html><body>Tiếng Việt va&#x300; tài liệu</body></html>")
        assertEquals("vi", EpubContentLanguage.detect(book, "en-US"))
    }

    @Test fun englishStaysEnglishAndScriptDoesNotChangeLanguage() {
        val book = epub("book.xhtml" to "<html><script>Tiếng Việt</script><body>Read the document.</body></html>")
        assertEquals("en", EpubContentLanguage.detect(book, "en"))
    }

    @Test fun noEnglishMetadataKeepsVietnameseAndCorruptBooksDoNotCrash() {
        val book = epub("book.xhtml" to "<html><body>Text</body></html>")
        assertEquals("vi", EpubContentLanguage.detect(book, "vi"))
        assertEquals("vi", EpubContentLanguage.detect(book, null))
        assertEquals("en", EpubContentLanguage.detect(temp.newFile(), "en"))
    }
}
