package com.example.voiceapitest.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val studioDarkScheme = darkColorScheme(
    primary = StudioPrimary,
    onPrimary = StudioOnPrimary,
    primaryContainer = StudioPrimaryContainer,
    onPrimaryContainer = StudioOnPrimaryContainer,
    secondary = StudioSecondary,
    onSecondary = StudioOnSecondary,
    secondaryContainer = StudioSecondaryContainer,
    onSecondaryContainer = StudioOnSecondaryContainer,
    tertiary = StudioTertiary,
    onTertiary = StudioOnTertiary,
    tertiaryContainer = StudioTertiaryContainer,
    onTertiaryContainer = StudioOnTertiaryContainer,
    background = StudioBackground,
    onBackground = StudioOnSurface,
    surface = StudioBackground,
    onSurface = StudioOnSurface,
    surfaceVariant = StudioCardRaised,
    onSurfaceVariant = StudioOnSurfaceVariant,
    outline = StudioOutline,
    outlineVariant = StudioOutlineHairline,
    surfaceDim = StudioBackground,
    surfaceBright = StudioCardHighest,
    surfaceContainerLowest = StudioCardLowest,
    surfaceContainerLow = StudioCardLow,
    surfaceContainer = StudioCard,
    surfaceContainerHigh = StudioCardRaised,
    surfaceContainerHighest = StudioCardHighest,
)

private val studioLightScheme = lightColorScheme(
    primary = StudioPrimaryLight,
    onPrimary = StudioOnPrimaryLight,
    primaryContainer = StudioPrimaryContainerLight,
    onPrimaryContainer = StudioOnPrimaryContainerLight,
    secondary = StudioSecondaryLight,
    onSecondary = StudioOnSecondaryLight,
    secondaryContainer = StudioSecondaryContainerLight,
    onSecondaryContainer = StudioOnSecondaryContainerLight,
    tertiary = StudioTertiaryLight,
    onTertiary = StudioOnTertiaryLight,
    tertiaryContainer = StudioTertiaryContainerLight,
    onTertiaryContainer = StudioOnTertiaryContainerLight,
    background = StudioBackgroundLight,
    onBackground = StudioOnSurfaceLight,
    surface = StudioCardLight,
    onSurface = StudioOnSurfaceLight,
    surfaceVariant = StudioCardRaisedLight,
    onSurfaceVariant = StudioOnSurfaceVariantLight,
    outline = StudioOutlineLight,
    outlineVariant = StudioOutlineHairlineLight,
    surfaceDim = StudioCardRaisedLight,
    surfaceBright = StudioCardLight,
    surfaceContainerLowest = StudioCardLight,
    surfaceContainerLow = StudioBackgroundLight,
    surfaceContainer = StudioCardLight,
    surfaceContainerHigh = StudioCardRaisedLight,
    surfaceContainerHighest = StudioCardHighestLight,
)

@Composable
fun AppTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) studioDarkScheme else studioLightScheme,
        typography = AppTypography,
        content = content,
    )
}
