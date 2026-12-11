package com.example.voiceapitest.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private fun TextStyle.studioSans(): TextStyle = copy(fontFamily = FontFamily.SansSerif)

val AppTypography: Typography = Typography().let { base ->
    base.copy(
        displayLarge = base.displayLarge.studioSans(),
        displayMedium = base.displayMedium.studioSans(),
        displaySmall = base.displaySmall.studioSans(),
        headlineLarge = base.headlineLarge.studioSans(),
        headlineMedium = base.headlineMedium.studioSans(),
        headlineSmall = base.headlineSmall.studioSans(),
        titleLarge = base.titleLarge.studioSans().copy(
            fontWeight = FontWeight.SemiBold,
            fontSize = 22.sp,
            lineHeight = 28.sp,
        ),
        titleMedium = base.titleMedium.studioSans().copy(fontWeight = FontWeight.SemiBold),
        titleSmall = base.titleSmall.studioSans().copy(fontWeight = FontWeight.Medium),
        bodyLarge = base.bodyLarge.studioSans().copy(
            fontWeight = FontWeight.Normal,
            fontSize = 16.sp,
            lineHeight = 24.sp,
        ),
        bodyMedium = base.bodyMedium.studioSans(),
        bodySmall = base.bodySmall.studioSans(),
        labelLarge = base.labelLarge.studioSans().copy(
            fontWeight = FontWeight.Medium,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        ),
        labelMedium = base.labelMedium.studioSans().copy(fontWeight = FontWeight.Medium),
        labelSmall = base.labelSmall.studioSans(),
    )
}
