package com.nocap.app

import com.nocap.app.data.reader.textDocumentFontLanguage
import com.nocap.app.domain.model.TextDocument
import com.nocap.app.domain.model.TextDocumentBlock
import org.junit.Assert.assertEquals
import org.junit.Test

class TextContentLanguageTest {
    @Test fun vietnameseProseOverridesEnglishPartsEvenWhenMarksAreCombined() {
        val doc = TextDocument("Sample", blocks = listOf(TextDocumentBlock.Paragraph("English text"), TextDocumentBlock.Paragraph("Tiếng Việt")))
        assertEquals("vi", textDocumentFontLanguage(doc))
    }

    @Test fun englishProseIsIndependentOfTheUiAndIgnoresImagePlaceholders() {
        val doc = TextDocument("Sample", blocks = listOf(TextDocumentBlock.Paragraph("Read this document."), TextDocumentBlock.ImageBlock(null)))
        assertEquals("en", textDocumentFontLanguage(doc))
    }

    @Test fun punctuationAndCodeDoNotForceAnUnrelatedDocumentLanguage() {
        val doc = TextDocument("Sample", blocks = listOf(TextDocumentBlock.CodeBlock("val name = \"Tiếng Việt\""), TextDocumentBlock.Divider))
        assertEquals("en", textDocumentFontLanguage(doc))
    }
}
