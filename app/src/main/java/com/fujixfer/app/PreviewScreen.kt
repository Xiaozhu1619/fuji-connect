package com.fujixfer.app

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** What the offline preview shows: the file's name and date, its thumbnail (if any) and its details. */
class PreviewUi(val name: String, val whenText: String, val bitmap: Bitmap?, val details: DetailsUi)

/**
 * Full-screen cached-gallery preview: default is just the picture on black, with the bars on top.
 * File details stay closed until the user taps the info button, then slide up smoothly.
 */
@Composable
fun PreviewScreen(ui: PreviewUi, onBack: () -> Unit, onSelect: () -> Boolean, onDownload: () -> Unit) {
    val bmp = remember(ui.bitmap) { ui.bitmap?.asImageBitmap() }
    var showDetails by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            Modifier.fillMaxSize().padding(top = 58.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (bmp != null) {
                Image(bmp, contentDescription = stringResource(R.string.cd_preview), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            } else {
                Text(stringResource(R.string.preview_missing), color = Color(0xB3FFFFFF), style = type(14, 20))
            }
        }

        // top bar over the picture
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().height(58.dp).background(Color(0x66000000)).padding(start = 4.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(onClick = { if (showDetails) showDetails = false else onBack() }) {
                Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back), Modifier.size(22.dp), tint = Color.White)
            }
            Column(Modifier.weight(1f).padding(start = 2.dp)) {
                Text(ui.name, color = Color.White, style = type(16, 22, medium = true), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(ui.whenText, color = Color(0xFFB9B4AA), style = type(11, 16), maxLines = 1)
            }
            Box(
                Modifier.size(40.dp).clickable(role = Role.Button) { showDetails = !showDetails },
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_info), stringResource(R.string.details),
                    Modifier.size(20.dp), tint = if (showDetails) Color(0xFFFFFFFF) else Color(0xCCFFFFFF))
            }
        }

        AnimatedVisibility(
            visible = showDetails,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(320, easing = CubicBezierEasing(.22f, 1f, .36f, 1f))) { it } + fadeIn(tween(220)),
            exit = slideOutVertically(tween(250, easing = FastOutSlowInEasing)) { it } + fadeOut(tween(150)),
        ) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .background(Color(0xFF141414)).navigationBarsPadding(),
            ) {
                DetailsContent(ui.details, onSelect, onDownload)
            }
        }
    }
}
