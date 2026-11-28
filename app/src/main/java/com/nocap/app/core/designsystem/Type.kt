package com.nocap.app.core.designsystem

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val BaseTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = VietnameseSans,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 40.sp,
        letterSpacing = 0.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = VietnameseSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        letterSpacing = 0.sp
    ),
    titleLarge = TextStyle(
        fontFamily = VietnameseSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 28.sp,
        letterSpacing = 0.sp
    ),
    titleMedium = TextStyle(
        fontFamily = VietnameseSans,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.15.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = VietnameseSans,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.5.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = VietnameseSans,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.25.sp
    ),
    labelSmall = TextStyle(
        fontFamily = VietnameseSans,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp
    )
)


/** Set every Material style; unspecified Material defaults must not fall back to a third family. */
fun appTypography(language: String): Typography {
    val family = languageFontFamily(language = language)
    fun TextStyle.localized() = copy(fontFamily = family)
    return with(BaseTypography) { Typography(
        displayLarge = displayLarge.localized(), displayMedium = displayMedium.localized(), displaySmall = displaySmall.localized(),
        headlineLarge = headlineLarge.localized(), headlineMedium = headlineMedium.localized(), headlineSmall = headlineSmall.localized(),
        titleLarge = titleLarge.localized(), titleMedium = titleMedium.localized(), titleSmall = titleSmall.localized(),
        bodyLarge = bodyLarge.localized(), bodyMedium = bodyMedium.localized(), bodySmall = bodySmall.localized(),
        labelLarge = labelLarge.localized(), labelMedium = labelMedium.localized(), labelSmall = labelSmall.localized()
    ) }
}
