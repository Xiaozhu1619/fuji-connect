package com.fujixfer.app

import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.colorResource
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily as NativeFamily
import androidx.compose.material3.Typography
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontFamily

// Native font buffers are large (about 18 MB each on Android). Share the immutable family across
// Activity recreations: loading it again on every rotation can exhaust the heap before GC catches up.
private val appFontLock = Any()
@Volatile private var cachedAppFonts: Typeface? = null

// Android resolves each glyph in sequence. Keep Latin and digits in Manrope even on Chinese systems.
internal fun appTypeface(resources: android.content.res.Resources): Typeface {
    cachedAppFonts?.let { return it }
    return synchronized(appFontLock) {
        cachedAppFonts ?: run {
            fun family(id: Int): NativeFamily {
                fun face(weight: Int) = Font.Builder(resources, id)
                    .setFontVariationSettings("'wght' $weight").setWeight(weight).build()
                return NativeFamily.Builder(face(400)).addFont(face(500)).addFont(face(700)).build()
            }
            Typeface.CustomFallbackBuilder(family(R.font.manrope))
                .addCustomFallback(family(R.font.source_han_sans_cn))
                .setSystemFallback("sans-serif").build().also { cachedAppFonts = it }
        }
    }
}


@Composable
internal fun FujiTheme(appearance: Appearance, content: @Composable () -> Unit) {
    // Override only Compose's resources. Changing appearance must not restart the camera activity.
    val context = LocalContext.current
    val system = LocalConfiguration.current
    val night = when (appearance) {
        Appearance.System -> system.uiMode and Configuration.UI_MODE_NIGHT_MASK
        Appearance.Light -> Configuration.UI_MODE_NIGHT_NO
        Appearance.Dark -> Configuration.UI_MODE_NIGHT_YES
    }
    val configuration = remember(system, night) {
        Configuration(system).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        }
    }
    val resources = remember(context, configuration) {
        context.createConfigurationContext(configuration).resources
    }
    CompositionLocalProvider(LocalConfiguration provides configuration, LocalResources provides resources) {
        ThemedContent(content)
    }
}

@Composable
private fun ThemedContent(content: @Composable () -> Unit) {
    val base = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        secondary = colorResource(R.color.md_primary),
        surfaceTint = colorResource(R.color.md_background),
        surfaceVariant = colorResource(R.color.md_surface_high),
        primary = colorResource(R.color.md_primary),
        onPrimary = colorResource(R.color.md_on_primary),
        primaryContainer = colorResource(R.color.md_primary_container),
        onPrimaryContainer = colorResource(R.color.md_on_primary_container),
        secondaryContainer = colorResource(R.color.md_secondary_container),
        onSecondaryContainer = colorResource(R.color.md_on_secondary_container),
        tertiaryContainer = colorResource(R.color.md_tertiary_container),
        onTertiaryContainer = colorResource(R.color.md_on_tertiary_container),
        background = colorResource(R.color.md_background),
        onBackground = colorResource(R.color.md_on_surface),
        surface = colorResource(R.color.md_background),
        onSurface = colorResource(R.color.md_on_surface),
        onSurfaceVariant = colorResource(R.color.md_on_surface_variant),
        outline = colorResource(R.color.md_outline),
        outlineVariant = colorResource(R.color.md_outline_variant),
        error = colorResource(R.color.md_error),
        errorContainer = colorResource(R.color.md_error_container),
        onErrorContainer = colorResource(R.color.md_on_error_container),
        surfaceContainerLowest = colorResource(R.color.md_surface_lowest),
        surfaceContainerLow = colorResource(R.color.md_surface_low),
        surfaceContainer = colorResource(R.color.md_surface_container),
        surfaceContainerHigh = colorResource(R.color.md_surface_high),
        surfaceContainerHighest = colorResource(R.color.md_surface_highest),
        inverseSurface = colorResource(R.color.md_on_surface),
        inverseOnSurface = colorResource(R.color.md_background),
        inversePrimary = colorResource(R.color.md_primary_container),
    )
    val resources = LocalResources.current
    val typography = remember(resources) {
        val fonts = FontFamily(appTypeface(resources))
        with(Typography()) {
            copy(
                displayLarge = displayLarge.copy(fontFamily = fonts),
                displayMedium = displayMedium.copy(fontFamily = fonts),
                displaySmall = displaySmall.copy(fontFamily = fonts),
                headlineLarge = headlineLarge.copy(fontFamily = fonts),
                headlineMedium = headlineMedium.copy(fontFamily = fonts),
                headlineSmall = headlineSmall.copy(fontFamily = fonts),
                titleLarge = titleLarge.copy(fontFamily = fonts),
                titleMedium = titleMedium.copy(fontFamily = fonts),
                titleSmall = titleSmall.copy(fontFamily = fonts),
                bodyLarge = bodyLarge.copy(fontFamily = fonts),
                bodyMedium = bodyMedium.copy(fontFamily = fonts),
                bodySmall = bodySmall.copy(fontFamily = fonts),
                labelLarge = labelLarge.copy(fontFamily = fonts),
                labelMedium = labelMedium.copy(fontFamily = fonts),
                labelSmall = labelSmall.copy(fontFamily = fonts),
            )
        }
    }
    MaterialTheme(colorScheme = scheme, typography = typography) {
        // Guarantee readable default text colour in dark mode and remove every native ripple.
        CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides scheme.onSurface,
            androidx.compose.foundation.LocalIndication provides NoIndication,
        ) { content() }
    }
}
