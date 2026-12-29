package com.fujixfer.app

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import kotlin.random.Random

// A tiny seamless grain tile, shared by the static surfaces and the moving sky.
private val paperGrain by lazy {
    val random = Random(82)
    val pixels = IntArray(128 * 128) { random.nextInt(7) shl 24 }
    val tile = Bitmap.createBitmap(pixels, 128, 128, Bitmap.Config.ARGB_8888).asImageBitmap()
    ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated))
}

@Composable
internal fun Modifier.paperSurface(): Modifier {
    val base = background(MaterialTheme.colorScheme.background)
    return if (isSystemInDarkTheme()) base else base.background(paperGrain)
}
