package com.nocap.app.data.reader

import com.nocap.app.core.designsystem.contentFontLanguage
import org.jsoup.Jsoup
import java.io.File
import java.util.zip.ZipFile

/** Bounded content probe: Vietnamese text overrides incorrect English EPUB metadata.
 * Unreadable/encrypted entries and content beyond the probe remain unknown. */
internal object EpubContentLanguage {
    private const val ENTRY_LIMIT = 128
    private const val BYTES_PER_ENTRY = 32 * 1024
    private const val TOTAL_BYTES = 2 * 1024 * 1024

    fun detect(file: File, metadataLanguage: String?): String {
        if (contentFontLanguage(language = metadataLanguage) != "en") return "vi"
        return runCatching {
            ZipFile(file).use { zip ->
                val entries = zip.entries()
                var remaining = TOTAL_BYTES
                var inspected = 0
                while (entries.hasMoreElements() && inspected < ENTRY_LIMIT && remaining > 0) {
                    val entry = entries.nextElement()
                    val name = entry.name.lowercase(java.util.Locale.ROOT)
                    if (entry.isDirectory || !(name.endsWith(".xhtml") || name.endsWith(".html") || name.endsWith(".htm"))) continue
                    inspected++
                    val bytes = zip.getInputStream(entry).use { input ->
                        val buffer = ByteArray(minOf(BYTES_PER_ENTRY, remaining))
                        var used = 0
                        while (used < buffer.size) {
                            val count = input.read(buffer, used, buffer.size - used)
                            if (count <= 0) break
                            used += count
                        }
                        remaining -= used
                        buffer.copyOf(used)
                    }
                    val doc = Jsoup.parse(String(bytes, Charsets.UTF_8))
                    doc.select("script, style, noscript").remove()
                    if (contentFontLanguage(doc.body()?.text().orEmpty(), metadataLanguage) == "vi") return "vi"
                }
                "en"
            }
        }.getOrElse { "en" }
    }
}
