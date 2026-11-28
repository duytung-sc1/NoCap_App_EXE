package com.nocap.app.core.designsystem

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.Composable
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import com.nocap.app.R
import java.text.Normalizer

val VietnameseSans = FontFamily(
    Font(R.font.be_vietnam_pro_regular, FontWeight.Normal),
    Font(R.font.be_vietnam_pro_bold, FontWeight.Bold),
    Font(R.font.be_vietnam_pro_italic, FontWeight.Normal, FontStyle.Italic),
    Font(R.font.be_vietnam_pro_bold_italic, FontWeight.Bold, FontStyle.Italic)
)
val EnglishSans = FontFamily(
    Font(R.font.plus_jakarta_sans_regular, FontWeight.Normal),
    Font(R.font.plus_jakarta_sans_bold, FontWeight.Bold),
    Font(R.font.plus_jakarta_sans_italic, FontWeight.Normal, FontStyle.Italic),
    Font(R.font.plus_jakarta_sans_bold_italic, FontWeight.Bold, FontStyle.Italic)
)

private val vietnameseGlyphs = Regex("[ÀÁÂÃÈÉÊÌÍÒÓÔÕÙÚÝàáâãèéêìíòóôõùúýĂăĐđĨĩŨũƠơƯư\\u1ea0-\\u1ef9]")

/** Content wins over incorrect imported metadata; never use an English face for Vietnamese. */
fun contentFontLanguage(text: String = "", language: String? = null): String {
    if (vietnameseGlyphs.containsMatchIn(Normalizer.normalize(text, Normalizer.Form.NFC))) return "vi"
    return if (language?.lowercase()?.let { it == "en" || it.startsWith("en-") || it == "eng" || it == "english" } == true) "en" else "vi"
}

fun languageFontFamily(text: String = "", language: String? = null): FontFamily =
    if (contentFontLanguage(text, language) == "en") EnglishSans else VietnameseSans

/** Editable values can differ from the interface language, just like saved notes. */
@Composable
fun languageInputTextStyle(value: String): TextStyle {
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    return LocalTextStyle.current.copy(fontFamily = languageFontFamily(value, language))
}
