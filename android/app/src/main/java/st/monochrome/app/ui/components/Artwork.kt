package st.monochrome.app.ui.components

import st.monochrome.app.data.CoverArt
import st.monochrome.app.ui.theme.MonoStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.SubcomposeAsyncImage
import st.monochrome.app.ui.theme.Mono

@Composable
fun Artwork(
    url: String?,
    modifier: Modifier = Modifier,
    radius: Dp = 6.dp,
    circle: Boolean = false,
    shape: Shape? = null,
    fallback: String? = null,
) {
    val shape: Shape = shape ?: if (circle) CircleShape else MonoStyle.artShape(radius)
    Box(modifier.clip(shape).background(Mono.Raised), contentAlignment = Alignment.Center) {
        val image = CoverArt.of(url)
        if (image == null) {
            Placeholder(circle)
        } else {
            SubcomposeAsyncImage(
                model = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = { Box(Modifier.fillMaxSize().background(Mono.Raised)) },
                error = { if (fallback == null || fallback == image) Placeholder(circle) else Artwork(fallback, Modifier.fillMaxSize(), shape = shape) },
            )
        }
    }
}

@Composable
private fun Placeholder(circle: Boolean) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Icon(
            if (circle) Icons.Rounded.Person else Icons.Rounded.MusicNote,
            null,
            tint = Mono.Faint,
            modifier = Modifier.fillMaxWidth(0.4f),
        )
    }
}
