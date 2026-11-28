package com.nocap.app.data.reader

import com.nocap.app.core.designsystem.contentFontLanguage
import com.nocap.app.domain.model.TextDocument
import com.nocap.app.domain.model.TextDocumentBlock

/** Text imports have no reliable metadata; inspect prose, not the UI locale. */
internal fun textDocumentFontLanguage(document: TextDocument): String {
    val hasVietnamese = document.blocks.asSequence()
        .filterNot { it is TextDocumentBlock.ImageBlock || it is TextDocumentBlock.Divider || it is TextDocumentBlock.CodeBlock }
        .any { contentFontLanguage(it.plainText, "en") == "vi" }
    return if (hasVietnamese) "vi" else "en"
}
