package de.kahrmii.centauriremote.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import de.kahrmii.centauriremote.data.PrinterApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private const val CAMERA_FPS = 5

/**
 * Live image of the printer camera. Only starts when tapped, so no mobile data is used
 * while you just check the status.
 */
@Composable
fun CameraView(api: PrinterApi?, modifier: Modifier = Modifier) {
    var running by rememberSaveable { mutableStateOf(false) }
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(running, api) {
        if (!running || api == null) return@LaunchedEffect
        error = null
        while (true) {
            try {
                api.streamCamera(CAMERA_FPS) { bytes ->
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let {
                        frame = it.asImageBitmap()
                        error = null
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Camera not reachable"
            }
            delay(3_000)
        }
    }

    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black)
            .clickable { running = !running },
        contentAlignment = Alignment.Center,
    ) {
        frame?.let {
            Image(it, contentDescription = "Camera image", contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        }
        when {
            !running -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalIconButton(onClick = { running = true }, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = "Start camera")
                }
                Text("Tap to start the camera", color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodySmall)
            }
            error != null -> Text(error!!, color = Color.White, modifier = Modifier.padding(16.dp))
            frame == null -> Text("Connecting to camera …", color = Color.White.copy(alpha = 0.8f))
        }
        if (running) {
            Icon(
                Icons.Filled.Stop,
                contentDescription = "Stop camera",
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).size(22.dp),
            )
        }
    }
}
