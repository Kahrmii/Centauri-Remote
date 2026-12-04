package de.kahrmii.centauriremote.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import de.kahrmii.centauriremote.data.PrinterApi
import kotlinx.coroutines.CancellationException

private val imageCache = LruCache<String, ImageBitmap>(60)

/** Thumbnail from the server; a placeholder icon if there is none. */
@Composable
fun RemoteImage(api: PrinterApi?, path: String?, modifier: Modifier = Modifier) {
    val bitmap by produceState(initialValue = path?.let { imageCache.get(it) }, api, path) {
        if (api == null || path == null || value != null) return@produceState
        value = try {
            api.fetchBytes(path)
                ?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
                ?.also { imageCache.put(path, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }
    Box(
        modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image != null) {
            Image(image, contentDescription = null, contentScale = ContentScale.Fit)
        } else {
            Icon(Icons.Outlined.ViewInAr, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
