package st.monochrome.app.ui.components

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable

@Composable
fun DetailScaffold(
    title: String,
    listState: LazyListState,
    threshold: Int = 600,
    actions: (@Composable () -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) = GlassPage(
    title,
    scrolled = { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset >= threshold * 0.85f },
    actions = actions,
    content = content,
)
