package com.pcxx.earhaven.nativeapp.features

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PlayerArtwork(
    path: String?,
    modifier: Modifier = Modifier,
    maximumPixels: Int = 1024,
    fallbackSeed: String? = null,
) {
    val artwork by produceState<ImageBitmap?>(null, path, maximumPixels) {
        value = null
        value = withContext(Dispatchers.IO) {
            if (path.isNullOrBlank()) return@withContext null
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                var sample = 1
                while (bounds.outWidth / sample > maximumPixels ||
                    bounds.outHeight / sample > maximumPixels
                ) {
                    sample *= 2
                }
                BitmapFactory.decodeFile(
                    path,
                    BitmapFactory.Options().apply { inSampleSize = sample },
                )?.asImageBitmap()
            }.getOrNull()
        }
    }
    val image = artwork
    if (image == null && fallbackSeed != null) {
        AlbumPlaceholder(fallbackSeed, modifier)
    } else if (image == null) {
        Image(
            painter = painterResource(R.drawable.listening_room),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Image(
            bitmap = image,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    }
}

@Composable
private fun AlbumPlaceholder(seed: String, modifier: Modifier) {
    val palettes = listOf(0xFFDAD3C5, 0xFFD2D8D2, 0xFFD8CFCA, 0xFFCCD5DA, 0xFFD6D0DC)
    val index = (seed.hashCode().toLong() and 0x7fffffff).rem(palettes.size).toInt()
    Canvas(modifier) {
        drawRect(Color(palettes[index]))
        val radius = size.minDimension * 0.34f
        val center = Offset(size.width * 0.54f, size.height * 0.5f)
        drawCircle(Color(0xFF494740), radius, center)
        drawCircle(Color(0xFF77736B), radius * 0.76f, center, style = Stroke(radius * 0.035f))
        drawCircle(Color(0xFF77736B), radius * 0.55f, center, style = Stroke(radius * 0.035f))
        drawCircle(Color(0xFFEAE2D6), radius * 0.25f, center)
        drawCircle(Color(0xFF494740), radius * 0.06f, center)
    }
}
