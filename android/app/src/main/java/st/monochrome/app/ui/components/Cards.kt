package st.monochrome.app.ui.components

import st.monochrome.app.data.cover
import st.monochrome.app.ui.theme.MonoStyle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import st.monochrome.app.data.Album
import st.monochrome.app.data.Artist
import st.monochrome.app.data.artistLine
import st.monochrome.app.data.type
import st.monochrome.app.data.year
import st.monochrome.app.ui.theme.Mono

@Composable
fun MediaCard(
    title: String,
    subtitle: String?,
    artwork: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 150.dp,
    circle: Boolean = false,
    fallback: String? = null,
) {
    Column(
        modifier.width(MonoStyle.card(width)).clip(MonoStyle.shape(8.dp)).clickable(onClick = onClick).padding(bottom = 4.dp),
        horizontalAlignment = if (circle) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Artwork(artwork, Modifier.fillMaxWidth().aspectRatio(1f), radius = 6.dp, circle = circle, fallback = fallback)
        Spacer(Modifier.height(MonoStyle.space(10.dp)))
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = if (circle) 1 else 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (circle) TextAlign.Center else TextAlign.Start,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = Mono.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
fun AlbumCard(album: Album, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp = 150.dp, showArtist: Boolean = true) {
    val sub = listOfNotNull(
        if (showArtist) album.artistLine.ifBlank { null } else album.year,
        if (showArtist) null else album.typeName().takeIf { album.type?.uppercase() in setOf("SINGLE", "EP", "COMPILATION") },
    ).joinToString(" · ")
    MediaCard(album.title, sub, album.cover, onClick, modifier, width)
}

@Composable
fun ArtistCard(artist: Artist, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp = 130.dp) {
    MediaCard(artist.name, null, artist.avatar, onClick, modifier, width, circle = true)
}

@Composable
fun AlbumRow(albums: List<Album>, onClick: (Album) -> Unit, showArtist: Boolean = true) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(MonoStyle.space(14.dp))) {
        items(albums, key = { it.id }) { AlbumCard(it, { onClick(it) }, showArtist = showArtist) }
    }
}

@Composable
fun ArtistRow(artists: List<Artist>, onClick: (Artist) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(MonoStyle.space(14.dp))) {
        items(artists, key = { it.id }) { ArtistCard(it, { onClick(it) }) }
    }
}
